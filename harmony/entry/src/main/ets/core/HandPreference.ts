/** Pure-TS adaptive one-handed reachability preference & alignment resolution. */

export type HandPreferenceMode = 'auto' | 'left' | 'right';
export type EffectiveHandSide = 'left' | 'right';
export type DetectedHandState = EffectiveHandSide | 'unknown';

export const HAND_PREFERENCE_MODES: readonly HandPreferenceMode[] = ['auto', 'left', 'right'];

export function normalizeHandPreferenceMode(raw: Object | undefined): HandPreferenceMode {
  if (raw === 'left') return 'left';
  if (raw === 'right') return 'right';
  return 'auto';
}

/** Maps `@ohos.multimodalAwareness.motion` `OperatingHandStatus` numeric values cleanly. */
export function resolveOperatingHandStatus(status: number | undefined): DetectedHandState {
  if (status === 1) return 'left';
  if (status === 2) return 'right';
  return 'unknown';
}

export function resolveEffectiveHandSide(
  mode: HandPreferenceMode,
  detected: DetectedHandState = 'unknown'
): EffectiveHandSide {
  if (mode === 'left') return 'left';
  if (mode === 'right') return 'right';
  return detected === 'left' ? 'left' : 'right';
}

export function handAlignedEdge(side: EffectiveHandSide): 'start' | 'end' {
  return side === 'left' ? 'start' : 'end';
}
