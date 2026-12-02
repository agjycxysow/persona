import { after } from 'node:test';

// Called inside the owning test. Node binds after() to that test, including during async fixture setup.
export function testFixture(Type, dispose) {
  return (...args) => {
    const resource = new Type(...args);
    after(() => dispose(resource), { timeout: 5000 });
    return resource;
  };
}

// Client tests replace storage and transport with partial fakes. Shut down their scheduling without issuing writes.
export function stopClientTimers(client) {
  client.foreground = false;
  client.stopReconnect();
  client.cancelDraftTimer();
  clearTimeout(client.feedbackTimer);
  clearTimeout(client.feedTimer);
  for (const view of client.views.values()) stopClientTimers(view);
}

// A refused operation will never call the fixture. Bound the wait even if both sides stall.
export async function waitForRequest(started, operation) {
  let timer;
  const deadline = new Promise((_, reject) => {
    timer = setTimeout(() => reject(new Error('timed out waiting for the fixture request')), 5000);
  });
  try {
    const finished = operation.then(() => { throw new Error('operation finished before the expected request'); });
    await Promise.race([started, finished, deadline]);
  } finally {
    clearTimeout(timer);
  }
}
