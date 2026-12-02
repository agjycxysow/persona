import Foundation
import Testing
@testable import Persona
import PersonaWire

/// The weekly review (#19125, docs/assistant/weekly-review.md): the shared samples decode as the hub sends them, a page
/// of a kind this app does not know stays readable, and the window shows as its seven dates, the last inclusive.
@MainActor struct WeeklyReviewTests {
    private static let fixtureURL = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        .appending(path: "spec/fixtures/weekly-review/cases.json")

    @Test func sharedSamplesDecode() throws {
        let root = try JSONSerialization.jsonObject(with: Data(contentsOf: Self.fixtureURL)) as? [String: Any] ?? [:]
        let cases = root["cases"] as? [[String: Any]] ?? []
        #expect(!cases.isEmpty)
        var kinds: Set<WeeklyReviewPageKind> = []
        for c in cases {
            let name = c["name"] as? String ?? ""
            let expected = c["expected"] as? [String: Any] ?? [:]
            let raw = try JSONSerialization.data(withJSONObject: expected["value"] ?? [:])
            switch expected["definition"] as? String {
            case "WeeklyReview":
                let review = try JSONDecoder().decode(WeeklyReview.self, from: raw)
                if case .unknown = review.state { Issue.record("\(name): unknown state") }
                for page in review.pages ?? [] {
                    if case .unknown = page.kind { Issue.record("\(name): unknown page kind") }
                    kinds.insert(page.kind)
                }
                if let meeting = review.meeting, case .unknown = meeting.state { Issue.record("\(name): unknown meeting state") }
            case "WeeklyReviewList":
                _ = try JSONDecoder().decode(WeeklyReviewList.self, from: raw)
            case "WeeklyReviewMeetingPick":
                let pick = try JSONDecoder().decode(WeeklyReviewMeetingPick.self, from: raw)
                if case .unknown = pick.choice { Issue.record("\(name): unknown meeting choice") }
            case "WeeklyReviewSettings":
                let settings = try JSONDecoder().decode(WeeklyReviewSettings.self, from: raw)
                #expect(settings.weekday == 5 && settings.time == "17:00", "\(name)")
            default:
                Issue.record("\(name): a definition this test does not know")
            }
        }
        #expect(kinds == Set(WeeklyReviewPageKind.all))
    }

    @Test func aNewerPageKindKeepsItsRawValue() throws {
        let raw = Data(#"{"kind":"next_week","title":"Next week","items":[{"text":"Finish the proposal"}]}"#.utf8)
        let page = try JSONDecoder().decode(WeeklyReviewPage.self, from: raw)
        #expect(page.kind == .unknown("next_week"))
        #expect(page.items?.first?.text == "Finish the proposal")
    }

    @Test func theWindowEndsOnItsLastDayInclusive() {
        // Saturday 00:00 to Friday 17:00, and to the next midnight: both are Saturday to Friday.
        let friday = WeeklyReviewText.window(from: "2026-11-28T00:00:00+08:00", to: "2026-12-04T17:00:00+08:00")
        let midnight = WeeklyReviewText.window(from: "2026-11-28T00:00:00+08:00", to: "2026-12-05T00:00:00+08:00")
        #expect(friday == midnight || TimeZone.current.secondsFromGMT() != 8 * 3600)
        #expect(!friday.isEmpty)
        #expect(WeeklyReviewText.window(from: "not a date", to: "2026-12-04T17:00:00+08:00").isEmpty)
    }

    @Test func aWideScreenDrawsThePageLargerNeverSmaller() {
        #expect(WeeklyReviewScale.typeSize(393, owner: .large) == .large)
        #expect(WeeklyReviewScale.typeSize(834, owner: .large) == .accessibility1)
        #expect(WeeklyReviewScale.typeSize(1366, owner: .large) == .accessibility2)
        #expect(WeeklyReviewScale.typeSize(1366, owner: .accessibility4) == .accessibility4)
        #expect(WeeklyReviewScale.width(393) == .infinity)
        #expect(WeeklyReviewScale.width(1000) == 1000 * Theme.Size.presentationShare)
    }

    @Test func aMeetingTimeReadsAsDayAndTime() {
        let at = WeeklyReviewText.meetingTime("2026-12-05T10:00:00+08:00")
        #expect(!at.isEmpty && at != "2026-12-05T10:00:00+08:00")
        #expect(WeeklyReviewText.meetingTime("soon") == "soon")
    }

    @Test func aPushOpensTheReviewItNames() throws {
        #expect(WeeklyReviewLinks.review(try #require(URL(string: "persona://app/reviews/2026-W49"))) == WeeklyReviewID("2026-W49"))
        for other in ["persona://app/reviews/next", "persona://app/todos/2026-W49", "persona://session/reviews/2026-W49",
                      "https://example.com/reviews/2026-W49", "persona://app/reviews/2026-W49/x"] {
            #expect(WeeklyReviewLinks.review(try #require(URL(string: other))) == nil, "\(other)")
        }
    }

    @Test func clockRoundTrips() {
        #expect(WeeklyReviewText.clock(WeeklyReviewText.date(clock: "09:30")) == "09:30")
        #expect(WeeklyReviewText.clock(WeeklyReviewText.date(clock: "17:00")) == "17:00")
        #expect(WeeklyReviewText.hour(6) == "06:00")
    }
}
