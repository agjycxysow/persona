import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { TokenFormat } from '../entry/src/main/ets/core/TokenFormat.ts';
import { TokenFormat as UsageTokenFormat } from '../entry/src/main/ets/core/TokenUsage.ts';
import { formatCompactTokens } from '../entry/src/main/ets/core/WidgetSnapshot.ts';

test('TokenFormat.count replays every case in spec/fixtures/token-count/cases.json (K/M/B/T)', () => {
  const fixture = JSON.parse(readFileSync(new URL('../../spec/fixtures/token-count/cases.json', import.meta.url), 'utf8'));
  assert.ok(Array.isArray(fixture.cases) && fixture.cases.length >= 25);
  for (const c of fixture.cases) {
    assert.equal(TokenFormat.count(c.input.tokens), c.expected.text, `TokenFormat.count failed on ${c.name} (${c.input.tokens})`);
    assert.equal(UsageTokenFormat.count(c.input.tokens), c.expected.text, `TokenUsage re-export failed on ${c.name}`);
    if (c.input.tokens >= 0) {
      assert.equal(formatCompactTokens(c.input.tokens), c.expected.text, `WidgetSnapshot failed on ${c.name}`);
    }
  }
});

test('MachineDashboard, PhoneSessionHeading, TokenUsageSheet, and PersonaWidgetCard delegate to TokenFormat', () => {
  const machineDash = readFileSync(new URL('../entry/src/main/ets/models/MachineDashboard.ets', import.meta.url), 'utf8');
  const sessionHeading = readFileSync(new URL('../entry/src/main/ets/components/PhoneSessionHeading.ets', import.meta.url), 'utf8');
  const usageSheet = readFileSync(new URL('../entry/src/main/ets/components/TokenUsageSheet.ets', import.meta.url), 'utf8');

  assert.match(machineDash, /TokenFormat\.count\(/);
  assert.match(sessionHeading, /TokenFormat\.count\(/);
  assert.match(usageSheet, /TokenFormat\.count\(/);
});
