/**
 * Pure protocol helpers for Orca Phone Terminal Fit (`#19351`),
 * matching `android/feature/terminal/src/main/kotlin/persona/feature/terminal/TerminalViewModel.kt`.
 */

export type TerminalControlState = 'off' | 'starting' | 'active' | 'busy' | 'unsupported' | 'fitted';

export interface TerminalSubscribeParams {
  readonly machineId: string;
  readonly sessionId: string;
  readonly controlRequested: boolean;
  readonly cols: number;
  readonly rows: number;
  readonly takeover: boolean;
  readonly continuing: boolean;
  readonly epoch: string;
  readonly seq: number;
  readonly features: readonly string[];
}

export function buildTerminalSubscribePayload(params: TerminalSubscribeParams): Record<string, Object> {
  const payload: Record<string, Object> = {
    type: 'terminal_subscribe',
    machine_id: params.machineId,
    session_id: params.sessionId
  };
  const supportsControl = params.features.includes('terminal_control');
  const supportsFit = params.features.includes('terminal_fit');
  if (params.controlRequested && supportsControl) {
    payload['control'] = { cols: params.cols, rows: params.rows };
    if (supportsFit) {
      payload['fit'] = true;
    }
  }
  if (params.takeover) {
    payload['takeover'] = true;
  }
  if (params.continuing && params.epoch) {
    payload['epoch'] = params.epoch;
    payload['after_seq'] = params.seq;
  }
  return payload;
}

export function canSendTerminalKeysFallback(
  controlState: TerminalControlState,
  screenControlRequested: boolean
): boolean {
  return controlState === 'fitted' || controlState === 'unsupported' || (controlState === 'off' && screenControlRequested);
}
