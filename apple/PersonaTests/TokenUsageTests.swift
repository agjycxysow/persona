import Foundation
import Testing
@testable import Persona
import PersonaWire

/// Token counts in K / M / B / T, the same rules as the hub's i18n.TokenCount and the web's formatTokens (#4973, #19301),
/// and the usage API's shapes.
struct TokenUsageTests {
    private static let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent()

    private struct Fixture: Decodable {
        struct Case: Decodable {
            struct Input: Decodable { var tokens: Int64 }
            struct Expected: Decodable { var text: String }
            var name: String
            var input: Input
            var expected: Expected
        }
        var cases: [Case]
    }

    /// spec/fixtures/token-count, which the hub and the web replay too (docs/design/DESIGN_SYSTEM.md "Token counts").
    @Test func formatsTokenCountsAsEveryClientDoes() throws {
        let data = try Data(contentsOf: Self.repo.appending(path: "spec/fixtures/token-count/cases.json"))
        let fixture = try JSONDecoder().decode(Fixture.self, from: data)
        #expect(!fixture.cases.isEmpty)
        for c in fixture.cases {
            #expect(TokenFormat.count(c.input.tokens) == c.expected.text, "\(c.name)")
        }
    }

    /// A Chinese or Japanese string about tokens with a ten-thousand or hundred-million unit in it counts them in the
    /// language's own units, where every client says K / M / B: pass the count through `TokenFormat.count` instead.
    @Test func tokenStringsUseNoLocalUnits() throws {
        let data = try Data(contentsOf: Self.repo.appending(path: "apple/Shared/Localization/Localizable.xcstrings"))
        let strings = try #require((try JSONSerialization.jsonObject(with: data) as? [String: Any])?["strings"] as? [String: Any])
        func values(_ node: Any) -> [String] {
            if let d = node as? [String: Any] {
                return d.flatMap { key, value in key == "value" ? [value as? String].compactMap { $0 } : values(value) }
            }
            return (node as? [Any])?.flatMap(values) ?? []
        }
        var hits: [String] = []
        for (key, entry) in strings {
            let localizations = (entry as? [String: Any])?["localizations"] as? [String: Any] ?? [:]
            for language in ["zh-Hans", "ja"] {
                for text in values(localizations[language] ?? [:]) {
                    let about = (key + " " + text).range(of: "token|トークン", options: [.regularExpression, .caseInsensitive]) != nil
                    if about, text.range(of: "[万亿億]", options: .regularExpression) != nil { hits.append("\(language) \(key): \(text)") }
                }
            }
        }
        #expect(hits.isEmpty, "\(hits)")
    }

    @Test func decodesAMachinesUsage() throws {
        let json = """
        {"usage": {"machine_id": "server", "online": true, "range": "24h", "step": 600, "launchers_known": false, "stored": true,
          "points": [{"t": 1800000000, "in": 10, "cache_write": 20, "cache_read": 270, "out": 5, "req": 3},
                     {"t": 1800000600, "gap": true, "in": 0, "cache_write": 0, "cache_read": 0, "out": 0, "req": 0}],
          "total": {"in": 10, "cache_write": 20, "cache_read": 270, "out": 5, "req": 3},
          "models": [{"name": "opus", "in": 10, "cache_write": 20, "cache_read": 270, "out": 5, "req": 3}],
          "launchers": [{"name": "", "in": 10, "cache_write": 20, "cache_read": 270, "out": 5, "req": 3}]}}
        """
        struct R: Decodable { var usage: MachineUsageSeries }
        let u = try JSONDecoder().decode(R.self, from: Data(json.utf8)).usage
        #expect(u.points.count == 2 && u.points[1].gap && !u.points[0].gap)
        #expect(u.total.total == 305 && u.total.hitRate == 0.9)
        #expect(u.minutesPerStep == 10 && UsageChartData.perMinute(u.points[0].tokens.total, u, at: u.points[0].t) == 31)
        #expect(!u.launchersKnown && MachineUsageSection.launcherName(u.launchers[0].name) != "")
        #expect(UsageChartData.offline(u).count == 1)
    }

    /// The step under way covers only what had passed when the report came (#9205): 3 minutes into a 10-minute step its
    /// sums are 3 minutes' worth, so its rate is a whole step's at the same pace, and the 1h view's minutes'. The web's
    /// stepMinutes has the same cases (web/src/lib/tokens.test.ts).
    @Test func theStepUnderWayIsDividedByThePartThatHasPassed() {
        let series = { (step: Int, at: TimeInterval?) in
            MachineUsageSeries(machineID: "m", online: true, range: "24h", step: step, points: [], total: UsageTokens(), models: [], launchers: [],
                               launchersKnown: true, receivedAt: at.map { Date(timeIntervalSince1970: $0) })
        }
        let ten = series(600, 6_000 + 180)
        #expect(ten.minutes(at: 6_000) == 3) // 3 minutes in
        #expect(UsageChartData.perMinute(3_000, ten, at: 6_000) == 1_000)
        #expect(ten.minutes(at: 5_400) == 10) // the step before: whole
        #expect(series(600, 6_000 + 20).minutes(at: 6_000) == 1) // at least a minute
        #expect(series(600, 5_900).minutes(at: 6_000) == 1) // this device's clock behind the hub's
        #expect(series(3_600, 7_200 + 1_800).minutes(at: 7_200) == 30) // half an hour of an hourly step
        #expect(series(60, 6_030).minutes(at: 6_000) == 1) // the 1h view's minutes, as before
        #expect(series(600, nil).minutes(at: 6_000) == 10) // no arrival time: whole steps
    }

    @Test func hitRateBreaksWhereThereAreTooFewReplies() {
        let p = { (t: Int64, req: Int) in UsagePoint(t: t, tokens: UsageTokens(input: 10, cacheRead: 90, requests: req)) }
        let u = MachineUsageSeries(machineID: "m", online: true, range: "1h", step: 60,
                                   points: [p(0, 5), p(60, 1), p(120, 4), UsagePoint(t: 180, tokens: UsageTokens(), gap: true), p(240, 3)],
                                   total: UsageTokens(), models: [], launchers: [], launchersKnown: true)
        let rates = UsageChartData.hitRate(u)
        #expect(rates.count == 3)
        #expect(Set(rates.map(\.segment)).count == 3) // three runs: each break starts a new line
    }

    @Test func aCardsUsageIsOptional() throws {
        let card = #"{"machine_id": "m", "online": true, "points": [], "usage": {"today": {"in": 1, "out": 2}, "per_minute": 40, "recent": [1, 2]}}"#
        let m = try JSONDecoder().decode(MachineMetrics.self, from: Data(card.utf8))
        #expect(m.usage?.today.total == 3 && m.usage?.perMinute == 40)
        let old = try JSONDecoder().decode(MachineMetrics.self, from: Data(#"{"machine_id": "m", "online": true, "points": []}"#.utf8))
        #expect(old.usage == nil)
    }
}
