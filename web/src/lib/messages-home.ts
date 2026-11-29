// Settings › Messages › "Show Messages in sidebar": off by default, kept per browser.
// Read with the lark module descriptor before the module's code loads, so keep this file minimal.
// Migrates legacy `lark.homeMessages` transparently into the vendor-neutral `messages.home` key.
import { useSyncExternalStore } from "react";

export const MESSAGES_HOME_KEY = "messages.home";
export const LEGACY_LARK_HOME_KEY = "lark.homeMessages";
const listeners = new Set<() => void>();

export function getMessagesHome(): boolean {
  try {
    const raw = localStorage.getItem(MESSAGES_HOME_KEY);
    if (raw !== null) return raw === "1";
    const legacy = localStorage.getItem(LEGACY_LARK_HOME_KEY);
    if (legacy === "1") {
      localStorage.setItem(MESSAGES_HOME_KEY, "1");
      localStorage.removeItem(LEGACY_LARK_HOME_KEY);
      return true;
    }
    return false;
  } catch {
    return false;
  }
}

export function setMessagesHome(on: boolean): void {
  try {
    if (on) localStorage.setItem(MESSAGES_HOME_KEY, "1");
    else localStorage.setItem(MESSAGES_HOME_KEY, "0");
    localStorage.removeItem(LEGACY_LARK_HOME_KEY);
  } catch {
    // storage refused (private mode): nothing to keep it in
  }
  listeners.forEach((l) => l());
}

if (typeof window !== "undefined") {
  window.addEventListener("storage", (e) => {
    if (e.key === MESSAGES_HOME_KEY || e.key === LEGACY_LARK_HOME_KEY || e.key === null) {
      listeners.forEach((l) => l());
    }
  });
}

const subscribeHome = (l: () => void) => {
  listeners.add(l);
  return () => {
    listeners.delete(l);
  };
};

/** Whether this browser shows the Messages page in the sidebar (off unless turned on). */
export function useMessagesHome(): boolean {
  return useSyncExternalStore(subscribeHome, getMessagesHome, () => false);
}

/** The switch as the module host reads a sidebar entry's condition (core/module-host.ts ModuleNavItem `shown`). */
export const messagesHomeShown = { get: getMessagesHome, subscribe: subscribeHome };
