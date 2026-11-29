import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import type { PanelPrice } from "./model-panel";
import { promptCacheExtraUsd } from "./prompt-cache-cost";
import { promptCacheExpired } from "./prompt-cache";
import type { PromptCache } from "./prompt-cache-wire";

// The expired prompt cache line's clock and cost (spec/fixtures/prompt-cache, #18249): Apple's PromptCacheTests replays
// the same cases.
const fixture = JSON.parse(readFileSync(new URL("../../../spec/fixtures/prompt-cache/cases.json", import.meta.url), "utf8")) as {
  cases: {
    name: string;
    input: { prompt_cache: PromptCache; now: string; price: PanelPrice | null };
    expected: { expired: boolean; extra_usd: number | null };
  }[];
};

describe("prompt cache fixtures", () => {
  it.each(fixture.cases.map((c) => [c.name, c] as const))("%s", (_, c) => {
    expect(promptCacheExpired(c.input.prompt_cache, Date.parse(c.input.now))).toBe(c.expected.expired);
    const extra = promptCacheExtraUsd(c.input.prompt_cache, c.input.price);
    if (c.expected.extra_usd === null) expect(extra).toBeNull();
    else expect(extra).toBeCloseTo(c.expected.extra_usd, 2);
  });

  it("never expires a cache whose time it cannot read", () => {
    expect(promptCacheExpired({ expires_at: "soon", ttl: "one_hour", rewrite_tokens: 300_000 }, Date.now())).toBe(false);
  });
});
