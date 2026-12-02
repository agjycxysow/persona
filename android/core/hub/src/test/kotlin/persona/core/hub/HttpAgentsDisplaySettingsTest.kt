package persona.core.hub

import java.net.InetAddress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import persona.core.contracts.Endpoint
import persona.core.contracts.JsonCodec
import persona.core.contracts.SESSIONS_SPACE_ORDER
import persona.core.contracts.api.AgentsDisplayGrouping
import persona.core.contracts.api.AgentsDisplayRowStyle
import persona.core.contracts.api.AgentsDisplaySort
import persona.core.contracts.api.SessionListFilter
import persona.core.contracts.api.SpaceOrderRef
import persona.core.hub.ProtocolCompatibilityMockServer

class HttpAgentsDisplaySettingsTest {
    private val loopback = InetAddress.getLoopbackAddress().hostAddress!!

    @Test fun putDisplaySettingsSendsSingleFieldPayloadsAndHandles403And404() = runBlocking {
        val bodies = mutableListOf<String>()
        var putStatus = 200
        var getStatus = 200
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    if (path == "/api/v1/health") return MockResponse().setBody("""{"ok":true,"hub_id":"test-hub"}""")
                    if (path.startsWith("/api/v1/ws")) return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            webSocket.send("""{"type":"hello","hub_id":"test-hub","features":["sessions_list"]}""")
                        }
                    })
                    if (path == "/api/v1/agents/display-settings") {
                        if (request.method == "GET") {
                            if (getStatus != 200) return MockResponse().setResponseCode(getStatus)
                            return MockResponse().setBody(
                                """{"show_botmux":true,"configured":true,"use_herdr_tab_name":false,"sort_by_activity":false,"grouping":"repo","sort":"priority","row_style":"avatar"}""",
                            )
                        }
                        if (request.method == "PUT") {
                            val raw = request.body.readUtf8()
                            bodies += raw
                            if (putStatus != 200) return MockResponse().setResponseCode(putStatus).setBody("""{"code":"forbidden","error":"only full access may change Agents display settings"}""")
                            val obj = JsonCodec.parseToJsonElement(raw).jsonObject
                            val grouping = obj["grouping"]?.jsonPrimitive?.content ?: "repo"
                            val sort = obj["sort"]?.jsonPrimitive?.content ?: "priority"
                            val rowStyle = obj["row_style"]?.jsonPrimitive?.content ?: "avatar"
                            val activity = obj["sort_by_activity"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: (sort == "updated")
                            return MockResponse().setBody(
                                """{"show_botmux":true,"configured":true,"use_herdr_tab_name":false,"sort_by_activity":$activity,"grouping":"$grouping","sort":"$sort","row_style":"$rowStyle"}""",
                            )
                        }
                    }
                    return MockResponse().setResponseCode(404)
                }
            }
            server.start(InetAddress.getLoopbackAddress(), 0)
            val endpoint = Endpoint(server.url("/").newBuilder().host(loopback).build().toString().removeSuffix("/"), "local")
            val config = HubConnectionConfig("test-hub", null, "token", listOf(endpoint), "test")
            OkHttpHubConnection(config, HubNetwork("online")).use { connection ->
                withTimeout(5_000) { connection.currentHello.first { it != null } }
                val api = HttpHubPreferencesTransport(connection)

                val initial = api.read()
                assertEquals(AgentsDisplayGrouping.Repo, initial.grouping)
                assertEquals(AgentsDisplaySort.Priority, initial.sort)
                assertEquals(false, initial.sortByActivity)
                assertEquals(AgentsDisplayRowStyle.Avatar, initial.rowStyle)

                val g = api.setGrouping(AgentsDisplayGrouping.Space)
                assertEquals(AgentsDisplayGrouping.Space, g.grouping)
                val s = api.setSort(AgentsDisplaySort.Updated)
                assertEquals(AgentsDisplaySort.Updated, s.sort)
                assertEquals(true, s.sortByActivity)
                val r = api.setRowStyle(AgentsDisplayRowStyle.Compact)
                assertEquals(AgentsDisplayRowStyle.Compact, r.rowStyle)
                val a = api.setSortByActivity(true)
                assertEquals(true, a.sortByActivity)

                // Every PUT body must carry strictly one JSON field.
                assertEquals(4, bodies.size)
                assertEquals(setOf("grouping"), JsonCodec.parseToJsonElement(bodies[0]).jsonObject.keys)
                assertEquals(setOf("sort"), JsonCodec.parseToJsonElement(bodies[1]).jsonObject.keys)
                assertEquals(setOf("row_style"), JsonCodec.parseToJsonElement(bodies[2]).jsonObject.keys)
                assertEquals(setOf("sort_by_activity"), JsonCodec.parseToJsonElement(bodies[3]).jsonObject.keys)
                assertEquals("space", JsonCodec.parseToJsonElement(bodies[0]).jsonObject["grouping"]?.jsonPrimitive?.content)
                assertEquals("updated", JsonCodec.parseToJsonElement(bodies[1]).jsonObject["sort"]?.jsonPrimitive?.content)
                assertEquals("compact", JsonCodec.parseToJsonElement(bodies[2]).jsonObject["row_style"]?.jsonPrimitive?.content)
                assertEquals("true", JsonCodec.parseToJsonElement(bodies[3]).jsonObject["sort_by_activity"]?.jsonPrimitive?.content)

                // 403 read-only device refusal maps to HubFailure(status = 403).
                putStatus = 403
                val forbidden = assertThrows(HubFailure::class.java) { runBlocking { api.setGrouping(AgentsDisplayGrouping.Todo) } }
                assertEquals(403, forbidden.status)

                // 404 older hub maps to HubFailure(status = 404).
                getStatus = 404
                val missing = assertThrows(HubFailure::class.java) { runBlocking { api.read() } }
                assertEquals(404, missing.status)
            }
        }
    }

    @Test fun sessionPageRequestsWithSpaceOrderOnlyWhenAdvertisedAndNeverForCounts() = runBlocking {
        val pageJson = """{"sessions":[],"remove":[],"has_more":false,"revision":"r1","total":0,"space_order":[{"machine_id":"box","id":"s2"},{"machine_id":"box","id":""}]}"""
        val countsJson = """{"total":0,"machine":{},"project":{},"group":{},"state":{},"revision":"r1"}"""
        val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        var advertised = false
        ProtocolCompatibilityMockServer().use { server ->
            val transport = HubChatTransport(
                send = { path, method, body, headers ->
                    client.newCall(Request.Builder().url(server.url(path)).method(method, body).apply {
                        headers.forEach { (k, v) -> header(k, v) }
                    }.build()).execute()
                },
                spaceOrder = { advertised },
            )
            // Older hub (feature absent): never sends with_space_order.
            server.enqueue(MockResponse().setBody(pageJson))
            transport.sessionPage(SessionListFilter())
            assertNull(server.takeRequest().requestUrl!!.queryParameter("with_space_order"))

            // Newer hub (sessions_space_order advertised): page, cursor, delta, and complete reads send with_space_order=1.
            advertised = true
            server.enqueue(MockResponse().setBody(pageJson))
            val page = transport.sessionPage(SessionListFilter(), cursor = "c1", since = "r0")
            val pageUrl = server.takeRequest().requestUrl!!
            assertEquals("1", pageUrl.queryParameter("with_space_order"))
            assertEquals(listOf(SpaceOrderRef("box", "s2"), SpaceOrderRef("box", "")), page.spaceOrder)

            server.enqueue(MockResponse().setBody(pageJson))
            transport.sessionPage(SessionListFilter(requiresCompleteMembership = true))
            assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("with_space_order"))

            // Counts query must never include with_space_order.
            server.enqueue(MockResponse().setBody(countsJson))
            transport.sessionCounts(SessionListFilter())
            val countsUrl = server.takeRequest().requestUrl!!
            assertEquals("1", countsUrl.queryParameter("counts"))
            assertNull(countsUrl.queryParameter("with_space_order"))

            // Malformed space_order drops only the order, keeping the valid page.
            server.enqueue(MockResponse().setBody("""{"sessions":[],"remove":[],"has_more":false,"revision":"r2","total":0,"space_order":{"box":"s2"}}"""))
            val odd = transport.sessionPage(SessionListFilter())
            assertEquals("r2", odd.revision)
            assertNull(odd.spaceOrder)
            assertEquals("sessions_space_order", SESSIONS_SPACE_ORDER)
        }
    }
}
