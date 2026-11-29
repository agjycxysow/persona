// Settings › Messages: browser-local preferences for Messages feed composition.
// Vendor-neutral keys (`messages.*`) transparently migrate legacy `lark.*` keys on first read.
import { useSyncExternalStore } from "react";
export {
  getMessagesHome,
  LEGACY_LARK_HOME_KEY,
  MESSAGES_HOME_KEY,
  messagesHomeShown,
  setMessagesHome,
  useMessagesHome,
} from "./messages-home";

export const MESSAGES_MIX_KEY = "messages.mixAgents";
export const LEGACY_MIX_KEY = "lark.messagesAgents";
export const MESSAGES_CODING_MIX_KEY = "messages.mixCodingAgents";
export const LEGACY_CODING_MIX_KEY = "lark.messagesCodingAgents";
export const MESSAGES_DISABLED_SOURCES_KEY = "messages.disabledSources";

const mixListeners = new Set<() => void>();
const codingListeners = new Set<() => void>();
const sourceListeners = new Set<() => void>();

/** Whether the Messages page mixes in personal AI assistants (on by default). */
export function getMessagesMix(): boolean {
  try {
    const raw = localStorage.getItem(MESSAGES_MIX_KEY);
    if (raw !== null) return raw !== "0";
    const legacy = localStorage.getItem(LEGACY_MIX_KEY);
    if (legacy !== null) {
      localStorage.setItem(MESSAGES_MIX_KEY, legacy === "0" ? "0" : "1");
      localStorage.removeItem(LEGACY_MIX_KEY);
      return legacy !== "0";
    }
    return true;
  } catch {
    return true;
  }
}

export function setMessagesMix(on: boolean): void {
  try {
    localStorage.setItem(MESSAGES_MIX_KEY, on ? "1" : "0");
    localStorage.removeItem(LEGACY_MIX_KEY);
  } catch {
    // storage refused
  }
  mixListeners.forEach((l) => l());
}

/** Whether the Messages page mixes in active coding Agents (off by default). */
export function getMessagesCodingMix(): boolean {
  try {
    const raw = localStorage.getItem(MESSAGES_CODING_MIX_KEY);
    if (raw !== null) return raw === "1";
    const legacy = localStorage.getItem(LEGACY_CODING_MIX_KEY);
    if (legacy !== null) {
      localStorage.setItem(MESSAGES_CODING_MIX_KEY, legacy === "1" ? "1" : "0");
      localStorage.removeItem(LEGACY_CODING_MIX_KEY);
      return legacy === "1";
    }
    return false;
  } catch {
    return false;
  }
}

export function setMessagesCodingMix(on: boolean): void {
  try {
    localStorage.setItem(MESSAGES_CODING_MIX_KEY, on ? "1" : "0");
    localStorage.removeItem(LEGACY_CODING_MIX_KEY);
  } catch {
    // storage refused
  }
  codingListeners.forEach((l) => l());
}

const EMPTY_SOURCES: readonly string[] = [];
const UNSET = Symbol("unset");
let cachedDisabledRaw: string | null | typeof UNSET = UNSET;
let cachedDisabled: readonly string[] = EMPTY_SOURCES;

function parseDisabled(raw: string | null): readonly string[] {
  if (!raw) return EMPTY_SOURCES;
  try {
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return EMPTY_SOURCES;
    const list = [...new Set(parsed.filter((v): v is string => typeof v === "string" && v.length > 0))].sort();
    return list.length ? list : EMPTY_SOURCES;
  } catch {
    return EMPTY_SOURCES;
  }
}

/** Source IDs explicitly disabled in Settings › Messages (all discovered sources are enabled by default). */
export function getDisabledMessagingSources(): readonly string[] {
  try {
    const raw = localStorage.getItem(MESSAGES_DISABLED_SOURCES_KEY);
    if (raw !== cachedDisabledRaw) {
      cachedDisabledRaw = raw;
      cachedDisabled = parseDisabled(raw);
    }
    return cachedDisabled;
  } catch {
    return EMPTY_SOURCES;
  }
}

export function isMessagingSourceEnabled(sourceId: string): boolean {
  return !getDisabledMessagingSources().includes(sourceId);
}

export function setMessagingSourceEnabled(sourceId: string, enabled: boolean): void {
  const cur = new Set(getDisabledMessagingSources());
  if (enabled) cur.delete(sourceId);
  else if (sourceId) cur.add(sourceId);
  const next = [...cur].sort();
  try {
    if (next.length) {
      const raw = JSON.stringify(next);
      localStorage.setItem(MESSAGES_DISABLED_SOURCES_KEY, raw);
      cachedDisabledRaw = raw;
      cachedDisabled = next;
    } else {
      localStorage.removeItem(MESSAGES_DISABLED_SOURCES_KEY);
      cachedDisabledRaw = null;
      cachedDisabled = EMPTY_SOURCES;
    }
  } catch {
    // storage refused
  }
  sourceListeners.forEach((l) => l());
}

if (typeof window !== "undefined") {
  window.addEventListener("storage", (e) => {
    if (e.key === MESSAGES_MIX_KEY || e.key === LEGACY_MIX_KEY || e.key === null) mixListeners.forEach((l) => l());
    if (e.key === MESSAGES_CODING_MIX_KEY || e.key === LEGACY_CODING_MIX_KEY || e.key === null) codingListeners.forEach((l) => l());
    if (e.key === MESSAGES_DISABLED_SOURCES_KEY || e.key === null) {
      cachedDisabledRaw = UNSET;
      sourceListeners.forEach((l) => l());
    }
  });
}

export function useMessagesMix(): boolean {
  return useSyncExternalStore(
    (l) => {
      mixListeners.add(l);
      return () => {
        mixListeners.delete(l);
      };
    },
    getMessagesMix,
    () => true,
  );
}

export function useMessagesCodingMix(): boolean {
  return useSyncExternalStore(
    (l) => {
      codingListeners.add(l);
      return () => {
        codingListeners.delete(l);
      };
    },
    getMessagesCodingMix,
    () => false,
  );
}

export function useDisabledMessagingSources(): readonly string[] {
  return useSyncExternalStore(
    (l) => {
      sourceListeners.add(l);
      return () => {
        sourceListeners.delete(l);
      };
    },
    getDisabledMessagingSources,
    () => EMPTY_SOURCES,
  );
}
