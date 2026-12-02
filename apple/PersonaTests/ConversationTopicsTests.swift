import Foundation
import PersonaWire
import Testing
@testable import Persona

@MainActor
struct ConversationTopicsTests {
    private let key = SessionKey(group: "fixture", machineID: "hub", sessionID: "conv-1")
    private let features: Set<String> = [ConversationTopicsWire.feature]
    private let basePath = "/api/v1/assistant/conversations/conv-1/topics"

    private var sampleReadyJSON: String {
        #"{"capability":"available","board":{"logical_conversation_id":"conv-1","goal":"Ship Conversation Topics Phase 1","version":4,"covered_through_item_id":"item-12","freshness":"fresh","persistent":true,"counts":{"needs_action":1,"handed_off":1,"resolved":1,"total":3},"topics":[{"id":"t-needs","title":"Check rolling upgrade fallback","status":"needs_action","target_conversation_id":"conv-2","source_item_id":"item-10","source_state":"available","updated_at":"2026-12-01T10:00:00Z"},{"id":"t-handed","title":"Ship mobile UI","status":"handed_off","todo_id":"todo-7","source_item_id":"item-11","source_state":"available","todo":{"state":"available","summary":{"phase":"working","section":"working","reason":"failed_start","rank":0}},"updated_at":"2026-12-01T10:01:00Z"},{"id":"t-resolved","title":"Confirm sheet entry","status":"resolved","resolution":"Reuse SessionOverviewSheet","source_item_id":"item-9","source_state":"missing","user_override":true,"updated_at":"2026-12-01T09:59:00Z"}]},"labels":{"needs_action":"Needs action","handed_off":"Handed off","resolved":"Resolved","fresh":"Recorded topics are up to date","pending_delivery":"Waiting for delivery"}}"#
    }

    @Test func decodesBoardTodoSummaryAndUnknownEnumValues() throws {
        let raw = #"{"capability":"available","board":{"logical_conversation_id":"conv-1","goal":"Review","version":2,"freshness":"future_fresh","persistent":false,"counts":{"needs_action":1,"handed_off":0,"resolved":0,"total":1},"topics":[{"id":"t1","title":"Check wire","status":"future_status","source_item_id":"i1","source_state":"future_source","todo_id":"td1","todo":{"state":"future_todo_state","summary":{"phase":"needs_you","section":"needs_you","reason":"agent_asks","rank":0}}}]}}"#
        let read = try JSON.decoder.decode(ConversationTopicsRead.self, from: Data(raw.utf8))
        #expect(read.capability == .available)
        let board = try #require(read.board)
        #expect(board.version == 2)
        #expect(board.freshness == .other("future_fresh"))
        #expect(board.topics.count == 1)
        #expect(board.topics[0].status == .unknown("future_status"))
        #expect(board.topics[0].sourceState == .other("future_source"))
        #expect(board.topics[0].todo?.state == .unknown("future_todo_state"))
        #expect(board.topics[0].todo?.summary?.phase == .needsYou)
    }

    @Test func decodesServerEventInvalidation() {
        let raw = Data(#"{"type":"conversation_topics","conversation":"conv-1","version":7}"#.utf8)
        let event = ServerEvent.decode(raw)
        if case .conversationTopics(let conversation, let version) = event {
            #expect(conversation == "conv-1")
            #expect(version == 7)
        } else {
            Issue.record("Expected .conversationTopics event, got \(String(describing: event))")
        }
    }

    @Test func patchInputOmitsNilFields() throws {
        let patch = ConversationTopicPatchInput(expectedVersion: 5, deleted: true)
        let data = try JSONEncoder().encode(patch)
        let obj = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        #expect(obj["expected_version"] as? Int == 5)
        #expect(obj["deleted"] as? Bool == true)
        #expect(obj["title"] == nil)
        #expect(obj["status"] == nil)
        #expect(obj["resolution"] == nil)
    }

    @Test func absentFeatureOrLegacyErrorsMapToUnavailableWithZeroBadge() async {
        let store = ConversationTopicsStore()
        let hub = FakeHub()

        // Feature absent -> unavailable without hitting network.
        await store.load(key: key, features: [], api: hub.client)
        let cell = store.cell(for: key)
        if case .unavailable = cell.state {
            // Expected
        } else {
            Issue.record("Expected .unavailable when feature is absent, got \(cell.state)")
        }
        #expect(!cell.badge.shown)
        #expect(hub.sent("GET", basePath).isEmpty)

        // Old-hub route-less 404 and 503 rolling upgrade stay explicitly unavailable.
        for status in [404, 503] {
            hub.on("GET", basePath) { _ in throw APIError(status: status, message: "unavailable") }
            await store.load(key: key, features: features, api: hub.client)
            if case .unavailable = cell.state {
                // Expected
            } else {
                Issue.record("Expected .unavailable on \(status), got \(cell.state)")
            }
            #expect(!cell.badge.shown)
        }
    }

    @Test func missingConversationHidesTopicsWithoutUnavailableNotice() async {
        let store = ConversationTopicsStore()
        let hub = FakeHub()
        hub.on("GET", basePath) { _ in
            throw APIError(
                status: 404,
                message: "Conversation missing",
                fields: ["code": "conversation_topics_not_found"]
            )
        }

        await store.load(key: key, features: features, api: hub.client)

        let cell = store.cell(for: key)
        #expect(cell.state == .hidden)
        #expect(!cell.badge.shown)
    }

    @Test func emptyBoardHasZeroPresenceAndReadyBoardComputesGroupsAndBadge() async {
        let store = ConversationTopicsStore()
        let hub = FakeHub()
        hub.on("GET", basePath, json: #"{"capability":"available","board":{"logical_conversation_id":"conv-1","goal":"","version":1,"freshness":"fresh","persistent":true,"counts":{"needs_action":0,"handed_off":0,"resolved":0,"total":0},"topics":[]}}"#)
        await store.load(key: key, features: features, api: hub.client)
        let cell = store.cell(for: key)
        if case .empty = cell.state {
            // Expected
        } else {
            Issue.record("Expected .empty for empty board, got \(cell.state)")
        }
        #expect(!cell.badge.shown)

        hub.on("GET", basePath, json: sampleReadyJSON)
        await store.load(key: key, features: features, api: hub.client)
        #expect(cell.badge == ConversationTopicsBadge(shown: true, needsAction: 1, total: 3))
        #expect(cell.grouped.needsAction.map(\.id) == ["t-needs"])
        #expect(cell.grouped.handedOff.map(\.id) == ["t-handed"])
        #expect(cell.grouped.resolved.map(\.id) == ["t-resolved"])
    }

    @Test func pendingDeliveryIncludesTodoOnlyHandoffs() {
        let todoOnly = ConversationTopic(id: "t-todo", title: "Todo handoff", status: .needsAction, todoID: "todo-1")
        let conversationOnly = ConversationTopic(
            id: "t-conversation",
            title: "Conversation handoff",
            status: .needsAction,
            targetConversationID: "conv-2"
        )
        let noHandoff = ConversationTopic(id: "t-open", title: "Open topic", status: .needsAction)
        let resolved = ConversationTopic(id: "t-done", title: "Resolved topic", status: .resolved, todoID: "todo-1")
        #expect(conversationTopicIsPendingDelivery(todoOnly))
        #expect(conversationTopicIsPendingDelivery(conversationOnly))
        #expect(!conversationTopicIsPendingDelivery(noHandoff))
        #expect(!conversationTopicIsPendingDelivery(resolved))
    }

    @Test func reopenOmitsResolutionFromPatch() async throws {
        let store = ConversationTopicsStore()
        let hub = FakeHub()
        hub.on("GET", basePath, json: sampleReadyJSON)
        await store.load(key: key, features: features, api: hub.client)
        let cell = store.cell(for: key)
        let resolved = try #require(cell.grouped.resolved.first)
        let path = basePath + "/items/t-resolved"
        hub.on("PATCH", path, json: sampleReadyJSON)

        await store.reopenTopic(key: key, topic: resolved, features: features, api: hub.client)

        let request = try #require(hub.sent("PATCH", path).last)
        let body = try #require(request.body)
        let object = try #require(JSONSerialization.jsonObject(with: body) as? [String: Any])
        #expect(object["status"] as? String == "needs_action")
        #expect(object["resolution"] == nil)
    }

    @Test func limitErrorDoesNotTriggerConflictReload() async {
        let store = ConversationTopicsStore()
        let hub = FakeHub()
        hub.on("GET", basePath, json: sampleReadyJSON)
        await store.load(key: key, features: features, api: hub.client)
        let cell = store.cell(for: key)
        hub.on("PATCH", basePath + "/items/t-needs") { _ in
            throw APIError(
                status: 409,
                message: "Topic limit reached",
                fields: ["code": "conversation_topics_limit"]
            )
        }
        let beforeReads = hub.sent("GET", basePath).count
        let needsTopic = cell.grouped.needsAction[0]

        await store.resolveTopic(key: key, topic: needsTopic, resolution: "Done", features: features, api: hub.client)
        for _ in 0..<10 { await Task.yield() }

        #expect(hub.sent("GET", basePath).count == beforeReads)
        guard case .ready(_, _, _, _, let actionError) = cell.state else {
            Issue.record("Expected ready state after limit refusal, got \(cell.state)")
            return
        }
        #expect(actionError == "Topic limit reached")
    }

    @Test func mutationsRefreshAndConflictReloadWork() async {
        let store = ConversationTopicsStore()
        let hub = FakeHub()
        hub.on("GET", basePath, json: sampleReadyJSON)
        await store.load(key: key, features: features, api: hub.client)
        let cell = store.cell(for: key)

        // Manual refresh sends POST .../refresh and re-reads.
        hub.on("POST", basePath + "/refresh", json: #"{"accepted":true}"#)
        await store.refresh(key: key, features: features, api: hub.client)
        #expect(hub.sent("POST", basePath + "/refresh").count == 1)

        // Add topic updates board synchronously.
        hub.on("POST", basePath + "/items", json: sampleReadyJSON)
        await store.addTopic(key: key, title: "Follow up on docs", resolved: false, resolution: "", features: features, api: hub.client)
        #expect(hub.sent("POST", basePath + "/items").count == 1)

        // Conflict notice survives the successful silent reload until the owner dismisses it.
        let latestReadyJSON = sampleReadyJSON.replacingOccurrences(of: "\"version\":4", with: "\"version\":5")
        hub.on("GET", basePath, json: latestReadyJSON)
        hub.on("PATCH", basePath + "/items/t-needs") { _ in
            throw APIError(status: 409, message: "Board changed", fields: ["code": "conversation_topics_conflict"])
        }
        let beforeReads = hub.sent("GET", basePath).count
        let needsTopic = cell.grouped.needsAction[0]
        await store.resolveTopic(key: key, topic: needsTopic, resolution: "Done", features: features, api: hub.client)
        for _ in 0..<100 {
            if case .ready(let board, _, _, _, _) = cell.state, board.version == 5 { break }
            await Task.yield()
        }
        #expect(hub.sent("PATCH", basePath + "/items/t-needs").count == 1)
        #expect(hub.sent("GET", basePath).count > beforeReads)
        guard case .ready(let board, _, _, _, let actionError) = cell.state, board.version == 5 else {
            Issue.record("Expected the version 5 board after conflict reload, got \(cell.state)")
            return
        }
        #expect(actionError == "Board changed")
        store.dismissError(key: key)
        if case .ready(_, _, _, _, let dismissed) = cell.state {
            #expect(dismissed == nil)
        } else {
            Issue.record("Expected ready state after dismissing the conflict, got \(cell.state)")
        }
    }
}
