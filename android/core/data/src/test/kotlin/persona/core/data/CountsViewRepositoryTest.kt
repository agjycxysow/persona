package persona.core.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import persona.core.contracts.CountsEvent
import persona.core.contracts.CountsViewFeature
import persona.core.contracts.Hello
import persona.core.contracts.ServerEvent
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.HubManager
import persona.core.contracts.api.ManagerRoster
import persona.core.contracts.generated.CountsEpoch
import persona.core.contracts.generated.CountsView
import persona.core.contracts.generated.CountsViewCount
import persona.core.contracts.generated.CountsViewCounts
import persona.core.contracts.generated.CountsViewTotals

class CountsViewRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private class FakeConnection(
        override var lastHello: Hello? = null,
        override var latestCountsViews: Map<String, CountsView> = emptyMap(),
    ) : HubConnection {
        override val state = MutableStateFlow(ConnectionState.Online)
        override val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 32)
        override fun reconnect() = Unit
        override fun send(message: JsonObject) = false
    }

    private fun sampleView(
        agents: Int? = 2,
        todos: Int? = 3,
        persona: Int? = 1,
        rev: Int = 1,
        epoch: String = "e1",
    ) = CountsView(
        epoch = CountsEpoch(epoch),
        rev = rev,
        asOf = 1_795_593_605_000L,
        build = "1.0.0",
        counts = CountsViewCounts(
            agentsNeedsYou = agents?.let { CountsViewCount(n = it) },
            todosNeedsYou = todos?.let { CountsViewCount(n = it) },
            personaCards = persona?.let { CountsViewCount(n = it) },
        ),
        totals = CountsViewTotals(agentsNeedsYou = agents, todosNeedsYou = todos, personaCards = persona),
    )

    private fun withScope(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    @Test fun seedsInitialSnapshotsAndAppliesLiveEpochRevAndNullRetention() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val initial = sampleView(agents = 2, rev = 5, epoch = "e1")
        val conn = FakeConnection(
            lastHello = Hello(features = listOf(CountsViewFeature)),
            latestCountsViews = mapOf("assistant" to initial),
        )
        val repo = CountsViewRepository("hub-a", conn, scope, disk)
        repo.awaitRestored()
        assertEquals(initial, repo.views.value["hub-a"]?.get("assistant"))

        // Stale lower rev in same epoch is ignored, null view retains previous, and higher rev (including 0) replaces.
        conn.events.emit(CountsEvent("assistant", sampleView(agents = 9, rev = 4, epoch = "e1")))
        conn.events.emit(CountsEvent("assistant", null))
        val zero = sampleView(agents = 0, todos = 0, persona = 0, rev = 6, epoch = "e1")
        conn.events.emit(CountsEvent("assistant", zero))
        withTimeout(5_000) { repo.views.first { it["hub-a"]?.get("assistant") == zero } }

        // Hub restart hello with counts_view retains kept views; new epoch rev 1 then replaces previous epoch rev 6.
        conn.events.emit(Hello(features = listOf(CountsViewFeature)))
        val restarted = sampleView(agents = 4, rev = 1, epoch = "e2")
        conn.events.emit(CountsEvent("assistant", restarted))
        withTimeout(5_000) { repo.views.first { it["hub-a"]?.get("assistant") == restarted } }

        repo.awaitPersisted()

        // Fresh repository instance restores validated persisted views from the same hub scope.
        val restoredRepo = CountsViewRepository("hub-a", null, scope, disk)
        restoredRepo.awaitRestored()
        assertEquals(restarted, restoredRepo.views.value["hub-a"]?.get("assistant"))
    }

    @Test fun dropsMalformedPersistedEntriesAndClearsWhenHubLacksFeatureOrSignsOut() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val good = sampleView(agents = 5, todos = 0, persona = 0, rev = 0, epoch = "e0")
        val goodJson = persona.core.contracts.CountsWireJson.encodeToString(CountsView.serializer(), good)
        disk.write(
            CountsViewRepository.SNAPSHOT_KEY,
            """{"hub-a":{"good":$goodJson,"bad":{"epoch":"","rev":-1},"neg":{"epoch":"e1","rev":1,"as_of":1,"build":"1","counts":{"agents_needs_you":{"n":-1}}}}}""",
        )

        val conn = FakeConnection()
        val repo = CountsViewRepository("hub-a", conn, scope, disk)
        repo.awaitRestored()
        assertEquals(setOf("good"), repo.views.value["hub-a"]?.keys)
        assertEquals(good, repo.views.value["hub-a"]?.get("good"))

        // Hello without counts_view clears kept views and removes persisted file.
        conn.events.emit(Hello(features = emptyList()))
        withTimeout(5_000) { repo.views.first { it.isEmpty() } }
        repo.awaitPersisted()
        assertNull(disk.read(CountsViewRepository.SNAPSHOT_KEY))
    }

    @Test fun syncRosterPrunesRemovedAndIncapableOnlineManagersWhileKeepingOfflineAndClearHubIsolates() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val conn = FakeConnection(lastHello = Hello(features = listOf(CountsViewFeature)))
        val repo = CountsViewRepository("hub-a", conn, scope, disk)
        repo.awaitRestored()

        conn.events.emit(CountsEvent("assistant", sampleView(agents = 2, rev = 1)))
        conn.events.emit(CountsEvent("m-old", sampleView(agents = 3, rev = 1)))
        conn.events.emit(CountsEvent("m-offline", sampleView(agents = 4, rev = 1)))
        conn.events.emit(CountsEvent("m-gone", sampleView(agents = 5, rev = 1)))
        withTimeout(5_000) { repo.views.first { it["hub-a"]?.keys == setOf("assistant", "m-old", "m-offline", "m-gone") } }

        val roster = ManagerRoster(
            managers = listOf(
                HubManager("assistant", "Personal", online = true, isDefault = true, countsView = true),
                HubManager("m-old", "Old", online = true, countsView = null),
                HubManager("m-offline", "Laptop", online = false, countsView = null),
            ),
            defaultId = "assistant",
        )
        repo.syncRoster(roster, setOf(CountsViewFeature))
        assertEquals(setOf("assistant", "m-offline"), repo.views.value["hub-a"]?.keys)

        // Sign-out drops all views for hub-a and deletes persisted snapshot.
        repo.clearHub("hub-a")
        assertTrue(repo.views.value.isEmpty())
        repo.awaitPersisted()
        assertNull(disk.read(CountsViewRepository.SNAPSHOT_KEY))
    }
}
