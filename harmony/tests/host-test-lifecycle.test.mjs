import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

function runFailingTest(args) {
  const env = { ...process.env };
  delete env.PERSONA_CORE_HOST_REPLAY;
  delete env.NODE_TEST_CONTEXT;

  // Run node:test in the child itself so the watchdog owns the whole probe.
  const result = spawnSync(process.execPath, args, { env, encoding: 'utf8', timeout: 5000, killSignal: 'SIGKILL' });
  assert.ifError(result.error);
  assert.equal(result.status, 1, result.stderr + result.stdout);
  return result;
}

test('a missing replay helper makes the Agent workspace suite fail promptly', () => {
  const file = fileURLToPath(new URL('./agent-workspace.test.mjs', import.meta.url));
  const result = runFailingTest([file]);
  assert.match(result.stderr, /set PERSONA_CORE_HOST_REPLAY to the executable/);
});

test('a failed async setup releases its live fixture before the next test', () => {
  const fixtures = new URL('./support/test-resources.mjs', import.meta.url);
  const result = runFailingTest(['--input-type=module', '--eval', `
    import assert from 'node:assert/strict';
    import test from 'node:test';
    import { testFixture } from ${JSON.stringify(fixtures.href)};
    let disposed = false;
    class Poller { timer = setInterval(() => {}, 30_000); }
    const createPoller = testFixture(Poller, async poller => {
      await Promise.resolve();
      clearInterval(poller.timer);
      disposed = true;
    });
    test('setup fails', async () => {
      await Promise.resolve();
      createPoller();
      assert.fail('intentional failure after starting the interval');
    });
    test('next test', () => {
      assert.equal(disposed, true);
      process.stderr.write('fixture already released');
    });
  `]);
  assert.match(result.stdout, /intentional failure after starting the interval/);
  assert.match(result.stderr, /fixture already released/);
});
