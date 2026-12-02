import Foundation
import Testing
@testable import Persona
import PersonaWire

/// The expired prompt cache line over an Agent's composer (#18249, `PromptCacheText`): the shared cases
/// (spec/fixtures/prompt-cache, which the web's `lib/prompt-cache.test.ts` replays too) say when it has expired and how
/// much more the next message costs; a session reads `prompt_cache` into the generated type.
@MainActor struct PromptCacheTests {
    private static let fixture = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent().appending(path: "spec/fixtures/prompt-cache/cases.json")

    private struct Case: Decodable {
        struct Input: Decodable {
            var promptCache: PromptCache
            var now: String
            var price: ModelPrice?
            enum CodingKeys: String, CodingKey { case promptCache = "prompt_cache", now, price }
        }
        struct Expected: Decodable {
            var expired: Bool
            var extraUSD: Double?
            enum CodingKeys: String, CodingKey { case expired, extraUSD = "extra_usd" }
        }
        var name: String
        var input: Input
        var expected: Expected
    }

    private struct File: Decodable { var cases: [Case] }

    @Test func sharedCases() throws {
        let cases = try JSONDecoder().decode(File.self, from: Data(contentsOf: Self.fixture)).cases
        #expect(!cases.isEmpty)
        for c in cases {
            let now = try Date(c.input.now, strategy: .iso8601)
            #expect(PromptCacheText.expired(c.input.promptCache, now: now) == c.expected.expired, "\(c.name)")
            let extra = PromptCacheText.extraUSD(c.input.promptCache, price: c.input.price)
            if let want = c.expected.extraUSD {
                #expect(extra.map { abs($0 - want) < 0.005 } == true, "\(c.name): \(String(describing: extra))")
            } else {
                #expect(extra == nil, "\(c.name)")
            }
        }
    }

    @Test func aTimeItCannotReadNeverExpires() throws {
        #expect(!PromptCacheText.expired(PromptCache(expiresAt: "soon", ttl: .oneHour, rewriteTokens: 300_000), now: .now))
        let later = try Date("2026-11-29T10:00:01Z", strategy: .iso8601)
        #expect(PromptCacheText.expired(PromptCache(expiresAt: "2026-11-29T10:00:00.250Z", ttl: .oneHour, rewriteTokens: 300_000),
                                        now: later))
    }

    @Test func theLineNamesTheLifetimeTheTokensAndTheCost() {
        let hour = PromptCache(expiresAt: "2026-11-29T10:00:00Z", ttl: .oneHour, rewriteTokens: 300_000)
        let priced = PromptCacheText.line(hour, extra: 2.34)
        #expect(priced.hasPrefix(PromptCacheText.lead(.oneHour)))
        #expect(priced.contains(TokenFormat.count(300_000)) && priced.contains("$2.34") && !priced.contains(".0"))
        let tokensOnly = PromptCacheText.line(hour, extra: nil)
        #expect(tokensOnly.contains(TokenFormat.count(300_000)) && !tokensOnly.contains("$"))
        #expect(PromptCacheText.lead(.fiveMinutes) != PromptCacheText.lead(.oneHour))
        #expect(PromptCacheText.lead(.unknown("one_day")) == PromptCacheText.lead(.unreported))
    }

    @Test func aSessionReadsItsPromptCache() throws {
        let json = #"{"machine_id":"studio","session_id":"s1","status":"idle","state":"idle","prompt_cache":{"expires_at":"2026-11-29T10:00:00Z","ttl":"five_minutes","rewrite_tokens":150000}}"#
        let s = try JSON.decoder.decode(Session.self, from: Data(json.utf8))
        #expect(s.promptCache == PromptCache(expiresAt: "2026-11-29T10:00:00Z", ttl: .fiveMinutes, rewriteTokens: 150_000))
        let odd = #"{"machine_id":"studio","session_id":"s1","status":"idle","state":"idle","prompt_cache":"later"}"#
        let kept = try JSON.decoder.decode(Session.self, from: Data(odd.utf8)) // an odd value never drops the session
        #expect(kept.promptCache == nil)
    }

    @Test func dismissalStaysOnThisDevice() {
        let key = SessionKey(group: "g", machineID: "studio", sessionID: "s1")
        #expect(PromptCacheText.dismissedKey(key) == "promptCacheDismissed.g/studio/s1")
    }
}
