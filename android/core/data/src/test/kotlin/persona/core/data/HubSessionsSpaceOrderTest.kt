package persona.core.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test
import persona.core.contracts.*
import persona.core.contracts.api.*

@OptIn(ExperimentalCoroutinesApi::class)
class HubSessionsSpaceOrderTest {
    private class FakeConnection : HubConnection {
        override val state = MutableStateFlow(ConnectionState.Connecting)
        override val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 32)
        override var lastHello: Hello? = null
        override fun reconnect() = Unit
        override fun send(message: JsonObject) = true
        suspend fun emitHello(features: List<String>) {
            val hello = Hello(features = features)
            lastHello = hello
            events.emit(hello)
        }
    }

    private class FakeTransport : ChatTransport {
        var revision = "r1"
        var order: List<SpaceOrderRef>? = listOf(SpaceOrderRef("box", "c"), SpaceOrderRef("box", "a"))
        var pageReads = 0
        var deltaReads = 0
        override suspend fun machines() = listOf(Machine("box", "Box", online = true))
        override suspend fun sessions() = emptyList<Session>()
        override suspend fun sessionPage(filter: SessionListFilter, cursor: String?, since: String?): SessionListPage {
            if (since != null) deltaReads++ else pageReads++
            return SessionListPage(
                sessions = listOf(Session("box", "s1", spaceId = "c", state = "working")),
                hasMore = false,
                revision = revision,
                total = 1,
                spaceOrder = order,
            )
        }
        override suspend fun sessionCounts(filter: SessionListFilter) = SessionListCounts(total = 1, revision = revision)
        override suspend fun items(session: SessionKey, query: ItemsQuery) = ItemsResponse()
        override suspend fun interactions() = emptyList<Interaction>()
        override suspend fun resolve(id: String, resolution: Resolution) = Unit
        override suspend fun image(session: SessionKey, itemId: String) = byteArrayOf()
        override suspend fun fullItem(session: SessionKey, itemId: String): Item = error("unused")
    }

    @Test fun readsSpaceOrderFollowsSpaceOrderOnlyHintAndClearsWhenFeatureDrops() = runTest {
        val transport = FakeTransport()
        val connection = FakeConnection()
        val repo = HubSessionsRepository(transport, connection, backgroundScope)
        connection.emitHello(listOf("sessions_list", SESSIONS_SPACE_ORDER))
        repo.setListFilter(SessionListFilter(requiresCompleteMembership = true))
        connection.state.value = ConnectionState.Online
        runCurrent()

        assertEquals(listOf(SpaceOrderRef("box", "c"), SpaceOrderRef("box", "a")), repo.listStatus.value.spaceOrder)
        val deltasAfterConnect = transport.deltaReads

        // Plain same-revision hint without space_order=true starts no read.
        connection.events.emit(SessionsListEvent("r1", spaceOrder = false))
        advanceTimeBy(300); runCurrent()
        assertEquals(deltasAfterConnect, transport.deltaReads)

        // Same-revision hint WITH space_order=true (e.g. pin changed with no row change) forces a read and updates order.
        transport.order = listOf(SpaceOrderRef("box", "a"), SpaceOrderRef("box", "c"))
        connection.events.emit(SessionsListEvent("r1", spaceOrder = true))
        advanceTimeBy(300); runCurrent()
        assertEquals(deltasAfterConnect + 1, transport.deltaReads)
        assertEquals(listOf(SpaceOrderRef("box", "a"), SpaceOrderRef("box", "c")), repo.listStatus.value.spaceOrder)

        // Dropping sessions_space_order in a new Hello immediately clears spaceOrder back to app fallback.
        connection.emitHello(listOf("sessions_list"))
        runCurrent()
        assertNull(repo.listStatus.value.spaceOrder)

        // Subsequent space_order hint while feature is absent does not trigger a read.
        val deltasAfterDrop = transport.deltaReads
        connection.events.emit(SessionsListEvent("r1", spaceOrder = true))
        advanceTimeBy(300); runCurrent()
        assertEquals(deltasAfterDrop, transport.deltaReads)
        assertNull(repo.listStatus.value.spaceOrder)
    }

    @Test fun olderHubWithoutFeatureKeepsSpaceOrderNull() = runTest {
        val transport = FakeTransport()
        val connection = FakeConnection()
        val repo = HubSessionsRepository(transport, connection, backgroundScope)
        connection.emitHello(listOf("sessions_list"))
        repo.setListFilter(SessionListFilter(requiresCompleteMembership = true))
        connection.state.value = ConnectionState.Online
        runCurrent()

        assertNull(repo.listStatus.value.spaceOrder)
        val deltas = transport.deltaReads
        connection.events.emit(SessionsListEvent("r1", spaceOrder = true))
        advanceTimeBy(300); runCurrent()
        assertEquals(deltas, transport.deltaReads)
        assertNull(repo.listStatus.value.spaceOrder)
    }
}
