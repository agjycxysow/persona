import Foundation
import Testing
@testable import Persona
import PersonaWire

/// Hub-relayed answers to decision/conclusion/acceptance cards (`kind == "routed"` with `body.relay == "answer"`,
/// #19825): distinguished from both Persona's own routed instructions (`from: "assistant"`) and direct user-typed
/// messages, with a language-agnostic fallback summary for historical records that predate `body.answer`.
@MainActor
struct RelayedAnswerTests {
    private let t0 = Date(timeIntervalSince1970: 1_800_000_000) // 08:00 UTC
    private var utc: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }

    private func routed(_ id: String, body: [String: JSONValue], after seconds: TimeInterval = 0) -> FeedItem {
        FeedItem(id: id, conversation: "c1", at: t0.addingTimeInterval(seconds), kind: .routed, ref: "t1", body: .object(body))
    }

    @Test func matchesOnlyRoutedWithRelayAnswerAndWithoutAssistantFrom() throws {
        let decoded = try JSON.decoder.decode([FeedItem].self, from: Data(#"""
        [
          {"id":"with-answer","conversation":"c1","at":"2026-11-21T12:00:00Z","kind":"routed","ref":"t1",
           "body":{"relay":"answer","answer":"Ship PR 1 first","text":"The user chose this option:\nShip PR 1 first\n\nGo on with it."}},
          {"id":"legacy","conversation":"c1","at":"2026-11-21T12:01:00Z","kind":"routed","ref":"t1",
           "body":{"relay":"answer","text":"用户选了这个做法：\n先灰度 10%\n\n照这个接着做。"}},
          {"id":"user-typed","conversation":"c1","at":"2026-11-21T12:02:00Z","kind":"routed","ref":"t1",
           "body":{"text":"Check the timeout retries"}},
          {"id":"assistant","conversation":"c1","at":"2026-11-21T12:03:00Z","kind":"routed","ref":"t1",
           "body":{"from":"assistant","text":"Add unit tests"}},
          {"id":"assistant-relay","conversation":"c1","at":"2026-11-21T12:04:00Z","kind":"routed","ref":"t1",
           "body":{"from":"assistant","relay":"answer","text":"Rework"}},
          {"id":"answered-card","conversation":"c1","at":"2026-11-21T12:05:00Z","kind":"answered","ref":"t1",
           "body":{"relay":"answer","answer":"OK"}}
        ]
        """#.utf8))
        #expect(decoded.map(\.relayedAnswer) == [true, true, false, false, false, false])
        #expect(decoded[0].relayedAnswerSummary == "Ship PR 1 first")
        #expect(decoded[0].relayedAnswerDetail == "The user chose this option:\nShip PR 1 first\n\nGo on with it.")
        #expect(decoded[1].relayedAnswerSummary == "先灰度 10%")
        #expect(decoded[2].relayedAnswerDetail == nil)
        #expect(decoded[3].relayedAnswerDetail == nil)
    }

    @Test func decodesTolerantlyWhenRelayOrAnswerHasUnexpectedTypes() throws {
        let decoded = try JSON.decoder.decode([FeedItem].self, from: Data(#"""
        [
          {"id":"num-relay","conversation":"c1","at":"2026-11-21T12:00:00Z","kind":"routed","ref":"t1",
           "body":{"relay":123,"text":"hello"}},
          {"id":"bool-relay","conversation":"c1","at":"2026-11-21T12:01:00Z","kind":"routed","ref":"t1",
           "body":{"relay":true,"text":"hello"}},
          {"id":"non-string-answer","conversation":"c1","at":"2026-11-21T12:02:00Z","kind":"routed","ref":"t1",
           "body":{"relay":"answer","answer":42,"text":"The user chose this option:\nFallback choice\n\nGo on with it."}},
          {"id":"null-body","conversation":"c1","at":"2026-11-21T12:03:00Z","kind":"routed","ref":"t1","body":null}
        ]
        """#.utf8))
        #expect(decoded[0].relayedAnswer == false)
        #expect(decoded[1].relayedAnswer == false)
        #expect(decoded[2].relayedAnswer == true)
        #expect(decoded[2].relayedAnswerSummary == "Fallback choice")
        #expect(decoded[3].relayedAnswer == false)
        #expect(decoded[3].relayedAnswerSummary == nil)

        let arrayBody = FeedItem(id: "arr", conversation: "c1", at: t0, kind: .routed, ref: "t1", body: .array([]))
        #expect(arrayBody.relayedAnswer == false)
        #expect(arrayBody.relayedAnswerSummary == nil)
        #expect(arrayBody.relayedAnswerDetail == nil)
    }

    @Test func keepsSentToAgentsAndDrawnFeedSemanticsUnchanged() {
        let card = FeedItem(id: "card", conversation: "c1", at: t0, kind: .task, ref: "t1")
        let handoff = routed("handoff", body: ["from": .string("assistant"), "text": .string("Initial handoff")], after: 0.008)
        let relayed = routed("relayed", body: [
            "relay": .string("answer"),
            "answer": .string("Option B"),
            "text": .string("The user chose this option:\nOption B\n\nGo on with it."),
        ], after: 100)
        let userMsg = routed("user", body: ["text": .string("Also add unit tests")], after: 200)
        let feed = [card, handoff, relayed, userMsg]

        #expect(relayed.sentByPersona == false)
        #expect(SentToAgents.takenIn(feed, now: t0, calendar: utc) == ["handoff"])
        #expect(SentToAgents.shown(feed, now: t0, calendar: utc).map(\.id) == ["card", "relayed", "user"])
        #expect(SentToAgents.sent(feed, todo: "t1").map(\.id) == ["handoff"])
        #expect(ChatLines.drawnFeed(feed).map(\.id) == ["card", "handoff", "relayed", "user"])
    }

    @Test func prefersStructuredAnswerAndFallsBackWhenBlank() {
        let structured = routed("r1", body: [
            "relay": .string("answer"),
            "answer": .string("  Use strategy A: retry with backoff  "),
            "text": .string("The user chose this option:\nSomething else\n(what it leads to: fast)\n\nGo on with it."),
        ])
        #expect(structured.relayedAnswerSummary == "Use strategy A: retry with backoff")

        let blankStructured = routed("r2", body: [
            "relay": .string("answer"),
            "answer": .string("   \n\t  "),
            "text": .string("The user chose this option:\nOption B\n\nGo on with it."),
        ])
        #expect(blankStructured.relayedAnswerSummary == "Option B")
    }

    @Test func extractsFallbackSummariesAcrossZhEnJaRelayTemplates() {
        let cases: [(name: String, text: String, want: String)] = [
            ("zh decision_chosen", "用户选了这个做法：\n直接全量\n（会带来：全部上线）\n\n照这个接着做。", "直接全量"),
            ("zh verdict_take", "用户选了推荐的做法：\n先灰度 10%\n\n照这个接着做。", "先灰度 10%"),
            ("zh verdict_default", "截止前用户没有回复，按推荐的做法执行（可撤回，用户之后可能改主意）：\n保留重试\n\n照这个接着做。", "保留重试"),
            ("zh verdict_decided", "用户的决定（从飞书回的）：\n先发 Web 端\n\n照这个接着做。", "先发 Web 端"),
            ("zh verdict_to_agent", "用户看了你的结论后的意见（从飞书回的）：\n补一条迁移说明\n\n照这个接着做，最后的回复里重新给结论。", "补一条迁移说明"),
            ("zh accept_to_agent", "用户验收时的意见（从飞书回的）：\n移动端按钮对齐有偏移\n顺便看下暗色模式\n\n照这个改。", "移动端按钮对齐有偏移"),
            ("en decision_chosen", "The user chose this option:\nShip PR 1 first\n(what it leads to: clean contract)\n\nGo on with it.", "Ship PR 1 first"),
            ("en verdict_take", "The user took the recommended option:\nRoll out to 10%\n\nGo on with it.", "Roll out to 10%"),
            ("en verdict_default", "The user did not answer by the deadline, so the recommended option is taken by default (it can be undone; they may still change their mind):\nKeep retries\n\nGo on with it.", "Keep retries"),
            ("en verdict_decided", "The user's decision (a reply in Lark):\nSplit into two PRs\n\nGo on with it.", "Split into two PRs"),
            ("en verdict_to_agent", "What the user said about your conclusion (a reply in Lark):\nAdd regression tests\n\nWork on it.", "Add regression tests"),
            ("en accept_to_agent", "What the user said when checking it (a reply in Lark):\nFix header spacing\n\nChange it so.", "Fix header spacing"),
            ("ja decision_chosen", "ユーザーはこの選択肢を選びました：\n案Aで進める\n（結果：コンパクト表示）\n\nこのとおり進めてください。", "案Aで進める"),
            ("ja verdict_take", "ユーザーはおすすめを選びました：\n10%から段階公開\n\nこのとおり進めてください。", "10%から段階公開"),
            ("ja verdict_default", "期限までにユーザーから返信がなかったため、おすすめの方法で進めます（取り消し可能。あとで変更される場合があります）：\nリトライを残す\n\nこれで進めてください。", "リトライを残す"),
            ("ja verdict_decided", "ユーザーの決定（Lark から）：\nServer と Web を先に出す\n\nこのとおり進めてください。", "Server と Web を先に出す"),
            ("ja verdict_to_agent", "ユーザーがあなたの結論に返した意見（Lark から）：\nテストを追加してください\n\nこのとおり続けて。", "テストを追加してください"),
            ("ja accept_to_agent", "ユーザーが確認時に返した意見（Lark から）：\nモバイルの余白を修正\n\nこのとおり直して。", "モバイルの余白を修正"),
            ("crlf with blank line", "The user chose this option:\r\n\r\n  Option C  \r\n\r\nGo on.", "Option C"),
            ("header only ending in colon", "The user chose this option:\n   \n", "The user chose this option:"),
            ("plain single line", "  Go with option B  ", "Go with option B"),
        ]
        for tc in cases {
            let item = routed(tc.name, body: ["relay": .string("answer"), "text": .string(tc.text)])
            #expect(item.relayedAnswerSummary == tc.want, "\(tc.name)")
        }
        let emptyText = routed("empty", body: ["relay": .string("answer"), "text": .string("  \n  ")])
        #expect(emptyText.relayedAnswerSummary == nil)
        #expect(emptyText.relayedAnswerDetail == nil)
        let missingText = routed("missing", body: ["relay": .string("answer")])
        #expect(missingText.relayedAnswerSummary == nil)
        #expect(missingText.relayedAnswerDetail == nil)
    }
}
