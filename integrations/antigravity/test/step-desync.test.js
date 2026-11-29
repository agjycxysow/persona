// agy 1.5.19 can end a turn with "agent executor error: expected pending tool step at index N, got status
// CORTEX_STEP_STATUS_CANCELED" when another agy process revives the running conversation and cancels its queued tool
// steps. The companion marks that error recoverable (turn_error_kind transient, turn_error_code runtime_step_desync)
// only when it follows the turn's last input and the companion did not cancel the turn itself. Two agy processes on one
// conversation also end it with the expected step already DONE or a PLANNER_RESPONSE in its place: recoverable too,
// but never naming tools as not run.
import assert from 'node:assert/strict'
import { chmodSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { startFakeNode, until } from '../../runtime-sdk/testing/fake-node.js'
import { nativeErrorStep } from '../lib/errors.js'
import { createAgyRuntime } from '../lib/runtime.js'

const DESYNC = 'agent executor error: expected pending tool step at index 4, got status CORTEX_STEP_STATUS_CANCELED'
const errorStep = (shortError) => ({ type: 'CORTEX_STEP_TYPE_ERROR_MESSAGE', metadata: { createdAt: '2026-01-02T12:00:05Z' },
  errorMessage: { error: { userErrorMessage: 'Agent execution terminated due to error.', shortError } } })

test('the desync error is recoverable only when the caller vouches for it', () => {
  for (const text of [DESYNC, DESYNC.replace('CANCELED', 'CANCELLED')]) {
    assert.deepEqual(nativeErrorStep(errorStep(text), 5, { recover: true, tools: ['run_command', 'mcp_github_search'] }).turn_error, {
      turn_error: `${text} (not run: run_command, mcp_github_search)`, turn_error_kind: 'transient', turn_error_code: 'runtime_step_desync',
    })
    assert.deepEqual(nativeErrorStep(errorStep(text), 5, { recover: true, tools: [] }).turn_error,
      { turn_error: text, turn_error_kind: 'transient', turn_error_code: 'runtime_step_desync' })
    // The companion cancelled the turn, or the error comes before a later input: as before.
    assert.deepEqual(nativeErrorStep(errorStep(text), 5).turn_error, { turn_error: text })
    assert.deepEqual(nativeErrorStep(errorStep(text), 5, undefined).turn_error, { turn_error: text })
  }
  for (const text of [`${DESYNC} extra`, 'expected pending tool step at index 4, got status CORTEX_STEP_STATUS_CANCELED',
    'agent executor error: expected pending tool step at index N, got status CORTEX_STEP_STATUS_CANCELED',
    'agent executor error: expected pending tool step at index 4, got status cortex_step_status_canceled',
    'agent executor error: expected pending model step at index 4, got status CORTEX_STEP_STATUS_DONE',
    'agent executor error: something else went wrong', 'Request was canceled']) {
    assert.deepEqual(nativeErrorStep(errorStep(text), 5, { recover: true, tools: ['x'] }).turn_error, { turn_error: text })
  }
})

// Two agy processes running the same conversation (#18239 follow-up): the step the executor expected pending already
// ran, or a planner response took its place. The error is recoverable, but no tool is ever named as not run: a step
// the other executor marked cancelled may have been run by it again, so the model checks what happened instead.
test('the collision variants are recoverable and never name tools as not run', () => {
  for (const text of [
    'agent executor error: expected pending tool step at index 293, got status CORTEX_STEP_STATUS_DONE',
    'agent executor error: expected tool step at index 781, got CORTEX_STEP_TYPE_PLANNER_RESPONSE',
    'agent executor error: expected pending tool step at index 12, got status CORTEX_STEP_STATUS_ERROR',
  ]) {
    assert.deepEqual(nativeErrorStep(errorStep(text), 5, { recover: true, tools: ['run_command'] }).turn_error,
      { turn_error: text, turn_error_kind: 'transient', turn_error_code: 'runtime_step_desync' })
    assert.deepEqual(nativeErrorStep(errorStep(text), 5).turn_error, { turn_error: text })
  }
})

const RAW = '33333333-4444-4555-8666-777777777777'
async function fixture(t, nativeSteps, exported) {
  const home = mkdtempSync(join(tmpdir(), 'agy-desync-'))
  t.after(() => rmSync(home, { recursive: true, force: true }))
  const models = [{ modelId: 'gemini-flash-high', name: 'Gemini Flash (High)' }]
  writeFileSync(join(home, 'account.json'), JSON.stringify({ models }))
  const agyDir = join(home, 'settings')
  mkdirSync(agyDir)
  writeFileSync(join(agyDir, 'settings.json'), JSON.stringify({ model: '' }))
  const logs = join(agyDir, 'brain', RAW, '.system_generated/logs')
  mkdirSync(logs, { recursive: true })
  writeFileSync(join(logs, 'transcript_full.jsonl'), exported.map((step) => JSON.stringify(step)).join('\n') + '\n')
  writeFileSync(join(home, 'native.json'), JSON.stringify(nativeSteps))
  const db = new DatabaseSync(join(agyDir, 'conversation_summaries.db'))
  db.exec('CREATE TABLE conversation_summaries (conversation_id TEXT PRIMARY KEY, status TEXT, not_fully_idle INTEGER, killed INTEGER, step_count INTEGER, title TEXT, workspace_uris TEXT, last_modified_time TEXT)')
  db.prepare('INSERT INTO conversation_summaries VALUES (?, ?, 0, 0, ?, ?, ?, ?)')
    .run(RAW, 'CASCADE_RUN_STATUS_IDLE', nativeSteps.length, 'Desync', JSON.stringify([`file://${home}`]), new Date().toISOString())
  db.close()
  const bin = join(home, 'agy')
  const fake = fileURLToPath(new URL('./fake-acp-stale.mjs', import.meta.url))
  writeFileSync(bin, `#!/bin/sh\nexec '${process.execPath}' '${fake}' '${home}' "$@"\n`)
  chmodSync(bin, 0o755)
  const n = await startFakeNode(t)
  const runtime = createAgyRuntime({ home, agyDir, agyBin: bin, personadBin: join(home, 'no-personad'), jarvisdBin: join(home, 'no-personad'),
    stateHome: join(home, '.persona'), socketPath: n.path, log: () => {} })
  t.after(() => runtime.stop())
  runtime.start()
  await n.ready
  await n.peer.call('session.start', { cwd: home }) // an agy acp process for the native read
  return { n, session: `agy-${RAW}` }
}

const at = (s) => `2026-01-02T12:00:0${s}Z`
const exportedSteps = [
  { step_index: 0, type: 'USER_INPUT', source: 'USER_EXPLICIT', status: 'DONE', created_at: at(0), content: 'Check the result.' },
  { step_index: 1, type: 'PLANNER_RESPONSE', status: 'DONE', created_at: at(1), tool_calls: [{ name: 'run_command' }, { name: 'mcp_github_search' }] },
  { step_index: 2, type: 'RUN_COMMAND', status: 'DONE', created_at: at(2), content: 'ok' },
]
const native = [
  { type: 'CORTEX_STEP_TYPE_USER_INPUT', metadata: { createdAt: at(0) } },
  { type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE' },
  { type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE' },
  { type: 'CORTEX_STEP_TYPE_MCP_TOOL', status: 'CORTEX_STEP_STATUS_CANCELED', metadata: { toolCall: { name: 'mcp_github_search', argumentsJson: '{"q":"private"}' } } },
  { ...errorStep(DESYNC), status: 'CORTEX_STEP_STATUS_DONE' },
]
const row = (f) => f.n.last('runtime.sessions')?.sessions.find((entry) => entry.session_id === f.session)

test('a runtime-cancelled tool batch after the last input is marked recoverable, naming the tools that did not run', async (t) => {
  const f = await fixture(t, native, exportedSteps)
  const page = await f.n.peer.call('session.items', { session_id: f.session })
  assert.equal(page.items.at(-1).text, `API Error: ${DESYNC} (not run: mcp_github_search)`)
  assert.doesNotMatch(JSON.stringify(page.items), /private/)
  await until('the session row', () => row(f)?.turn_error_code === 'runtime_step_desync')
  assert.equal(row(f).turn_error_kind, 'transient')
})

test('the same error is not recoverable after the companion cancelled the turn', async (t) => {
  const f = await fixture(t, native, exportedSteps)
  await f.n.peer.call('session.interrupt', { session_id: f.session }).catch(() => {})
  const page = await f.n.peer.call('session.items', { session_id: f.session })
  assert.equal(page.items.at(-1).text, `API Error: ${DESYNC}`)
  await until('the session row', () => row(f)?.turn_error === DESYNC)
  assert.equal(row(f).turn_error_kind, undefined)
  assert.equal(row(f).turn_error_code, undefined)
})

test('the same error is not recoverable when a later input follows it', async (t) => {
  const later = [...native, { type: 'CORTEX_STEP_TYPE_USER_INPUT', metadata: { createdAt: at(6) } },
    { type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE' }]
  const f = await fixture(t, later, exportedSteps)
  const page = await f.n.peer.call('session.items', { session_id: f.session })
  const error = page.items.find((item) => /expected pending tool step/.test(item.text || ''))
  assert.ok(error)
  assert.equal(error.text, `API Error: ${DESYNC}`)
})

test('a collision variant after the last input is recoverable without a not-run list', async (t) => {
  const text = 'agent executor error: expected pending tool step at index 4, got status CORTEX_STEP_STATUS_DONE'
  const steps = [...native.slice(0, -1), { ...errorStep(text), status: 'CORTEX_STEP_STATUS_DONE' }]
  const f = await fixture(t, steps, exportedSteps)
  const page = await f.n.peer.call('session.items', { session_id: f.session })
  assert.equal(page.items.at(-1).text, `API Error: ${text}`)
  await until('the session row', () => row(f)?.turn_error_code === 'runtime_step_desync')
  assert.equal(row(f).turn_error, text)
  assert.equal(row(f).turn_error_kind, 'transient')
})
