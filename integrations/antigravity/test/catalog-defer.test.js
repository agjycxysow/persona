// Starting another agy process while an agy acp turn runs can revive that conversation and cancel its queued tool steps
// (agy 1.5.19: "expected pending tool step at index N, got status CORTEX_STEP_STATUS_CANCELED"). The companion's own
// `agy models` refreshes wait for every turn to be idle and serve the cached catalog meanwhile.
import assert from 'node:assert/strict'
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { startFakeNode, until } from '../../runtime-sdk/testing/fake-node.js'
import { createAgyRuntime } from '../lib/runtime.js'

const model = (id, name) => ({ modelId: id, name })
const OLD = [model('gemini-flash-medium', 'Gemini Flash (Medium)'), model('gemini-flash-high', 'Gemini Flash (High)')]
const NEW = [...OLD, model('gemini-carbon-high', 'Gemini Carbon (High)')]

async function fixture(t, models, options = {}) {
  const home = mkdtempSync(join(tmpdir(), 'agy-defer-'))
  t.after(() => rmSync(home, { recursive: true, force: true }))
  const account = (value) => writeFileSync(join(home, 'account.json'), JSON.stringify(value))
  account({ models })
  const agyDir = join(home, 'settings')
  mkdirSync(agyDir)
  writeFileSync(join(agyDir, 'settings.json'), JSON.stringify({ model: options.configured ?? '' }))
  const bin = join(home, 'agy')
  const fake = fileURLToPath(new URL('./fake-acp-stale.mjs', import.meta.url))
  writeFileSync(bin, `#!/bin/sh\nexec '${process.execPath}' '${fake}' '${home}' "$@"\n`)
  chmodSync(bin, 0o755)
  const n = await startFakeNode(t)
  const logs = []
  const runtime = createAgyRuntime({ home, agyDir, agyBin: bin, personadBin: join(home, 'no-personad'), jarvisdBin: join(home, 'no-personad'),
    stateHome: join(home, '.persona'), socketPath: n.path, catalogIdleMs: 30, log: (m) => logs.push(m), ...options.runtime })
  t.after(() => runtime.stop())
  runtime.start()
  await n.ready
  const discoveries = () => existsSync(join(home, 'discoveries')) ? readFileSync(join(home, 'discoveries'), 'utf8').trim().split('\n').length : 0
  const published = () => n.last('runtime.launchers')?.launchers[0].models.map((entry) => entry.id) || []
  const calls = () => existsSync(join(home, 'calls.jsonl'))
    ? readFileSync(join(home, 'calls.jsonl'), 'utf8').trim().split('\n').map((line) => JSON.parse(line)) : []
  const hold = (on) => on ? writeFileSync(join(home, 'hold'), '') : rmSync(join(home, 'hold'), { force: true })
  await until('the first discovery', () => discoveries() === 1 && (published().length === models.length || logs.some((line) => /discovery error/.test(line))))
  return { n, home, account, discoveries, published, calls, hold, logs }
}

async function runningTurn(f, params = {}) {
  f.hold(true)
  const { session } = await f.n.peer.call('session.start', { cwd: f.home, prompt: 'Work', ...params })
  await until('the running turn', () => f.calls().some((call) => call.method === 'session/prompt'))
  const row = () => f.n.last('runtime.sessions')?.sessions.find((entry) => entry.session_id === session.session_id)
  return async () => {
    f.hold(false)
    await until('the turn to end', () => row() && row().status !== 'working')
    const raw = session.session_id.replace(/^agy-/, '')
    assert.deepEqual(f.calls().filter((call) => call.method === 'session/cancel' && call.params.sessionId === raw), [])
  }
}

test('a timed catalog refresh waits while a turn runs and runs once the turn is idle', async (t) => {
  const f = await fixture(t, OLD, { runtime: { catalogEveryMs: 40 } })
  const end = await runningTurn(f, { model: 'gemini-flash-high' })
  await new Promise((resolve) => setTimeout(resolve, 200)) // a refresh that started before the turn settles
  f.account({ models: NEW })
  const before = f.discoveries()
  await new Promise((resolve) => setTimeout(resolve, 300)) // several timed refreshes come due
  assert.equal(f.discoveries(), before)
  assert.deepEqual(f.published(), OLD.map((entry) => entry.modelId))

  await end()
  await until('the deferred refresh', () => f.published().length === NEW.length)
  assert.ok(f.discoveries() > before)
})

test('an on-demand refresh during a turn answers from the cache and refreshes once the turn is idle', async (t) => {
  const f = await fixture(t, OLD)
  const end = await runningTurn(f, { model: 'gemini-flash-high' })
  f.account({ models: NEW })
  const before = f.discoveries()
  const answered = await f.n.peer.call('launchers.models', { refresh: true })
  assert.deepEqual(answered.models.map((entry) => entry.id), OLD.map((entry) => entry.modelId))
  await f.n.peer.call('launchers.models', { refresh: true })
  assert.equal(f.discoveries(), before)

  await end()
  await until('the deferred refresh', () => f.discoveries() === before + 1) // two requests, one refresh
  await until('the new catalog', () => f.published().length === NEW.length)
  assert.equal((await f.n.peer.call('launchers.models', {})).models.length, NEW.length)
  await new Promise((resolve) => setTimeout(resolve, 100))
  assert.equal(f.discoveries(), before + 1)
})

test('with no cached catalog a refresh during a turn still discovers', async (t) => {
  const f = await fixture(t, [])
  assert.deepEqual(f.published(), [])
  const end = await runningTurn(f)
  f.account({ models: NEW })
  const before = f.discoveries()
  const answered = await f.n.peer.call('launchers.models', { refresh: true })
  assert.deepEqual(answered.models.map((entry) => entry.id), NEW.map((entry) => entry.modelId))
  assert.equal(f.discoveries(), before + 1)
  await end()
})

test('without a running turn a refresh discovers at once', async (t) => {
  const f = await fixture(t, OLD)
  f.account({ models: NEW })
  const before = f.discoveries()
  assert.equal((await f.n.peer.call('launchers.models', { refresh: true })).models.length, NEW.length)
  assert.equal(f.discoveries(), before + 1)
})
