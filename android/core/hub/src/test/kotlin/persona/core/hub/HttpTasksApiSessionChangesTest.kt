package persona.core.hub

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import persona.core.contracts.SessionKey
import persona.core.contracts.api.SessionListExpired
import persona.core.hub.ProtocolCompatibilityMockServer as MockWebServer

/** Bound agents follow `sessions_list` hints with one changes-only read ([HttpTasksApi.sessionChanges]). */
class HttpTasksApiSessionChangesTest {
    private fun api(server: MockWebServer, features: Set<String> = setOf("sessions_lookup", "sessions_list")): HttpTasksApi {
        val http = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        return HttpTasksApi({ path, method, body ->
            val rb = body?.toString()?.toRequestBody("application/json".toMediaType())
            http.newCall(Request.Builder().url(server.url(path)).method(method, rb).build()).execute()
        }, MutableStateFlow(features))
    }

    @Test fun theBaselineIsTheCountsRevisionAndLeavesNoFrozenPage() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"total":4000,"machine":{},"project":{},"group":{},"state":{},"revision":"e1.40"}"""))
            val changes = api(server).sessionChanges(null)
            assertEquals("e1.40", changes?.revision)
            assertEquals(emptySet<SessionKey>(), changes?.touched)
            val url = server.takeRequest().requestUrl!!
            assertEquals("/api/v1/sessions", url.encodedPath)
            assertEquals("1", url.queryParameter("counts"))
            assertEquals("1", url.queryParameter("include_hidden"))
            assertNull("no page, so no frozen snapshot on the hub", url.queryParameter("limit"))
        }
    }

    @Test fun changesFollowEveryPageAsSummariesAndNameRemovedSessions() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"sessions":[{"machine_id":"box","session_id":"a","state":"working"}],
                "remove":["[\"box\",\"gone\"]","not a tuple"],"has_more":true,"next_cursor":"c1","revision":"e1.41","total":2}"""))
            server.enqueue(MockResponse().setBody("""{"sessions":[{"machine_id":"other","session_id":"b"}],
                "remove":[],"has_more":false,"revision":"e1.41","total":2}"""))
            val changes = api(server).sessionChanges("e1.40")!!
            assertEquals("e1.41", changes.revision)
            assertEquals(setOf(SessionKey("box", "a"), SessionKey("box", "gone"), SessionKey("other", "b")), changes.touched)
            val first = server.takeRequest().requestUrl!!
            assertEquals("e1.40", first.queryParameter("since"))
            assertEquals("1", first.queryParameter("summary"))
            assertEquals("1", first.queryParameter("include_hidden"))
            assertNull(first.queryParameter("cursor"))
            assertNull("one read for every machine", first.queryParameter("machine_id"))
            val second = server.takeRequest().requestUrl!!
            assertEquals("c1", second.queryParameter("cursor"))
            assertEquals("e1.40", second.queryParameter("since"))
        }
    }

    @Test fun anExpiredRevisionIsSessionListExpired() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":"Expired","code":"revision_expired"}"""))
            try {
                api(server).sessionChanges("e0.9")
                fail("expected SessionListExpired")
            } catch (_: SessionListExpired) {
            }
        }
    }

    @Test fun aHubWithoutBoundedListsIsAskedNothing() = runBlocking {
        MockWebServer().use { server ->
            assertNull(api(server, features = setOf("sessions_lookup")).sessionChanges(null))
            assertNull(api(server, features = setOf("sessions_lookup")).sessionChanges("e1.1"))
            assertEquals(0, server.requestCount)
        }
    }
}
