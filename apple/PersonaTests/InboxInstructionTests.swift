import Foundation
import Testing
@testable import Persona
import PersonaWire

/// Instructions outside a suggestion card reuse its request, stale-answer and error handling with suggestion version zero.
/// Try Again on failed handling asks the hub to retry (`POST /api/v1/inbox/{id}/retry`, #19152), as the web does.
@MainActor
struct InboxInstructionTests {
    private static let itemID = "chat:example:1"
    private static let path = "/api/v1/inbox/chat:example:1/suggestion"
    private static let retryPath = "/api/v1/inbox/chat:example:1/retry"
    private static let answered = #"""
    {"id":"chat:example:1","source":"chat","kind":"dm","account":"chat","account_name":"Example chat",
     "title":"A matter","preview":"A line","count":1,
     "status":"working","handling":{"state":"looking"},"chain":[{"id":"c1","kind":"instructed","text":"Instruction received"}]}
    """#
    private static let staleBody = #"""
    {"code":"suggestion_stale","error":"Suggestion updated","item":{
     "id":"chat:example:1","source":"chat","kind":"dm","account":"chat","account_name":"Example chat",
     "title":"A matter","preview":"A line","count":1,
     "status":"action","suggestion":{"version":2,"kind":"reply","text":"A newer reply"}}}
    """#

    private final class Applied { var items: [InboxItem] = [] }

    private func model(_ hub: FakeHub, _ applied: Applied) -> InboxSuggestionModel {
        let client = hub.client
        return InboxSuggestionModel(itemID: Self.itemID, send: { id, body in try await client.inboxSuggestion(id, body) },
                                    retry: { id in try await client.retryInbox(id) }, apply: { applied.items.append($0) })
    }

    /// A 409 the retry route answers: the code, the hub's words and the item as it is.
    private static func refused(_ code: String, _ words: String) throws -> APIError {
        let body = #"{"code":"\#(code)","error":"\#(words)","item":{"id":"chat:example:1","source":"chat","kind":"dm","account":"chat","account_name":"Example chat","title":"A matter","preview":"A line","count":1,"status":"fyi"}}"#
        return APIError(status: 409, message: words, fields: ["code": code],
                        details: try JSON.decoder.decode(JSONValue.self, from: Data(body.utf8)))
    }

    private func body(_ request: LocalRequest) throws -> [String: JSONValue] {
        guard case .object(let object) = try JSON.decoder.decode(JSONValue.self, from: try #require(request.body)) else { return [:] }
        return object
    }

    @Test func saySomethingUsesVersionZeroAndInstruct() async throws {
        let hub = FakeHub(), applied = Applied()
        hub.on("POST", Self.path, json: Self.answered)
        let model = model(hub, applied)
        let outcome = await model.instruct(.withoutSuggestion, "  Please check the date first.  ")
        guard case .done(_)? = outcome else { Issue.record("instruction did not finish"); return }
        let sent = try body(try #require(hub.sent("POST", Self.path).first))
        #expect(sent["version"] == .number(0))
        #expect(sent["action"] == .string("instruct"))
        #expect(sent["text"] == .string("Please check the date first."))
        #expect(UUID(uuidString: sent["client_id"]?.string ?? "") != nil)
        #expect(applied.items.map(\.id) == [Self.itemID])
    }

    @Test func tryAgainAsksTheHubToRetryTheHandling() async throws {
        let hub = FakeHub(), applied = Applied()
        hub.on("POST", Self.retryPath, json: Self.answered)
        let model = model(hub, applied)
        let outcome = await model.retry()
        guard case .done(let item)? = outcome else { Issue.record("retry did not finish: \(String(describing: outcome))"); return }
        #expect(item.handling?.state == "looking")
        #expect(hub.sent("POST", Self.retryPath).count == 1)
        #expect(hub.sent("POST", Self.path).isEmpty, "Try Again sent an instruction")
        #expect(applied.items.map(\.id) == [Self.itemID])
        #expect(model.error == nil && model.notice == nil && model.busy == nil)
        // Apple tests run in zh-Hans; the catalog carries the matching English and Japanese entries too.
        #expect(InboxEventText.saySomething == "说一句")
        #expect(InboxEventText.tryAgain == "再试一次")
        #expect(InboxEventText.assistantSays == "助手说")
    }

    /// The item moved on meanwhile (another device retried, it was handled): the item as it is, the hub's words as a notice.
    @Test func aRetryOnAnItemThatMovedOnTakesTheHubsItem() async throws {
        let hub = FakeHub(), applied = Applied()
        hub.on("POST", Self.retryPath) { _ in throw try Self.refused("inbox_retry_stale", "This no longer needs a retry") }
        let model = model(hub, applied)
        let outcome = await model.retry()
        guard case .stale(let item)? = outcome else { Issue.record("not stale: \(String(describing: outcome))"); return }
        #expect(item?.status == "fyi")
        #expect(applied.items.first?.status == "fyi")
        #expect(model.notice == "This no longer needs a retry" && model.error == nil)
    }

    /// Settings or the reply policy keep the AI twin off the item: the hub's words as the error, the item as it is.
    @Test func aRetryTheHubKeepsOffSaysWhy() async throws {
        let hub = FakeHub(), applied = Applied()
        hub.on("POST", Self.retryPath) { _ in throw try Self.refused("inbox_retry_disabled", "The AI twin is off") }
        let model = model(hub, applied)
        let outcome = await model.retry()
        guard case .failed(let words, let item)? = outcome else { Issue.record("not refused: \(String(describing: outcome))"); return }
        #expect(words == "The AI twin is off" && item?.status == "fyi")
        #expect(model.error == "The AI twin is off" && model.notice == nil)
        #expect(applied.items.count == 1)
        #expect(hub.sent("POST", Self.path).isEmpty)
    }

    /// A hub from before the retry route: Try Again says "Please try again." as it did, with suggestion version zero.
    @Test func aHubWithoutTheRouteGetsTheEarlierInstruction() async throws {
        for status in [404, 405] {
            let hub = FakeHub(), applied = Applied()
            hub.on("POST", Self.retryPath) { _ in throw APIError(status: status, message: "404 page not found") }
            hub.on("POST", Self.path, json: Self.answered)
            let model = model(hub, applied)
            guard case .done(_)? = await model.retry() else { Issue.record("no fallback on \(status)"); continue }
            let sent = try body(try #require(hub.sent("POST", Self.path).first))
            #expect(sent["version"] == .number(0))
            #expect(sent["action"] == .string("instruct"))
            #expect(sent["text"] == .string("请再试一次。"))
            #expect(model.error == nil && model.busy == nil)
        }
    }

    /// Without a retry route wired in, Try Again keeps the instruction.
    @Test func aModelWithoutRetrySaysTryAgain() async throws {
        let hub = FakeHub(), applied = Applied()
        hub.on("POST", Self.path, json: Self.answered)
        let client = hub.client
        let model = InboxSuggestionModel(itemID: Self.itemID, send: { id, body in try await client.inboxSuggestion(id, body) },
                                         apply: { applied.items.append($0) })
        _ = await model.retry()
        let sent = try body(try #require(hub.sent("POST", Self.path).first))
        #expect(sent["text"] == .string("请再试一次。"))
    }

    @Test func aStaleAnswerUsesTheSuggestionCardsNotice() async throws {
        let hub = FakeHub(), applied = Applied()
        hub.on("POST", Self.path) { _ in
            throw APIError(status: 409, message: "Suggestion updated", fields: ["code": "suggestion_stale"],
                           details: try JSON.decoder.decode(JSONValue.self, from: Data(Self.staleBody.utf8)))
        }
        let model = model(hub, applied)
        let outcome = await model.instruct(.withoutSuggestion, "Please try again.")
        guard case .stale(let item)? = outcome else { Issue.record("not stale"); return }
        #expect(item?.suggestion?.version == 2)
        #expect(applied.items.first?.suggestion?.text == "A newer reply")
        #expect(model.notice == "建议已更新" && model.error == nil)
    }

    @Test func aForbiddenAnswerUsesTheSuggestionCardsError() async throws {
        let hub = FakeHub(), applied = Applied()
        hub.on("POST", Self.path) { _ in throw APIError(status: 403, message: "This device can only reply") }
        let model = model(hub, applied)
        let outcome = await model.instruct(.withoutSuggestion, "Please try again.")
        #expect(outcome == .failed("This device can only reply", nil))
        #expect(model.error == "This device can only reply" && model.notice == nil)
        #expect(applied.items.isEmpty)
    }
}
