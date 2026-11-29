// The shared Rust core's old-hub AgentView fallback (persona_core::state::legacy_views) through the host replay
// helper's state command, standing in for the app's NAPI coreProjectAgentViews. Set PERSONA_CORE_HOST_REPLAY to
// native/app-core/target/debug/examples/host_replay (`cargo build -p persona-core-ohos --example host_replay`).
import { spawnSync } from 'node:child_process';

export const coreHelper = process.env.PERSONA_CORE_HOST_REPLAY;

export function hostAgentViews(input) {
  if (!coreHelper) throw new Error('PERSONA_CORE_HOST_REPLAY is required for the core AgentView fallback');
  const payload = Buffer.from(JSON.stringify({kind: 'agent_view', input: JSON.parse(input)}));
  const frame = Buffer.alloc(5);
  frame.writeUInt32LE(payload.length + 1, 0);
  frame[4] = 11;
  const result = spawnSync(coreHelper, [], {input: Buffer.concat([frame, payload]), encoding: 'buffer', timeout: 10000,
    maxBuffer: 32 * 1024 * 1024});
  if (result.error || result.status !== 0) throw new Error('core helper failed');
  const size = result.stdout.readUInt32LE(0);
  const body = result.stdout.subarray(5, 4 + size).toString('utf8');
  if (size < 1 || result.stdout[4] !== 1) throw new Error('core rejected the input: ' + body);
  return body;
}
