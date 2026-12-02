package persona.core.hub

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.ConversationTopicAddInput
import persona.core.contracts.ConversationTopicPatchInput
import persona.core.contracts.ConversationTopicStatus
import persona.core.contracts.ConversationTopicsCapability
import persona.core.contracts.JsonCodec
import persona.core.contracts.SessionKey
import persona.core.contracts.api.AssistantRefused
import persona.core.hub.ProtocolCompatibilityMockServer as MockWebServer

class HttpConversationTopicsTest {
    private val boardJson = """
        {
          "capability": "available",
          "board": {
            "logical_conversation_id": "chat/1",
            "goal": "Release check",
            "version": 2,
            "freshness": "fresh",
            "persistent": false,
            "counts": { "needs_action": 1, "handed_off": 0, "resolved": 0, "total": 1 },
            "topics": [
              { "id": "topic/1", "title": "Confirm metrics", "status": "needs_action", "source_state": "unknown" }
            ]
          },
          "labels": { "needs_action": "Needs action" }
        }
    """.trimIndent()

    @Test fun readsRefreshesAddsAndPatchesTopicsWithEncodedSegments() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpAssistantManagement(server.url("/").toString(), "test-token", OkHttpClient())
            val key = SessionKey("hub", "chat/1")

            server.enqueue(MockResponse().setBody(boardJson))
            val read = api.conversationTopics(key)
            assertEquals(ConversationTopicsCapability.Available, read.capability)
            assertEquals(2L, read.board?.version)
            val getReq = server.takeRequest()
            assertEquals("GET", getReq.method)
            assertEquals("/api/v1/assistant/conversations/chat%2F1/topics", getReq.requestUrl?.encodedPath)

            server.enqueue(MockResponse().setResponseCode(202))
            api.refreshConversationTopics(key)
            val refreshReq = server.takeRequest()
            assertEquals("POST", refreshReq.method)
            assertEquals("/api/v1/assistant/conversations/chat%2F1/topics/refresh", refreshReq.requestUrl?.encodedPath)

            server.enqueue(MockResponse().setBody(boardJson))
            api.addConversationTopic(
                key,
                ConversationTopicAddInput(
                    expectedVersion = 2,
                    title = "Follow up on docs",
                    status = ConversationTopicStatus.Resolved,
                    resolution = "Done in draft",
                ),
            )
            val addReq = server.takeRequest()
            assertEquals("POST", addReq.method)
            assertEquals("/api/v1/assistant/conversations/chat%2F1/topics/items", addReq.requestUrl?.encodedPath)
            val addBody = JsonCodec.parseToJsonElement(addReq.body.readUtf8()).jsonObject
            assertEquals(2L, addBody.getValue("expected_version").jsonPrimitive.long)
            assertEquals("Follow up on docs", addBody.getValue("title").jsonPrimitive.content)
            assertEquals("resolved", addBody.getValue("status").jsonPrimitive.content)
            assertEquals("Done in draft", addBody.getValue("resolution").jsonPrimitive.content)

            server.enqueue(MockResponse().setBody(boardJson))
            api.patchConversationTopic(
                key,
                "topic/1",
                ConversationTopicPatchInput(expectedVersion = 2, deleted = true),
            )
            val patchReq = server.takeRequest()
            assertEquals("PATCH", patchReq.method)
            assertEquals("/api/v1/assistant/conversations/chat%2F1/topics/items/topic%2F1", patchReq.requestUrl?.encodedPath)
            val patchBody: JsonObject = JsonCodec.parseToJsonElement(patchReq.body.readUtf8()).jsonObject
            assertEquals(2L, patchBody.getValue("expected_version").jsonPrimitive.long)
            assertTrue(patchBody.getValue("deleted").jsonPrimitive.boolean)
            assertFalse("unchanged fields stay omitted", "status" in patchBody)
            assertFalse("unchanged fields stay omitted", "title" in patchBody)
        }
    }

    @Test fun httpErrorsDistinguishUnavailableMissingAndConflict() = runBlocking {
        MockWebServer().use { server ->
            val api = HttpAssistantManagement(server.url("/").toString(), "test-token", OkHttpClient())
            val key = SessionKey("hub", "conv-1")

            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"Route not found"}"""))
            val oldHub = api.conversationTopics(key)
            server.takeRequest()
            assertEquals(ConversationTopicsCapability.Unavailable, oldHub.capability)
            assertNull(oldHub.board)

            server.enqueue(
                MockResponse().setResponseCode(503)
                    .setBody("""{"code":"conversation_topics_unavailable","error":"Unavailable"}"""),
            )
            val unavailable = api.conversationTopics(key)
            server.takeRequest()
            assertEquals(ConversationTopicsCapability.Unavailable, unavailable.capability)
            assertNull(unavailable.board)

            server.enqueue(
                MockResponse().setResponseCode(404)
                    .setBody("""{"code":"conversation_topics_not_found","error":"Conversation missing"}"""),
            )
            val missing = runCatching { api.conversationTopics(key) }.exceptionOrNull() as AssistantRefused
            server.takeRequest()
            assertEquals("conversation_topics_not_found", missing.code)
            assertEquals("Conversation missing", missing.message)

            server.enqueue(
                MockResponse().setResponseCode(409)
                    .setBody("""{"code":"conversation_topics_conflict","error":"Changed elsewhere"}"""),
            )
            val err = runCatching {
                api.patchConversationTopic(key, "t1", ConversationTopicPatchInput(expectedVersion = 1, deleted = true))
            }.exceptionOrNull() as AssistantRefused
            assertEquals("conversation_topics_conflict", err.code)
            assertEquals("Changed elsewhere", err.message)
        }
    }
}
