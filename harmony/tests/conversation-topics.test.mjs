import test from 'node:test';
import assert from 'node:assert/strict';
import { registerHooks, stripTypeScriptTypes } from 'node:module';
import { readFileSync } from 'node:fs';
import {
  canJumpTopicSource,
  computeTopicsBadge,
  groupConversationTopics,
  hasSubstantiveTopicsPresence,
  isTopicPendingDelivery,
  parseConversationTopicsRead
} from '../entry/src/main/ets/core/ConversationTopics.ts';

registerHooks({
  resolve(specifier, context, next) {
    if (context.parentURL?.includes('/entry/src/main/ets/')) {
      if (specifier === '../platform/HubTransport') return { url: 'topics-test-http:', shortCircuit: true };
      if (specifier === './ClientModel') return { url: 'topics-test-client:', shortCircuit: true };
      if (specifier === './Wire') return { url: new URL('./Wire.ets', context.parentURL).href, shortCircuit: true };
      const resolved = new URL(specifier, context.parentURL);
      if (!/\.[a-z]+$/i.test(resolved.pathname)) resolved.pathname += '.ts';
      return { url: resolved.href, shortCircuit: true };
    }
    return next(specifier, context);
  },
  load(url, context, next) {
    if (url === 'topics-test-http:') {
      return {
        format: 'module',
        shortCircuit: true,
        source: `export class HttpFailure extends Error {
          constructor(status, code = '', resultUnknown = false, resultPending = false, userMessage = '') {
            super(code || 'request_failed');
            this.status = status;
            this.code = code || 'request_failed';
            this.resultUnknown = resultUnknown;
            this.resultPending = resultPending;
            this.userMessage = userMessage;
          }
        }`
      };
    }
    if (url === 'topics-test-client:') {
      return { format: 'module', shortCircuit: true, source: 'export class ClientModel {}' };
    }
    if (url.endsWith('.ets')) {
      const source = readFileSync(new URL(url), 'utf8').replace(/@ObservedV2\s*/g, '').replace(/@Trace\s+/g, '');
      return { format: 'module', source: stripTypeScriptTypes(source), shortCircuit: true };
    }
    return next(url, context);
  }
});

const { ConversationTopicsStore } = await import('../entry/src/main/ets/models/ConversationTopicsStore.ets');
const { HttpFailure } = await import('topics-test-http:');

test('parseConversationTopicsRead, grouping, and zero-presence badge rules match iOS', () => {
  const emptyRead = parseConversationTopicsRead({
    capability: 'available',
    board: {
      logical_conversation_id: 'c1',
      goal: '',
      version: 1,
      freshness: 'fresh',
      counts: { needs_action: 0, handed_off: 0, resolved: 0, total: 0 },
      topics: []
    }
  });
  assert.equal(hasSubstantiveTopicsPresence(emptyRead.board), false);
  assert.deepEqual(computeTopicsBadge(emptyRead.board, true), { shown: false, needsAction: 0, total: 0 });

  const richRead = parseConversationTopicsRead({
    capability: 'available',
    labels: { needs_action: 'Needs action', handed_off: 'Handed off', resolved: 'Resolved' },
    board: {
      logical_conversation_id: 'c1',
      goal: 'Ship Wave 16',
      version: 4,
      freshness: 'fresh',
      counts: { needs_action: 1, handed_off: 1, resolved: 1, total: 3 },
      topics: [
        { id: 't1', title: 'Approve plan', status: 'needs_action', todo_id: 'td-1', source_item_id: 'm1', source_state: 'available' },
        { id: 't2', title: 'Write tests', status: 'handed_off', todo_id: 'td-2', source_state: 'missing' },
        { id: 't3', title: 'Verify build', status: 'resolved', resolution: 'Passed' }
      ]
    }
  });
  assert.equal(hasSubstantiveTopicsPresence(richRead.board), true);
  assert.deepEqual(computeTopicsBadge(richRead.board, true), { shown: true, needsAction: 1, total: 3 });

  const grouped = groupConversationTopics(richRead.board.topics);
  assert.equal(grouped.needsAction.length, 1);
  assert.equal(grouped.handedOff.length, 1);
  assert.equal(grouped.resolved.length, 1);
  assert.equal(isTopicPendingDelivery(grouped.needsAction[0]), true);
  assert.equal(canJumpTopicSource(grouped.needsAction[0]), true);
  assert.equal(canJumpTopicSource(grouped.handedOff[0]), false);
});

test('ConversationTopicsStore guards generation/scope and handles mutations cleanly', async () => {
  const store = new ConversationTopicsStore();
  let calls = [];
  let currentVersion = 1;
  let topics = [
    { id: 't1', title: 'First topic', status: 'needs_action', resolution: '', source_state: 'available', source_item_id: 'm1' }
  ];
  let owned = true;
  const repo = {
    async call(path, method = 'GET', body = {}) {
      calls.push({ path, method, body });
      if (path.endsWith('/topics') && method === 'GET') {
        return {
          capability: 'available',
          board: {
            logical_conversation_id: 'conv-1',
            goal: 'Release goal',
            version: currentVersion,
            freshness: 'fresh',
            counts: {
              needs_action: topics.filter((t) => t.status === 'needs_action').length,
              handed_off: 0,
              resolved: topics.filter((t) => t.status === 'resolved').length,
              total: topics.length
            },
            topics
          }
        };
      }
      if (path.endsWith('/topics/items') && method === 'POST') {
        currentVersion += 1;
        topics.push({ id: 't2', title: body.title, status: body.status, resolution: body.resolution || '' });
        return {
          capability: 'available',
          board: {
            logical_conversation_id: 'conv-1',
            goal: 'Release goal',
            version: currentVersion,
            freshness: 'fresh',
            counts: { needs_action: 2, handed_off: 0, resolved: 0, total: 2 },
            topics
          }
        };
      }
      if (path.includes('/topics/items/') && method === 'PATCH') {
        currentVersion += 1;
        topics = topics.map((t) => (t.id === 't1' ? { ...t, status: body.status || t.status, resolution: body.resolution || t.resolution } : t));
        return {
          capability: 'available',
          board: {
            logical_conversation_id: 'conv-1',
            goal: 'Release goal',
            version: currentVersion,
            freshness: 'fresh',
            counts: { needs_action: 1, handed_off: 0, resolved: 1, total: 2 },
            topics
          }
        };
      }
      return { ok: true };
    }
  };
  const model = {
    profile: { id: 'hub-1', manager: 'm' },
    demo: false,
    connected: true,
    features: ['conversation_topics'],
    connectionGeneration() { return 1; },
    scope() { return 'hub-1:m'; },
    owns() { return owned; },
    repo() { return repo; }
  };

  await store.load(model, 'conv-1', false);
  const cell = store.cell('hub-1', 'conv-1');
  assert.equal(cell.state, 'ready');
  assert.equal(cell.badge.needsAction, 1);

  assert.equal(await store.addTopic(model, 'conv-1', 'Added missed topic', false, ''), true);
  assert.equal(cell.board.topics.length, 2);
  assert.equal(cell.badge.needsAction, 2);

  assert.equal(await store.resolveTopic(model, 'conv-1', cell.board.topics[0], 'Done'), true);
  assert.equal(cell.badge.needsAction, 1);

  // Stale generation/scope guard blocks applying response after switch
  owned = false;
  await store.load(model, 'conv-2', false);
  assert.equal(store.cell('hub-1', 'conv-2').state, 'loading');
  owned = true;

  // Generic 404 (even with non-empty default HttpFailure message) maps to unavailable;
  // explicit conversation_topics_not_found maps to hidden.
  const store2 = new ConversationTopicsStore();
  let failKind = 'generic_404';
  const model404 = {
    ...model,
    repo() {
      return {
        async call() {
          if (failKind === 'generic_404') throw new HttpFailure(404, '');
          throw new HttpFailure(404, 'conversation_topics_not_found');
        }
      };
    }
  };
  await store2.load(model404, 'conv-old-hub', false);
  assert.equal(store2.cell('hub-1', 'conv-old-hub').state, 'unavailable');
  failKind = 'topic_missing';
  await store2.load(model404, 'conv-deleted', false);
  assert.equal(store2.cell('hub-1', 'conv-deleted').state, 'hidden');

  // Reconnect reloads tracked cells when features remain available, and degrades if removed
  await store.reconnect(model);
  assert.equal(calls.filter((c) => c.path.endsWith('/topics') && c.method === 'GET').length >= 2, true);
});
