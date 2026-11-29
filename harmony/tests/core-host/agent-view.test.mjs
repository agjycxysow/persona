// Replays every spec/fixtures/agent-view case through the real Rust core's old-hub AgentView fallback, the
// projection behind HarmonyOS's NAPI coreProjectAgentViews, through the host helper's state command.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { hostAgentViews } from '../agent-view-core.mjs';

const { version, cases } = JSON.parse(readFileSync(new URL('../../../spec/fixtures/agent-view/cases.json', import.meta.url), 'utf8'));

test('the core fallback reads every agent-view case as the manager decides', () => {
  assert.equal(version, 1);
  assert.ok(cases.length >= 20, 'the corpus shrank');
  for (const { name, input, expected } of cases) {
    assert.deepEqual(JSON.parse(hostAgentViews(JSON.stringify(input))).views, expected.views, name);
  }
});

test('a wrong expectation is caught and malformed input is refused', () => {
  const [first] = cases;
  const actual = JSON.parse(hostAgentViews(JSON.stringify(first.input))).views;
  assert.notDeepEqual(actual, [{ ...first.expected.views[0], view: { phase: 'idle', rank: 40 } }]);
  assert.throws(() => hostAgentViews(JSON.stringify({ sessions: 'nope' })), /core rejected/);
});
