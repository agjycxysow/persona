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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import persona.core.contracts.Hello
import persona.core.contracts.NavigationEvent
import persona.core.contracts.ServerEvent
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.NavigationFetchResult
import persona.core.contracts.api.NavigationPreferencesApi
import persona.core.contracts.api.NavigationSaveResult
import persona.core.contracts.api.NavigationSyncStatus
import persona.core.contracts.api.SidebarPageGroup
import persona.core.contracts.api.SidebarPrefs
import java.io.IOException

class SidebarNavigationRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private class FakeConnection : HubConnection {
        override val state = MutableStateFlow(ConnectionState.Online)
        override val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 16)
        override fun reconnect() = Unit
        override fun send(message: JsonObject) = false
    }

    private class FakeNavigationApi(
        var fetch: suspend () -> NavigationFetchResult = { NavigationFetchResult.Loaded(null) },
        var save: suspend (SidebarPrefs) -> NavigationSaveResult = { NavigationSaveResult.Saved(it) },
    ) : NavigationPreferencesApi {
        val puts = mutableListOf<SidebarPrefs>()
        var reads = 0
        override suspend fun readNavigation(): NavigationFetchResult {
            reads++
            return fetch()
        }
        override suspend fun putSidebarPages(pages: SidebarPrefs): NavigationSaveResult {
            puts += pages
            return save(pages)
        }
    }

    private fun withScope(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    @Test fun restoresCachedPrefsOnStartupAndSyncsFromHubAndWebSocketPush() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val initial = SidebarPrefs(order = listOf("todos", "inbox"), hidden = listOf("kb"))
        val conn1 = FakeConnection()
        val api1 = FakeNavigationApi(
            fetch = { NavigationFetchResult.Unsupported },
            save = { NavigationSaveResult.Unsupported },
        )
        val repo1 = SidebarNavigationRepository(api1, conn1, scope, disk)
        repo1.refresh()
        assertTrue(repo1.update(initial))
        assertEquals(NavigationSyncStatus.LocalOnly, repo1.state.value.syncStatus)

        // Second session restores local cache immediately, then upgrades to hub record on refresh.
        val remote = SidebarPrefs(
            order = listOf("inbox", "todos"),
            hidden = listOf("routines"),
            groups = listOf(SidebarPageGroup("u:work", "Work"), SidebarPageGroup("")),
            assign = mapOf("inbox" to "u:work"),
        )
        val conn2 = FakeConnection()
        val api2 = FakeNavigationApi(fetch = { NavigationFetchResult.Loaded(remote) })
        val repo2 = SidebarNavigationRepository(api2, conn2, scope, disk)
        repo2.refresh()
        assertEquals(remote, repo2.state.value.prefs)
        assertEquals(NavigationSyncStatus.Synced, repo2.state.value.syncStatus)

        // Live WebSocket navigation event updates state immediately without extra GET.
        withTimeout(5000) { conn2.events.subscriptionCount.first { it > 0 } }
        val pushed = SidebarPrefs(hidden = listOf("health"))
        val readsBeforePush = api2.reads
        conn2.events.emit(NavigationEvent(pages = pushed))
        withTimeout(5000) { repo2.state.first { it.prefs == pushed } }
        assertEquals(pushed, repo2.state.value.prefs)
        assertEquals(readsBeforePush, api2.reads)
    }

    @Test fun handsOverLocalPrefsWhenHubHasNoRecordYet() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val local = SidebarPrefs(hidden = listOf("routines"))
        val localRepo = SidebarNavigationRepository(null, null, scope, disk)
        assertTrue(localRepo.update(local))

        val conn = FakeConnection()
        val api = FakeNavigationApi(fetch = { NavigationFetchResult.Loaded(null) })
        val syncedRepo = SidebarNavigationRepository(api, conn, scope, disk)
        syncedRepo.refresh()
        assertTrue(api.puts.isNotEmpty())
        assertEquals(local, api.puts.first())
        assertEquals(local, syncedRepo.state.value.prefs)
        assertEquals(NavigationSyncStatus.Synced, syncedRepo.state.value.syncStatus)
    }

    @Test fun readOnly403HandoverPreservesCachedLocalPrefsInMemoryAndOnDisk() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val cachedLocal = SidebarPrefs(
            order = listOf("todos", "inbox"),
            hidden = listOf("routines"),
            groups = listOf(SidebarPageGroup("u:daily", "Daily"), SidebarPageGroup("")),
            assign = mapOf("todos" to "u:daily"),
        )

        // 1. Older hub without /api/v1/navigation: device caches chosen arrangement locally.
        val oldHubApi = FakeNavigationApi(
            fetch = { NavigationFetchResult.Unsupported },
            save = { NavigationSaveResult.Unsupported },
        )
        val oldRepo = SidebarNavigationRepository(oldHubApi, FakeConnection(), scope, disk)
        oldRepo.refresh()
        assertTrue(oldRepo.update(cachedLocal))
        assertEquals(NavigationSyncStatus.LocalOnly, oldRepo.state.value.syncStatus)

        // 2. Hub upgrades with no stored record yet (remotePages == null), while this device is read-only (403).
        val upgradedConn = FakeConnection()
        val upgradedApi = FakeNavigationApi(
            fetch = { NavigationFetchResult.Loaded(null) },
            save = { NavigationSaveResult.ReadOnly },
        )
        val upgradedRepo = SidebarNavigationRepository(upgradedApi, upgradedConn, scope, disk)
        upgradedRepo.refresh()
        assertTrue(upgradedApi.puts.isNotEmpty())
        assertEquals(cachedLocal, upgradedRepo.state.value.prefs)
        assertEquals(NavigationSyncStatus.ReadOnly, upgradedRepo.state.value.syncStatus)

        // 3. Cold restart from disk must still restore cachedLocal (disk was not overwritten with Empty).
        val coldRestartRepo = SidebarNavigationRepository(null, null, scope, disk)
        coldRestartRepo.refresh()
        assertEquals(cachedLocal, coldRestartRepo.state.value.prefs)

        // 4. Once a full-access device writes to the hub, a live navigation push updates this read-only device.
        withTimeout(5000) { upgradedConn.events.subscriptionCount.first { it > 0 } }
        val remoteWritten = SidebarPrefs(hidden = listOf("kb"))
        upgradedConn.events.emit(NavigationEvent(pages = remoteWritten))
        withTimeout(5000) { upgradedRepo.state.first { it.prefs == remoteWritten } }
        assertEquals(remoteWritten, upgradedRepo.state.value.prefs)
        assertEquals(NavigationSyncStatus.ReadOnly, upgradedRepo.state.value.syncStatus)
    }

    @Test fun readOnly403RevertsOptimisticEditWhenHubHasAuthoritativeRecord() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val authoritative = SidebarPrefs(hidden = listOf("routines"))
        val conn = FakeConnection()
        val api = FakeNavigationApi(
            fetch = { NavigationFetchResult.Loaded(authoritative) },
            save = { NavigationSaveResult.ReadOnly },
        )
        val repo = SidebarNavigationRepository(api, conn, scope, disk)
        repo.refresh()
        assertEquals(authoritative, repo.state.value.prefs)

        val ok = repo.update(SidebarPrefs(hidden = listOf("kb")))
        assertFalse(ok)
        assertEquals(authoritative, repo.state.value.prefs)
        assertEquals(NavigationSyncStatus.ReadOnly, repo.state.value.syncStatus)

        // Disk also reverted to the authoritative remote record.
        val restarted = SidebarNavigationRepository(null, null, scope, disk)
        restarted.refresh()
        assertEquals(authoritative, restarted.state.value.prefs)
    }

    @Test fun pendingUploadRejectedWith403RevertsWhenHubHasAuthoritativeRecord() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val offlineApi = FakeNavigationApi(
            fetch = { throw IOException("offline") },
            save = { throw IOException("offline") },
        )
        val offlineEdit = SidebarPrefs(hidden = listOf("kb"))
        val repo1 = SidebarNavigationRepository(offlineApi, FakeConnection(), scope, disk)
        assertFalse(repo1.update(offlineEdit))
        assertEquals(NavigationSyncStatus.Error, repo1.state.value.syncStatus)

        // After restart, hub holds an authoritative record and refuses this read-only device with 403.
        val authoritative = SidebarPrefs(hidden = listOf("routines"))
        val readOnlyApi = FakeNavigationApi(
            fetch = { NavigationFetchResult.Loaded(authoritative) },
            save = { NavigationSaveResult.ReadOnly },
        )
        val repo2 = SidebarNavigationRepository(readOnlyApi, FakeConnection(), scope, disk)
        repo2.refresh()
        assertEquals(authoritative, repo2.state.value.prefs)
        assertEquals(NavigationSyncStatus.ReadOnly, repo2.state.value.syncStatus)
    }

    @Test fun failedWriteKeepsLocalEditAndRetriesOnReconnectHello() = withScope { scope ->
        val disk = ListSnapshotStore(temporary.newFolder())
        val conn = FakeConnection()
        var failWrite = true
        val api = FakeNavigationApi(
            fetch = { NavigationFetchResult.Loaded(SidebarPrefs.Empty) },
            save = { pages ->
                if (failWrite) throw IOException("offline")
                NavigationSaveResult.Saved(pages)
            },
        )
        val repo = SidebarNavigationRepository(api, conn, scope, disk)
        repo.refresh()

        val edited = SidebarPrefs(order = listOf("todos", "inbox"), hidden = listOf("health"))
        assertFalse(repo.update(edited))
        assertEquals(edited, repo.state.value.prefs)
        assertEquals(NavigationSyncStatus.Error, repo.state.value.syncStatus)

        // Reconnect hello retries pending upload rather than overwriting with stale remote state.
        withTimeout(5000) { conn.events.subscriptionCount.first { it > 0 } }
        failWrite = false
        conn.events.emit(Hello(hubId = "test-hub", resumed = false))
        withTimeout(5000) { repo.state.first { it.syncStatus == NavigationSyncStatus.Synced } }
        assertEquals(edited, repo.state.value.prefs)
        assertEquals(NavigationSyncStatus.Synced, repo.state.value.syncStatus)
        assertEquals(2, api.puts.size)
    }
}
