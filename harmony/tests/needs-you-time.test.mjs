import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  DEFAULT_NEEDS_YOU_TIME_STRINGS,
  formatNeedsYouTimeLine,
  formatNeedsYouTimeParts,
  interactionNeedsYouTime,
  projectNeedsYouFixture,
  sessionNeedsYouTime,
  todoAskNeedsYouTime
} from '../entry/src/main/ets/core/NeedsYouTime.ts';

test('replays spec/fixtures/needs-you/cases.json row grouping, ordering, and counts', () => {
  const fixture = JSON.parse(readFileSync(new URL('../../spec/fixtures/needs-you/cases.json', import.meta.url), 'utf8'));
  assert.ok(Array.isArray(fixture.cases) && fixture.cases.length > 0);
  for (const c of fixture.cases) {
    const projected = projectNeedsYouFixture(c.input);
    assert.deepEqual(
      projected.rows.map((r) => ({ id: r.id, cards: r.cards })),
      c.expected.rows,
      `rows mismatch for ${c.name}`
    );
    assert.deepEqual(
      projected.badgeRows.map((r) => ({ id: r.id, cards: r.cards })),
      c.expected.badge_rows,
      `badge_rows mismatch for ${c.name}`
    );
    assert.equal(projected.badge, c.expected.badge, `badge mismatch for ${c.name}`);
    assert.equal(projected.header, c.expected.header, `header mismatch for ${c.name}`);
  }
});

test('formatNeedsYouTimeLine formats Asked duration, due clock, <1h amber soon, and overdue red', () => {
  const now = Date.UTC(2026, 10, 10, 17, 15, 0);
  const askedAt = new Date(now - 12 * 60_000).toISOString();
  const dueLater = new Date(now + 95 * 60_000).toISOString();
  const dueSoon = new Date(now + 25 * 60_000).toISOString();
  const overdueAt = new Date(now - 10 * 60_000).toISOString();

  const ixTime = interactionNeedsYouTime({
    kind: 'question',
    created_at: askedAt,
    deadline: dueLater
  });
  assert.ok(ixTime);
  const normalParts = formatNeedsYouTimeParts(ixTime, now, DEFAULT_NEEDS_YOU_TIME_STRINGS);
  assert.equal(normalParts[0].text, 'Asked 12 min ago');
  assert.equal(normalParts[0].tone, 'normal');
  assert.match(normalParts[1].text, /^due \d{2}:\d{2}$/);
  assert.equal(normalParts[1].tone, 'normal');

  const soonLine = formatNeedsYouTimeLine(
    interactionNeedsYouTime({ kind: 'question', created_at: askedAt, deadline: dueSoon }),
    now,
    DEFAULT_NEEDS_YOU_TIME_STRINGS
  );
  assert.equal(soonLine.tone, 'soon');
  assert.ok(soonLine.text.includes('Asked 12 min ago'));
  assert.ok(soonLine.text.includes('25 min left'));

  const overdueLine = formatNeedsYouTimeLine(
    interactionNeedsYouTime({ kind: 'question', created_at: askedAt, deadline: overdueAt, reversible: false }),
    now,
    DEFAULT_NEEDS_YOU_TIME_STRINGS
  );
  assert.equal(overdueLine.tone, 'overdue');
  assert.ok(overdueLine.text.includes('overdue by 10 min'));
  assert.ok(overdueLine.text.includes('still waiting'));

  // Session waiting time and todo ask waiting time
  const sess = sessionNeedsYouTime({ state_since: askedAt });
  assert.equal(formatNeedsYouTimeLine(sess, now).text, '12 min ago');
  const todoAsk = todoAskNeedsYouTime({
    ask: { asked_at: askedAt, outcome: 'decide', deadline: dueSoon, default: 'never' }
  });
  assert.equal(formatNeedsYouTimeLine(todoAsk, now).tone, 'soon');

  // Unparseable or epoch-zero dates are rejected cleanly
  assert.equal(interactionNeedsYouTime({ created_at: '1970-01-01T00:00:00Z' }), undefined);
});
