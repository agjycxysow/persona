/**
 * Pure-TS cross-device UI continuation state (`EntryAbility.onContinue` / `onWindowStageRestore`).
 * Strictly whitelists non-secret navigation state and drops any credentials, tokens, or URLs.
 */

export const CONTINUATION_STATE_VERSION: number = 1;
export const CONTINUATION_MAX_SECTION: number = 11;
export const CONTINUATION_MAX_ID_LEN: number = 128;
export const CONTINUATION_MAX_PROFILE_SCOPE_LEN: number = 80;
export const CONTINUATION_MAX_DRAFT_PREVIEW_LEN: number = 2000;
export const CONTINUATION_MAX_WORKBENCH_TAB: number = 2;

export interface ContinuationState {
  version: number;
  section: number;
  routeKind: string;
  machineId: string;
  sessionId: string;
  draftPreview: string;
  workbenchTab: number;
  demoMode: boolean;
  profileScope: string;
}

export type ContinuationSnapshot = ContinuationState;

export interface ContinuationStateInput {
  version?: number;
  section?: number;
  routeKind?: string;
  machineId?: string;
  sessionId?: string;
  draftPreview?: string;
  workbenchTab?: number;
  demoMode?: boolean;
  profileScope?: string;
}

const ALLOWED_ROUTE_KINDS: readonly string[] = [
  '',
  'conversation',
  'session',
  'todo',
  'knowledge',
  'health',
  'inbox',
  'settings',
  'projects',
  'agents',
  'devices',
  'recordings'
];

function sanitizeIdField(value: Object | string | undefined): string {
  if (typeof value !== 'string') return '';
  let clean = '';
  for (let i = 0; i < value.length && clean.length < CONTINUATION_MAX_ID_LEN; i++) {
    const code = value.charCodeAt(i);
    if (code >= 0x20 && code !== 0x7f) {
      clean += value.charAt(i);
    }
  }
  return clean.trim();
}

function sanitizeDraftPreview(value: Object | string | undefined): string {
  if (typeof value !== 'string') return '';
  let clean = '';
  for (let i = 0; i < value.length && clean.length < CONTINUATION_MAX_DRAFT_PREVIEW_LEN; i++) {
    const ch = value.charAt(i);
    const code = value.charCodeAt(i);
    if (ch === '\r') continue;
    if (ch === '\n' || ch === '\t' || (code >= 0x20 && code !== 0x7f)) {
      clean += ch;
    }
  }
  return clean;
}

function sanitizeProfileScope(value: Object | string | undefined): string {
  if (typeof value !== 'string') return '';
  const trimmed = value.trim();
  if (!trimmed) return '';
  if (/:\/\/|[@?=#\s]/.test(trimmed)) return '';
  if (/\b(?:bearer|token|password|secret|cookie|auth)\b/i.test(trimmed)) return '';
  let clean = '';
  for (let i = 0; i < trimmed.length && clean.length < CONTINUATION_MAX_PROFILE_SCOPE_LEN; i++) {
    const code = trimmed.charCodeAt(i);
    if (code >= 0x21 && code !== 0x7f) {
      clean += trimmed.charAt(i);
    }
  }
  return clean;
}

function sanitizeRouteKind(value: Object | string | undefined): string {
  if (typeof value !== 'string') return '';
  const trimmed = value.trim();
  return ALLOWED_ROUTE_KINDS.includes(trimmed) ? trimmed : '';
}

function clampInt(value: Object | number | undefined, min: number, max: number, fallback: number): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) return fallback;
  const n = Math.floor(value);
  if (n < min) return min;
  if (n > max) return max;
  return n;
}

function hasRestorableContent(state: ContinuationState): boolean {
  return state.section > 0 ||
    state.routeKind.length > 0 ||
    state.machineId.length > 0 ||
    state.sessionId.length > 0 ||
    state.draftPreview.trim().length > 0 ||
    state.workbenchTab > 0 ||
    state.demoMode;
}

export function buildContinuationState(input: ContinuationStateInput | Record<string, Object>): ContinuationState | undefined {
  const rec = input as Record<string, Object>;
  const versionRaw = rec['version'];
  let version = CONTINUATION_STATE_VERSION;
  if (versionRaw !== undefined) {
    if (typeof versionRaw !== 'number' || !Number.isFinite(versionRaw) || Math.floor(versionRaw) < 1) {
      return undefined;
    }
    version = Math.floor(versionRaw);
  }
  const demoMode = rec['demoMode'] === true;
  const rawScope = sanitizeProfileScope(rec['profileScope']);
  const state: ContinuationState = {
    version: version,
    section: clampInt(rec['section'], 0, CONTINUATION_MAX_SECTION, 0),
    routeKind: sanitizeRouteKind(rec['routeKind']),
    machineId: sanitizeIdField(rec['machineId']),
    sessionId: sanitizeIdField(rec['sessionId']),
    draftPreview: sanitizeDraftPreview(rec['draftPreview']),
    workbenchTab: clampInt(rec['workbenchTab'], 0, CONTINUATION_MAX_WORKBENCH_TAB, 0),
    demoMode: demoMode,
    profileScope: demoMode ? 'demo' : rawScope
  };
  return hasRestorableContent(state) ? state : undefined;
}

export function encodeContinuationState(input: ContinuationStateInput | Record<string, Object>): string {
  const clean = buildContinuationState(input);
  if (!clean) return '';
  return JSON.stringify(clean);
}

export function decodeContinuationState(raw: Object | string | undefined | null): ContinuationState | undefined {
  if (raw === undefined || raw === null) return undefined;
  let parsed: Object;
  if (typeof raw === 'string') {
    const trimmed = raw.trim();
    if (!trimmed) return undefined;
    try {
      parsed = JSON.parse(trimmed) as Object;
    } catch (_) {
      return undefined;
    }
  } else if (typeof raw === 'object' && !Array.isArray(raw)) {
    parsed = raw;
  } else {
    return undefined;
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return undefined;
  }
  return buildContinuationState(parsed as Record<string, Object>);
}
