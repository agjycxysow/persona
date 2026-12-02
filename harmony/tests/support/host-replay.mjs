import { accessSync, constants } from 'node:fs';

export const helperPath = process.env.PERSONA_CORE_HOST_REPLAY;
if (!helperPath) {
  throw new Error('Build host_replay with `cargo build --locked -p persona-core-ohos --example host_replay` ' +
    'in native/app-core and set PERSONA_CORE_HOST_REPLAY to the executable.');
}
accessSync(helperPath, constants.X_OK);
