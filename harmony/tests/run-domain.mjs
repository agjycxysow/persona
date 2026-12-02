import { run } from 'node:test';
import { spec } from 'node:test/reporters';
import { fileURLToPath } from 'node:url';

const files = [fileURLToPath(new URL('./domain/domain.test.mjs', import.meta.url))];
const tests = run({ files, timeout: 60_000, signal: AbortSignal.timeout(120_000) });
tests.on('test:fail', () => { process.exitCode = 1; });
tests.compose(spec).pipe(process.stdout);
