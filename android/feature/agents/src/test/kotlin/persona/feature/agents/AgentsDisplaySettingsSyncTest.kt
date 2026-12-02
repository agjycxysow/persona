package persona.feature.agents

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import persona.core.contracts.Hello
import persona.core.contracts.JsonCodec
import persona.core.contracts.SessionKey
import persona.core.contracts.api.*
import persona.core.domain.sort.AgentGrouping
import persona.core.domain.sort.AgentListDisplay
import persona.core.domain.sort.AgentRowStyle
import persona.core.domain.sort.AgentSort
import persona.core.hub.HubError
import persona.core.hub.HubFailure

@OptIn(ExperimentalCoroutinesApi::class)
class AgentsDisplaySettingsSyncTest {
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private class FakeHubPreferences : HubPreferences {
        override val preferences = MutableStateFlow(HubPreferencesSnapshot())
        override suspend fun refresh() = Unit
        override suspend fun togglePin(path: String, space: Boolean) = Unit
        override suspend fun toggleMute(path: String, space: Boolean) = Unit
        override suspend fun markSeen(session: SessionKey, version: String) = Unit
    }

    private class FakeDisplayApi(var setting: AgentsDisplaySettings) : AgentDisplayApi {
        val writes = mutableListOf<Pair<String, String>>()
        var readFailure: Exception? = null
        var writeFailure: Exception? = null
        var readGate: CompletableDeferred<Unit>? = null

        override suspend fun read(): AgentsDisplaySettings {
            readGate?.await()
            readFailure?.let { throw it }
            return setting
        }

        override suspend fun migrateHidden(): AgentsDisplaySettings = setting

        override suspend fun setGrouping(grouping: AgentsDisplayGrouping): AgentsDisplaySettings {
            writes += "grouping" to grouping.wire
            writeFailure?.let { throw it }
            setting = setting.copy(grouping = grouping, groupingSupported = true)
            return setting
        }

        override suspend fun setSort(sort: AgentsDisplaySort): AgentsDisplaySettings {
            writes += "sort" to sort.wire
            writeFailure?.let { throw it }
            setting = setting.copy(sort = sort, sortSupported = true, sortByActivity = sort == AgentsDisplaySort.Updated)
            return setting
        }

        override suspend fun setSortByActivity(enabled: Boolean): AgentsDisplaySettings {
            writes += "sort_by_activity" to enabled.toString()
            writeFailure?.let { throw it }
            setting = setting.copy(sortByActivity = enabled)
            return setting
        }

        override suspend fun setRowStyle(rowStyle: AgentsDisplayRowStyle): AgentsDisplaySettings {
            writes += "row_style" to rowStyle.wire
            writeFailure?.let { throw it }
            setting = setting.copy(rowStyle = rowStyle, rowStyleSupported = true)
            return setting
        }
    }

    private val onlineHello = MutableStateFlow<SocketHello?>(SocketHello(1, Hello(protocol = 1, serverVersion = "new")))

    @Test fun syncsGroupingSortAndAllFourRowStylesBidirectionallyAndFollowsOtherDevices() = runTest {
        val store = MemoryStore()
        val api = FakeDisplayApi(
            AgentsDisplaySettings(
                showBotmux = true,
                configured = true,
                sortByActivity = false,
                grouping = AgentsDisplayGrouping.Todo,
                sort = AgentsDisplaySort.Priority,
                rowStyle = AgentsDisplayRowStyle.Cards,
            ),
        )
        val hubs = MutableStateFlow(listOf(AgentsDisplayHub("hub-1", null, selected = true, onlineHello, api)))
        val refresh = MutableStateFlow(0)
        val prefs = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { hubs })
        backgroundScope.launch { prefs.watchDisplaySettings(refresh) }
        runCurrent()

        // Follows initial hub settings.
        var snap = prefs.snapshots.first()
        assertEquals(AgentGrouping.Todo, snap.grouping)
        assertEquals(AgentSort.State, snap.sort)
        assertFalse(snap.sortByActivity)
        assertEquals(AgentListDisplay.Cards, snap.display)
        assertEquals(AgentListDisplay.Cards, prefs.display.first())
        assertFalse(snap.compact)

        // Device choices write single-field PUTs to the hub.
        assertTrue(prefs.grouping(AgentGrouping.MachineSpace))
        prefs.sort(AgentSort.Updated)
        prefs.setDisplay(AgentListDisplay.TwoLines)
        assertEquals(listOf("grouping" to "space", "sort" to "updated", "row_style" to "compact"), api.writes)

        snap = prefs.snapshots.first()
        assertEquals(AgentGrouping.MachineSpace, snap.grouping)
        assertEquals(AgentSort.Updated, snap.sort)
        assertTrue(snap.sortByActivity)
        assertEquals(AgentListDisplay.TwoLines, snap.display)
        assertEquals(AgentRowStyle.TwoLines, snap.rowStyle)
        assertFalse(snap.compact)

        // Switching to CompactList writes "list" and preserves non-compact rowStyle locally; compact(false) writes back.
        prefs.setDisplay(AgentListDisplay.CompactList)
        assertEquals("row_style" to "list", api.writes.last())
        snap = prefs.snapshots.first()
        assertEquals(AgentListDisplay.CompactList, snap.display)
        assertTrue(snap.compact)
        assertEquals(AgentRowStyle.TwoLines, snap.rowStyle)

        prefs.compact(false)
        assertEquals("row_style" to "compact", api.writes.last())
        assertEquals(AgentListDisplay.TwoLines, prefs.display.first())

        // Structural sort sets sort_by_activity = false and writes "structural".
        prefs.sort(AgentSort.Structural)
        assertEquals("sort" to "structural", api.writes.last())
        snap = prefs.snapshots.first()
        assertEquals(AgentSort.Structural, snap.sort)
        assertFalse(snap.sortByActivity)

        // Another device changes all three on the hub -> next refresh follows immediately.
        api.setting = api.setting.copy(grouping = AgentsDisplayGrouping.Direction, sort = AgentsDisplaySort.Priority, sortByActivity = false, rowStyle = AgentsDisplayRowStyle.Avatar)
        refresh.value++
        runCurrent()
        snap = prefs.snapshots.first()
        assertEquals(AgentGrouping.Direction, snap.grouping)
        assertEquals(AgentSort.State, snap.sort)
        assertFalse(snap.sortByActivity)
        assertEquals(AgentListDisplay.Avatar, snap.display)
    }

    @Test fun unknownOrEmptyHubGroupingKeepsDeviceChoiceAndSavesWhenChosenLocally() = runTest {
        val store = MemoryStore()
        val api = FakeDisplayApi(
            JsonCodec.decodeFromString<AgentsDisplaySettings>(
                """{"show_botmux":true,"configured":true,"grouping":"unoffered_future_grouping","sort":"","row_style":""}""",
            ),
        )
        val hubs = MutableStateFlow(listOf(AgentsDisplayHub("hub-1", null, selected = true, onlineHello, api)))
        val prefs = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { hubs })
        // Seed local device preferences before the hub responds.
        prefs.grouping(AgentGrouping.State)
        prefs.sort(AgentSort.Updated)
        prefs.setDisplay(AgentListDisplay.Cards)
        assertTrue(api.writes.isEmpty())

        backgroundScope.launch { prefs.watchDisplaySettings(MutableStateFlow(0)) }
        runCurrent()

        // Unoffered grouping and empty "" sort/row_style preserve the device's own choices.
        val snap = prefs.snapshots.first()
        assertEquals(AgentGrouping.State, snap.grouping)
        assertEquals(AgentSort.Updated, snap.sort)
        assertEquals(AgentListDisplay.Cards, snap.display)

        // Choosing a grouping on this device now saves it to the hub because the hub supports the field.
        assertTrue(prefs.grouping(AgentGrouping.App))
        assertEquals(listOf("grouping" to "app"), api.writes)
        assertEquals(AgentGrouping.App, prefs.snapshots.first().grouping)
    }

    @Test fun olderHubOmittingFieldsOrReturning404KeepsLocalBehaviorWithoutPutting() = runTest {
        val store = MemoryStore()
        val olderApi = FakeDisplayApi(AgentsDisplaySettings(showBotmux = true, configured = true))
        val hubs = MutableStateFlow(listOf(AgentsDisplayHub("old-hub", null, selected = true, onlineHello, olderApi)))
        val refresh = MutableStateFlow(0)
        val prefs = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { hubs })
        backgroundScope.launch { prefs.watchDisplaySettings(refresh) }
        runCurrent()

        assertTrue(prefs.grouping(AgentGrouping.Machine))
        prefs.sort(AgentSort.Structural)
        prefs.setDisplay(AgentListDisplay.CompactList)
        assertTrue("Older hub omitting fields must never receive PUTs", olderApi.writes.isEmpty())
        var snap = prefs.snapshots.first()
        assertEquals(AgentGrouping.Machine, snap.grouping)
        assertEquals(AgentSort.Structural, snap.sort)
        assertEquals(AgentListDisplay.CompactList, snap.display)

        // Hub returning 404 clears hub-synced state and continues working locally without crashing.
        olderApi.readFailure = HubFailure(HubError.Server, status = 404)
        refresh.value++
        runCurrent()
        assertTrue(prefs.grouping(AgentGrouping.Recent))
        assertTrue(olderApi.writes.isEmpty())
        snap = prefs.snapshots.first()
        assertEquals(AgentGrouping.Recent, snap.grouping)
    }

    @Test fun readOnly403RefusalDoesNotCrashAndPreservesAuthoritativeHubState() = runTest {
        val store = MemoryStore()
        val api = FakeDisplayApi(
            AgentsDisplaySettings(
                showBotmux = true,
                configured = true,
                grouping = AgentsDisplayGrouping.Space,
                sort = AgentsDisplaySort.Priority,
                rowStyle = AgentsDisplayRowStyle.Cards,
            ),
        )
        val hubs = MutableStateFlow(listOf(AgentsDisplayHub("ro-hub", null, selected = true, onlineHello, api)))
        val prefs = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { hubs })
        backgroundScope.launch { prefs.watchDisplaySettings(MutableStateFlow(0)) }
        runCurrent()

        api.writeFailure = HubFailure(HubError.Server, status = 403, message = "read-only")
        assertFalse(prefs.grouping(AgentGrouping.State))
        prefs.sort(AgentSort.Updated)
        prefs.setDisplay(AgentListDisplay.Avatar)

        val snap = prefs.snapshots.first()
        assertEquals(AgentGrouping.MachineSpace, snap.grouping)
        assertEquals(AgentSort.State, snap.sort)
        assertFalse(snap.sortByActivity)
        assertEquals(AgentListDisplay.Cards, snap.display)
        assertEquals(AgentListDisplay.Cards, prefs.display.first())
    }

    @Test fun staleGetCannotClobberNewerLocalWrite() = runTest {
        val store = MemoryStore()
        val api = FakeDisplayApi(
            AgentsDisplaySettings(
                showBotmux = true,
                configured = true,
                grouping = AgentsDisplayGrouping.Repo,
                sort = AgentsDisplaySort.Priority,
                rowStyle = AgentsDisplayRowStyle.Avatar,
            ),
        )
        val hubs = MutableStateFlow(listOf(AgentsDisplayHub("hub-1", null, selected = true, onlineHello, api)))
        val refresh = MutableStateFlow(0)
        val prefs = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { hubs })
        backgroundScope.launch { prefs.watchDisplaySettings(refresh) }
        runCurrent()
        assertEquals(AgentGrouping.Repo, prefs.snapshots.first().grouping)

        // Start a GET that stalls in-flight, then perform a user write while it is pending.
        val gate = CompletableDeferred<Unit>()
        api.readGate = gate
        refresh.value++
        runCurrent()

        val writeJob = launch { prefs.grouping(AgentGrouping.Todo) }
        runCurrent()
        // Release the stale GET ("repo"); the newer write ("todo") must win.
        gate.complete(Unit)
        runCurrent()
        writeJob.join()

        assertEquals(AgentGrouping.Todo, prefs.snapshots.first().grouping)
        assertEquals(AgentsDisplayGrouping.Todo, api.setting.grouping)
    }

    @Test fun omittedOrEmptySortHonorsHubSortByActivityTrueAndPersistsAcrossRestart() = runTest {
        val store = MemoryStore()
        // Hub omits `sort` completely (older hub) while reporting `sort_by_activity: true`.
        val api = FakeDisplayApi(
            AgentsDisplaySettings(showBotmux = true, configured = true, sortByActivity = true),
        )
        val hubs = MutableStateFlow(listOf(AgentsDisplayHub("activity-hub", null, selected = true, onlineHello, api)))
        val refresh = MutableStateFlow(0)
        val prefs = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { hubs })
        // Local device had Priority before connecting; hub activity order must win.
        prefs.sort(AgentSort.State)
        assertTrue(api.writes.isEmpty())

        backgroundScope.launch { prefs.watchDisplaySettings(refresh) }
        runCurrent()

        var snap = prefs.snapshots.first()
        assertEquals(AgentSort.Updated, snap.sort)
        assertTrue(snap.sortByActivity)

        // Fresh AgentsPreferences reading persisted DataStore before any new GET retains Updated.
        val coldHubs = MutableStateFlow(
            listOf(AgentsDisplayHub("activity-hub", null, selected = true, MutableStateFlow(null), api)),
        )
        val restarted = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { coldHubs })
        assertEquals(AgentSort.Updated, restarted.snapshots.first().sort)
        assertTrue(restarted.snapshots.first().sortByActivity)

        // Switching away on a read-only (403) older hub rolls back to authoritative Updated.
        api.writeFailure = HubFailure(HubError.Server, status = 403, message = "read-only")
        prefs.sort(AgentSort.State)
        assertEquals(listOf("sort_by_activity" to "false"), api.writes)
        assertEquals(AgentSort.Updated, prefs.snapshots.first().sort)
        assertTrue(prefs.snapshots.first().sortByActivity)

        // Writable older hub accepts PUT {"sort_by_activity": false} and switches to the chosen local sort.
        api.writeFailure = null
        prefs.sort(AgentSort.Structural)
        assertEquals("sort_by_activity" to "false", api.writes.last())
        snap = prefs.snapshots.first()
        assertEquals(AgentSort.Structural, snap.sort)
        assertFalse(snap.sortByActivity)

        // With sort_by_activity: false and sort omitted, switching between State and Structural stays local (no PUT).
        val writesBeforeLocal = api.writes.size
        prefs.sort(AgentSort.State)
        assertEquals(writesBeforeLocal, api.writes.size)
        assertEquals(AgentSort.State, prefs.snapshots.first().sort)

        // Empty "" or unknown sort with sort_by_activity: true also opens in Updated; valid sort overrides it.
        api.setting = AgentsDisplaySettings(showBotmux = true, configured = true, sort = null, sortSupported = true, sortByActivity = true)
        refresh.value++
        runCurrent()
        assertEquals(AgentSort.Updated, prefs.snapshots.first().sort)

        // Read-only 403 when hub has sort="" and sort_by_activity=true keeps authoritative Updated.
        api.writeFailure = HubFailure(HubError.Server, status = 403, message = "read-only")
        prefs.sort(AgentSort.State)
        assertEquals("sort" to "priority", api.writes.last())
        assertEquals(AgentSort.Updated, prefs.snapshots.first().sort)
        api.writeFailure = null

        api.setting = JsonCodec.decodeFromString<AgentsDisplaySettings>(
            """{"show_botmux":true,"configured":true,"sort":"future_word","sort_by_activity":true}""",
        )
        refresh.value++
        runCurrent()
        assertEquals(AgentSort.Updated, prefs.snapshots.first().sort)

        // Valid hub `sort` wins over `sort_by_activity`; `sort: ""` + `sort_by_activity: false` keeps local choice.
        api.setting = AgentsDisplaySettings(showBotmux = true, configured = true, sort = AgentsDisplaySort.Structural, sortByActivity = true)
        refresh.value++
        runCurrent()
        assertEquals(AgentSort.Structural, prefs.snapshots.first().sort)

        api.setting = AgentsDisplaySettings(showBotmux = true, configured = true, sort = null, sortSupported = true, sortByActivity = false)
        refresh.value++
        runCurrent()
        assertEquals(AgentSort.State, prefs.snapshots.first().sort)

        // 404 clears cached hub sort_by_activity so local choice takes over.
        api.setting = AgentsDisplaySettings(showBotmux = true, configured = true, sortByActivity = true)
        refresh.value++
        runCurrent()
        assertEquals(AgentSort.Updated, prefs.snapshots.first().sort)

        api.readFailure = HubFailure(HubError.Server, status = 404)
        refresh.value++
        runCurrent()
        assertEquals(AgentSort.State, prefs.snapshots.first().sort)
    }

    @Test fun detailedAfterCompactRestoresHubRowStyleWithoutLocalKeyOrStaleLocalOverride() = runTest {
        // Case 1: Another device set hub row_style = "cards"; this device never set local row-style.
        val store = MemoryStore()
        val api = FakeDisplayApi(
            AgentsDisplaySettings(
                showBotmux = true,
                configured = true,
                rowStyle = AgentsDisplayRowStyle.Cards,
            ),
        )
        val hubs = MutableStateFlow(listOf(AgentsDisplayHub("hub-cards", null, selected = true, onlineHello, api)))
        val refresh = MutableStateFlow(0)
        val prefs = AgentsPreferences(store, FakeHubPreferences(), AgentsDisplayHubs { hubs })
        backgroundScope.launch { prefs.watchDisplaySettings(refresh) }
        runCurrent()

        var snap = prefs.snapshots.first()
        assertEquals(AgentListDisplay.Cards, snap.display)
        assertEquals(AgentRowStyle.Cards, snap.rowStyle)
        assertFalse(snap.compact)

        // Switching to Compact List remembers hub's Cards; toggling Detailed restores Cards instead of Avatar.
        prefs.compact(true)
        assertEquals(listOf("row_style" to "list"), api.writes)
        snap = prefs.snapshots.first()
        assertEquals(AgentListDisplay.CompactList, snap.display)
        assertTrue(snap.compact)
        assertEquals(AgentRowStyle.Cards, snap.rowStyle)

        prefs.compact(false)
        assertEquals(listOf("row_style" to "list", "row_style" to "cards"), api.writes)
        assertEquals(AgentsDisplayRowStyle.Cards, api.setting.rowStyle)
        snap = prefs.snapshots.first()
        assertEquals(AgentListDisplay.Cards, snap.display)
        assertEquals(AgentRowStyle.Cards, snap.rowStyle)
        assertFalse(snap.compact)

        // Case 2: Device had stale local TwoLines before pairing; hub has Cards -> Compact List via setDisplay ->
        // restart -> Detailed restores hub's Cards (not stale local TwoLines or default Avatar).
        val staleStore = MemoryStore()
        val olderApi = FakeDisplayApi(AgentsDisplaySettings(showBotmux = true, configured = true))
        val hubB = FakeDisplayApi(AgentsDisplaySettings(showBotmux = true, configured = true, rowStyle = AgentsDisplayRowStyle.Cards))
        val multiHubs = MutableStateFlow(listOf(AgentsDisplayHub("older-hub", null, selected = true, onlineHello, olderApi)))
        val multiRefresh = MutableStateFlow(0)
        val multiPrefs = AgentsPreferences(staleStore, FakeHubPreferences(), AgentsDisplayHubs { multiHubs })
        backgroundScope.launch { multiPrefs.watchDisplaySettings(multiRefresh) }
        runCurrent()
        multiPrefs.setDisplay(AgentListDisplay.TwoLines)
        assertEquals(AgentListDisplay.TwoLines, multiPrefs.snapshots.first().display)

        // Switch to newer hub whose shared row_style is Cards.
        multiHubs.value = listOf(
            AgentsDisplayHub("older-hub", null, selected = false, onlineHello, olderApi),
            AgentsDisplayHub("hub-b", "g22222222", selected = true, onlineHello, hubB),
        )
        runCurrent()
        assertEquals(AgentListDisplay.Cards, multiPrefs.snapshots.first().display)

        multiPrefs.setDisplay(AgentListDisplay.CompactList)
        assertEquals(listOf("row_style" to "list"), hubB.writes)
        assertEquals(AgentRowStyle.Cards, multiPrefs.snapshots.first().rowStyle)

        // Cold restart before any new GET still remembers hub-b's Cards and restores it on compact(false).
        val coldHubs = MutableStateFlow(
            listOf(AgentsDisplayHub("hub-b", "g22222222", selected = true, MutableStateFlow(null), hubB)),
        )
        val restarted = AgentsPreferences(staleStore, FakeHubPreferences(), AgentsDisplayHubs { coldHubs })
        assertEquals(AgentListDisplay.CompactList, restarted.snapshots.first().display)
        assertEquals(AgentRowStyle.Cards, restarted.snapshots.first().rowStyle)

        // Read-only (403) refusal on Detailed keeps CompactList + remembered Cards intact.
        hubB.writeFailure = HubFailure(HubError.Server, status = 403, message = "read-only")
        restarted.compact(false)
        assertEquals(listOf("row_style" to "list", "row_style" to "cards"), hubB.writes)
        assertEquals(AgentListDisplay.CompactList, restarted.snapshots.first().display)
        assertEquals(AgentRowStyle.Cards, restarted.snapshots.first().rowStyle)

        // Switching back to the older hub keeps its own local TwoLines choice unpolluted by hub-b's Cards.
        hubB.writeFailure = null
        multiHubs.value = listOf(
            AgentsDisplayHub("older-hub", null, selected = true, onlineHello, olderApi),
            AgentsDisplayHub("hub-b", "g22222222", selected = false, onlineHello, hubB),
        )
        runCurrent()
        assertEquals(AgentRowStyle.TwoLines, multiPrefs.snapshots.first().rowStyle)

        // Switching back to hub-b and tapping Detailed succeeds and PUTs "cards".
        restarted.compact(false)
        assertEquals("row_style" to "cards", hubB.writes.last())
        assertEquals(AgentsDisplayRowStyle.Cards, hubB.setting.rowStyle)
        assertEquals(AgentListDisplay.Cards, restarted.snapshots.first().display)

        // Case 3: Another device switches hub-b remotely from Cards to List, then this phone toggles Detailed -> restores Cards.
        hubB.setting = hubB.setting.copy(rowStyle = AgentsDisplayRowStyle.List)
        multiHubs.value = listOf(AgentsDisplayHub("hub-b", "g22222222", selected = true, onlineHello, hubB))
        multiRefresh.value++
        runCurrent()
        assertEquals(AgentListDisplay.CompactList, multiPrefs.snapshots.first().display)
        assertEquals(AgentRowStyle.Cards, multiPrefs.snapshots.first().rowStyle)

        multiPrefs.compact(false)
        assertEquals("row_style" to "cards", hubB.writes.last())
        assertEquals(AgentListDisplay.Cards, multiPrefs.snapshots.first().display)
    }
}
