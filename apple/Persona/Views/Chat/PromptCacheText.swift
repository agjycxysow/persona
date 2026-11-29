import Foundation
import PersonaWire

/// The line over an Agent's composer once its prompt cache has most likely expired (#18249, docs/integrations/
/// claude-integration.md "Expired prompt cache"): the next message writes the whole context to the cache again, about
/// so many tokens and, when the catalog prices the model, about so much more than usual. The web's
/// `lib/prompt-cache.ts` and `lib/prompt-cache-cost.ts`; spec/fixtures/prompt-cache pins both.
enum PromptCacheText {
    /// When `cache` most likely expires; nil for a time this app cannot read (then it never expires).
    static func expiresAt(_ cache: PromptCache) -> Date? {
        (try? Date(cache.expiresAt, strategy: .iso8601))
            ?? (try? Date(cache.expiresAt, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true)))
    }

    /// Whether `cache` has expired at `now`: at or after its expiry.
    static func expired(_ cache: PromptCache, now: Date) -> Bool {
        guard let at = expiresAt(cache) else { return false }
        return now >= at
    }

    /// How many US dollars more the next message costs than with a warm cache, at the catalog's `price` for the model:
    /// `rewriteTokens` written for the cache's lifetime (an hour's at `cacheWrite1h`, else `cacheWrite`; an unreported
    /// lifetime at the cheaper five-minute price, so the estimate never overstates) minus the same tokens read (the
    /// reply bar's `modelCost`). Nil without a price for both.
    static func extraUSD(_ cache: PromptCache, price: ModelPrice?) -> Double? {
        let n = Int64(cache.rewriteTokens)
        guard let price, n > 0 else { return nil }
        let write = modelCost(ModelTokens(model: "", cacheWrite: n, cacheWrite1h: cache.ttl == .oneHour ? n : 0), price)
        let read = modelCost(ModelTokens(model: "", cacheRead: n), price)
        guard let write, let read else { return nil }
        return max(0, write - read)
    }

    /// The first sentence, by the cache's lifetime; one this app does not know reads as unreported.
    static func lead(_ ttl: PromptCacheTTL) -> String {
        switch ttl {
        case .fiveMinutes: String(localized: "Idle for over 5 minutes, so its cache has likely expired.")
        case .oneHour: String(localized: "Idle for over an hour, so its cache has likely expired.")
        case .unreported, .unknown: String(localized: "Idle for a while, so its cache may have expired.")
        }
    }

    /// The whole line: the lead, then the tokens and, with `extra`, about how much more.
    static func line(_ cache: PromptCache, extra: Double?) -> String {
        let lead = lead(cache.ttl)
        let tokens = Compaction.tokens(cache.rewriteTokens) // the compaction divider's: 「32 万」, 320K
        if let extra {
            let cost = formatCost(extra)
            return String(localized: "\(lead) The next message rewrites about \(tokens) tokens, about \(cost) more at list prices.",
                          comment: "The expired prompt cache line: the first sentence (idle for how long), the tokens, the extra cost")
        }
        return String(localized: "\(lead) The next message rewrites about \(tokens) tokens and costs much more than usual.",
                      comment: "The expired prompt cache line without a price: the first sentence (idle for how long), the tokens")
    }

    /// The key under which this device remembers a dismissed line: the line stays hidden while the cache's expiry is
    /// the one dismissed, and comes back once a later reply moves it. Never sent to the hub.
    static func dismissedKey(_ key: SessionKey) -> String {
        "promptCacheDismissed.\(key.group)/\(key.machineID)/\(key.sessionID)"
    }
}
