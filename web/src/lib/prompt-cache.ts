// An Agent's prompt cache (#18249, docs/integrations/claude-integration.md "Expired prompt cache"): the node sends
// when it most likely expires (Session.prompt_cache); the chat shows one line over the composer from then on. This is
// only the clock: the line and its cost estimate load with it (views/chat/PromptCacheNotice.tsx).

import { useEffect, useState } from "react";
import type { PromptCache } from "./prompt-cache-wire";

/** The longest a browser timer waits (about 24.8 days); a later expiry is checked again after it. */
const MAX_TIMER_MS = 2 ** 31 - 1;

/** Whether `cache` has expired at `now` (ms): at or after its `expires_at`. An unreadable time never expires. */
export function promptCacheExpired(cache: PromptCache, now: number): boolean {
  const at = Date.parse(cache.expires_at);
  return Number.isFinite(at) && now >= at;
}

/** Whether `cache` has expired, turning true at its `expires_at` while the chat is open; false without one. */
export function usePromptCacheExpired(cache: PromptCache | undefined): boolean {
  const expiresAt = cache?.expires_at;
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!expiresAt) return;
    const left = Date.parse(expiresAt) - Date.now();
    setNow(Date.now());
    if (!Number.isFinite(left) || left <= 0) return;
    const timer = window.setTimeout(() => setNow(Date.now()), Math.min(left + 10, MAX_TIMER_MS));
    return () => clearTimeout(timer);
  }, [expiresAt]);
  return cache !== undefined && promptCacheExpired(cache, now);
}
