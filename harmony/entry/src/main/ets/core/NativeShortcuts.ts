/** Pure-TS home screen quick shortcut parsing & routing (no UI/Ability dependencies). */

export type QuickShortcutId = 'ask_persona' | 'pending_approvals' | 'quick_search' | 'voice_recording';

export interface ShortcutRouteDecision {
  shortcutId: QuickShortcutId;
  dest: 'assistant' | 'agents' | 'search' | 'recording';
  autoStart: boolean;
}

const VALID_SHORTCUT_IDS: readonly QuickShortcutId[] = [
  'ask_persona',
  'pending_approvals',
  'quick_search',
  'voice_recording'
];

export function isQuickShortcutId(raw: string): raw is QuickShortcutId {
  for (let i = 0; i < VALID_SHORTCUT_IDS.length; i++) {
    if (VALID_SHORTCUT_IDS[i] === raw) return true;
  }
  return false;
}

/**
 * Extracts and validates the `personaShortcut` parameter from a Want.
 * Rejects control characters, oversized strings, or unknown shortcut IDs.
 */
export function parseShortcutWant(parameters?: Record<string, Object>): QuickShortcutId | undefined {
  if (!parameters) return undefined;
  const raw = parameters['personaShortcut'];
  if (typeof raw !== 'string') return undefined;
  if (/[\u0000-\u001f\u007f]/.test(raw)) return undefined;
  const trimmed = raw.trim();
  if (!trimmed || trimmed.length > 63) return undefined;
  return isQuickShortcutId(trimmed) ? trimmed : undefined;
}

/**
 * Maps a validated home screen shortcut ID to a clean destination without leaking across profiles.
 */
export function resolveShortcutRoute(shortcutId: QuickShortcutId): ShortcutRouteDecision {
  switch (shortcutId) {
    case 'ask_persona':
      return { shortcutId: 'ask_persona', dest: 'assistant', autoStart: false };
    case 'pending_approvals':
      return { shortcutId: 'pending_approvals', dest: 'agents', autoStart: false };
    case 'quick_search':
      return { shortcutId: 'quick_search', dest: 'search', autoStart: false };
    case 'voice_recording':
      return { shortcutId: 'voice_recording', dest: 'recording', autoStart: false };
  }
}

export function shouldShowPendingApprovalsShortcut(pendingCount: number, connected: boolean, demo: boolean): boolean {
  if (demo || !connected) return false;
  return Number.isFinite(pendingCount) && pendingCount > 0;
}
