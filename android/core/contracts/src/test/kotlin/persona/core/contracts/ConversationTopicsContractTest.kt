package persona.core.contracts

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.generated.TodoPhase
import persona.core.contracts.generated.TodoReason

class ConversationTopicsContractTest {
    @Test fun decodesFullBoardWithLinkedTodoProjectionAndUnknownFutureTokens() {
        val raw = """
            {
              "capability": "available",
              "board": {
                "logical_conversation_id": "conv-1",
                "goal": "Prepare release checklist",
                "version": 4,
                "covered_through_item_id": "item-9",
                "freshness": "stale",
                "last_error": "",
                "persistent": true,
                "updated_at": "2026-12-01T04:00:00Z",
                "counts": { "needs_action": 1, "handed_off": 1, "resolved": 1, "total": 3 },
                "topics": [
                  {
                    "id": "topic_a",
                    "title": "Confirm rollout window",
                    "status": "needs_action",
                    "target_conversation_id": "conv-2",
                    "source_item_id": "item-3",
                    "source_path": "/chat/conv-1?at=item-3",
                    "source_state": "available",
                    "user_override": false,
                    "updated_at": "2026-12-01T04:00:00Z"
                  },
                  {
                    "id": "topic_b",
                    "title": "Run migration check",
                    "status": "handed_off",
                    "todo_id": "todo_42",
                    "source_item_id": "item-5",
                    "source_state": "missing",
                    "user_override": true,
                    "todo": {
                      "state": "available",
                      "summary": { "phase": "needs_you", "section": "needs_you", "reason": "failed_start" }
                    },
                    "updated_at": "2026-12-01T04:00:00Z"
                  },
                  {
                    "id": "topic_c",
                    "title": "Legacy toggle",
                    "status": "future_state",
                    "resolution": "Kept unchanged",
                    "source_state": "future_source",
                    "updated_at": "2026-12-01T04:00:00Z"
                  }
                ]
              },
              "labels": {
                "needs_action": "Needs action",
                "handed_off": "Handed off",
                "resolved": "Resolved",
                "fresh": "Recorded topics are up to date",
                "stale": "New content is waiting to be organized",
                "incomplete": "This review is incomplete",
                "error": "The last organization attempt failed",
                "unknown": "Review status is unknown",
                "unavailable": "Conversation Topics is unavailable",
                "pending_delivery": "Waiting for delivery"
              }
            }
        """.trimIndent()

        val decoded = JsonCodec.decodeFromString<ConversationTopicsRead>(raw)
        assertEquals(ConversationTopicsCapability.Available, decoded.capability)
        val board = requireNotNull(decoded.board)
        assertEquals("conv-1", board.logicalConversationId)
        assertEquals("Prepare release checklist", board.goal)
        assertEquals(4L, board.version)
        assertEquals(ConversationTopicFreshness.Stale, board.freshness)
        assertTrue(board.persistent)
        assertEquals(3, board.counts.total)
        assertEquals(1, board.counts.needsAction)
        assertEquals("Waiting for delivery", decoded.labels.pendingDelivery)

        val first = board.topics[0]
        assertEquals(ConversationTopicStatus.NeedsAction, first.status)
        assertEquals(ConversationTopicSourceState.Available, first.sourceState)
        assertEquals("conv-2", first.targetConversationId)

        val second = board.topics[1]
        assertEquals(ConversationTopicStatus.HandedOff, second.status)
        assertEquals(ConversationTopicSourceState.Missing, second.sourceState)
        assertEquals(ConversationTopicTodoState.Available, second.todo?.state)
        assertEquals(TodoPhase.NeedsYou, second.todo?.summary?.phase)
        assertEquals(TodoReason.FailedStart, second.todo?.summary?.reason)

        val third = board.topics[2]
        assertEquals(ConversationTopicStatus.Unknown("future_state"), third.status)
        assertEquals(ConversationTopicSourceState.Other("future_source"), third.sourceState)
    }

    @Test fun unavailableReadHasNullBoardAndNoSynthesizedCounts() {
        val decoded = JsonCodec.decodeFromString<ConversationTopicsRead>(
            """{"capability":"unavailable","board":null,"labels":{"unavailable":"Unavailable"}}""",
        )
        assertEquals(ConversationTopicsCapability.Unavailable, decoded.capability)
        assertNull(decoded.board)
        assertEquals("Unavailable", decoded.labels.unavailable)
    }

    @Test fun serverEventDecodesAndEncodesConversationTopicsInvalidation() {
        val raw = """{"type":"conversation_topics","conversation":"conv-9","version":7}"""
        val decoded = ServerEvent.decode(raw)
        assertEquals(ConversationTopicsEvent(conversation = "conv-9", version = 7), decoded)
        assertEquals(decoded, ServerEvent.decode(JsonCodec.encodeToString<ServerEvent>(decoded!!)))
        assertNull("blank conversation id is rejected", ServerEvent.decode("""{"type":"conversation_topics","conversation":"","version":1}"""))
        assertFalse(CONVERSATION_TOPICS_FEATURE.isBlank())
    }
}
