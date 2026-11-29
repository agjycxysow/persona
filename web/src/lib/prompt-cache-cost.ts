// What an expired prompt cache costs the next message (#18249): the tokens it writes to the cache again instead of
// reading them from it, at the catalog's reference price for the session's model (lib/turn-cost.ts prices replies the
// same way). Loaded with the line over the composer (views/chat/PromptCacheNotice.tsx), never on the first screen.
// spec/fixtures/prompt-cache pins it, the same as Apple's PromptCacheText.

import type { PanelPrice } from "./model-panel";
import type { PromptCache } from "./prompt-cache-wire";
import { modelCost, type ModelTokens } from "./turn-cost";

const none = { model: "", in: 0, out: 0, cache_read: 0, cache_write: 0, cache_write_1h: 0 } satisfies ModelTokens;

/** How many US dollars more the next message costs than with a warm cache: `rewrite_tokens` written for the cache's
 *  lifetime (an hour's at `cache_write_1h`, else `cache_write`; an unreported lifetime at the cheaper five-minute
 *  price, so the estimate never overstates) minus the same tokens read. Null without a price for both. */
export function promptCacheExtraUsd(cache: PromptCache, price: PanelPrice | null | undefined): number | null {
  const n = cache.rewrite_tokens;
  if (!price || !(n > 0)) return null;
  const write = modelCost({ ...none, cache_write: n, cache_write_1h: cache.ttl === "one_hour" ? n : 0 }, price);
  const read = modelCost({ ...none, cache_read: n }, price);
  return write === null || read === null ? null : Math.max(0, write - read);
}
