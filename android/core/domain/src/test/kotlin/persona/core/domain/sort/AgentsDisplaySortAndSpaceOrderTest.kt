package persona.core.domain.sort

import org.junit.Assert.*
import org.junit.Test
import persona.core.contracts.Machine
import persona.core.contracts.Session
import persona.core.contracts.api.AgentsDisplayGrouping
import persona.core.contracts.api.AgentsDisplayRowStyle
import persona.core.contracts.api.AgentsDisplaySort
import persona.core.contracts.api.SpaceOrderRef
import persona.core.contracts.generated.AgentPhase
import persona.core.contracts.generated.AgentView
import persona.core.contracts.generated.ReasonSeen
import persona.core.contracts.generated.ReasonTurn

class AgentsDisplaySortAndSpaceOrderTest {
    private fun row(
        id: String,
        machine: String = "mac",
        state: String = "working",
        updatedAt: String = "2026-12-01T10:00:00Z",
        stateSince: String? = null,
        spaceId: String? = "s1",
        spaceName: String? = "space-1",
        workspaceId: String? = null,
        spaceIndex: Int? = null,
        slotId: String? = null,
        slotIndex: Int? = null,
        paneIndex: Int? = null,
        paneId: String? = null,
        view: AgentView? = null,
    ) = AgentSession(
        session = Session(
            machineId = machine,
            sessionId = id,
            title = id,
            state = state,
            updatedAt = updatedAt,
            spaceId = spaceId,
            spaceName = spaceName,
            workspaceId = workspaceId,
            spaceIndex = spaceIndex,
            slotId = slotId,
            slotIndex = slotIndex,
            paneIndex = paneIndex,
            paneId = paneId,
            view = view,
        ),
        stateSince = stateSince,
    )

    @Test fun typedContractEnumRoundTripsCoverEveryClosedValue() {
        val groupingCases = listOf(
            AgentsDisplayGrouping.Repo to AgentGrouping.Repo,
            AgentsDisplayGrouping.Space to AgentGrouping.MachineSpace,
            AgentsDisplayGrouping.Todo to AgentGrouping.Todo,
            AgentsDisplayGrouping.State to AgentGrouping.State,
            AgentsDisplayGrouping.Machine to AgentGrouping.Machine,
            AgentsDisplayGrouping.App to AgentGrouping.App,
            AgentsDisplayGrouping.Recent to AgentGrouping.Recent,
            AgentsDisplayGrouping.Direction to AgentGrouping.Direction,
        )
        assertEquals(AgentsDisplayGrouping.entries.size, groupingCases.size)
        for ((wire, grouping) in groupingCases) {
            assertEquals(grouping, AgentGrouping.fromDisplayWire(wire))
            assertEquals(wire, grouping.displayWire)
        }
        assertEquals(AgentsDisplayGrouping.Space, AgentGrouping.Space.displayWire)

        val sortCases = listOf(
            AgentsDisplaySort.Priority to AgentSort.State,
            AgentsDisplaySort.Updated to AgentSort.Updated,
            AgentsDisplaySort.Structural to AgentSort.Structural,
        )
        assertEquals(AgentsDisplaySort.entries.size, sortCases.size)
        for ((wire, sort) in sortCases) {
            assertEquals(sort, AgentSort.fromDisplayWire(wire))
            assertEquals(wire, sort.displayWire)
        }

        // sort_by_activity is true strictly when effective sort is updated.
        assertFalse(AgentSort.State.sortByActivity)
        assertTrue(AgentSort.Updated.sortByActivity)
        assertFalse(AgentSort.Structural.sortByActivity)

        val rowStyleCases = listOf(
            AgentsDisplayRowStyle.Avatar to AgentListDisplay.Avatar,
            AgentsDisplayRowStyle.Compact to AgentListDisplay.TwoLines,
            AgentsDisplayRowStyle.Cards to AgentListDisplay.Cards,
            AgentsDisplayRowStyle.List to AgentListDisplay.CompactList,
        )
        assertEquals(AgentsDisplayRowStyle.entries.size, rowStyleCases.size)
        for ((wire, display) in rowStyleCases) {
            assertEquals(display, AgentListDisplay.fromDisplayWire(wire))
            assertEquals(wire, display.displayWire)
        }
    }

    @Test fun prioritySortStrictlyUsesHubViewRankThenUpdatedThenSessionId() {
        // Deliberately assign lower hub view.rank to a session whose legacy `state` looks less urgent,
        // proving the device consumes hub `view.rank` verbatim and never derives its own rank.
        val hubTop = row(
            id = "b-low-rank",
            state = "idle",
            updatedAt = "2026-12-01T08:00:00Z",
            view = AgentView(phase = AgentPhase.Idle, reason = ReasonSeen(), rank = 1),
        )
        val tieNewer = row(
            id = "z-tie",
            state = "working",
            updatedAt = "2026-12-01T11:00:00Z",
            stateSince = "2026-12-01T11:00:00Z",
            view = AgentView(phase = AgentPhase.Working, reason = ReasonTurn(), rank = 20),
        )
        val tieOlderIdA = row(
            id = "a-tie",
            state = "working",
            updatedAt = "2026-12-01T09:00:00Z",
            stateSince = "2026-12-01T09:00:00Z",
            view = AgentView(phase = AgentPhase.Working, reason = ReasonTurn(), rank = 20),
        )
        val tieOlderIdB = row(
            id = "c-tie",
            state = "working",
            updatedAt = "2026-12-01T09:00:00Z",
            stateSince = "2026-12-01T09:00:00Z",
            view = AgentView(phase = AgentPhase.Working, reason = ReasonTurn(), rank = 20),
        )
        val result = buildAgentList(
            sessions = listOf(tieOlderIdB, tieOlderIdA, tieNewer, hubTop),
            machines = listOf(Machine("mac", "Mac", online = true)),
            settings = AgentListSettings(grouping = AgentGrouping.Machine, sort = AgentSort.State),
        )
        assertEquals(
            listOf("mac/b-low-rank", "mac/z-tie", "mac/a-tie", "mac/c-tie"),
            result.groups.single().rows.map { it.id },
        )

        // Updated sort ignores view.rank and orders by latest update only.
        val byUpdated = buildAgentList(
            sessions = listOf(tieOlderIdB, tieOlderIdA, tieNewer, hubTop),
            machines = listOf(Machine("mac", "Mac", online = true)),
            settings = AgentListSettings(grouping = AgentGrouping.Machine, sort = AgentSort.Updated),
        )
        assertEquals(
            listOf("mac/z-tie", "mac/a-tie", "mac/c-tie", "mac/b-low-rank"),
            byUpdated.groups.single().rows.map { it.id },
        )
    }

    @Test fun structuralSortUsesStableSpaceTabAndPaneOrderIgnoringRankAndUpdatedTime() {
        val pane2 = row(
            id = "p2",
            state = "needs_you",
            updatedAt = "2026-12-01T12:00:00Z",
            spaceId = "sp-a", spaceName = "Alpha", spaceIndex = 0,
            slotId = "tab-1", slotIndex = 0, paneIndex = 1,
            view = AgentView(phase = AgentPhase.NeedsYou, rank = 0),
        )
        val pane1 = row(
            id = "p1",
            state = "idle",
            updatedAt = "2026-12-01T07:00:00Z",
            spaceId = "sp-a", spaceName = "Alpha", spaceIndex = 0,
            slotId = "tab-1", slotIndex = 0, paneIndex = 0,
            view = AgentView(phase = AgentPhase.Idle, rank = 90),
        )
        val tab2 = row(
            id = "t2",
            state = "needs_you",
            updatedAt = "2026-12-01T12:30:00Z",
            spaceId = "sp-a", spaceName = "Alpha", spaceIndex = 0,
            slotId = "tab-2", slotIndex = 1, paneIndex = 0,
            view = AgentView(phase = AgentPhase.NeedsYou, rank = 0),
        )
        val spaceB = row(
            id = "b1",
            state = "needs_you",
            updatedAt = "2026-12-01T13:00:00Z",
            spaceId = "sp-b", spaceName = "Beta", spaceIndex = 1,
            slotId = "tab-1", slotIndex = 0, paneIndex = 0,
            view = AgentView(phase = AgentPhase.NeedsYou, rank = 0),
        )
        val loose = row(
            id = "loose",
            state = "needs_you",
            updatedAt = "2026-12-01T14:00:00Z",
            spaceId = null, spaceName = null,
            view = AgentView(phase = AgentPhase.NeedsYou, rank = 0),
        )
        val result = buildAgentList(
            sessions = listOf(loose, spaceB, tab2, pane2, pane1),
            machines = listOf(Machine("mac", "Mac", online = true)),
            settings = AgentListSettings(grouping = AgentGrouping.Machine, sort = AgentSort.Structural),
        )
        assertEquals(
            listOf("mac/p1", "mac/p2", "mac/t2", "mac/b1", "mac/loose"),
            result.groups.single().rows.map { it.id },
        )

        // Under By project (MachineSpace) with Structural sort, active spaces follow space_index rather than urgency/time.
        val activePane1 = pane1.copy(
            session = pane1.session.copy(
                state = "working",
                view = AgentView(phase = AgentPhase.Working, reason = ReasonTurn(), rank = 20),
            ),
        )
        val bySpace = buildAgentList(
            sessions = listOf(loose, spaceB, activePane1),
            machines = listOf(Machine("mac", "Mac", online = true)),
            settings = AgentListSettings(grouping = AgentGrouping.MachineSpace, sort = AgentSort.Structural),
        )
        assertEquals(listOf("mac/sp-a", "mac/sp-b", "mac/-"), bySpace.groups.map { it.id })
    }

    @Test fun hubSpaceOrderGovernsSpaceGroupingAndMachineProjectsWithOlderHubFallback() {
        val urgent = row(
            id = "u1",
            state = "needs_you",
            updatedAt = "2026-12-01T12:00:00Z",
            spaceId = "s-urgent",
            spaceName = "Urgent",
        )
        val working = row(
            id = "w1",
            state = "working",
            updatedAt = "2026-12-01T11:00:00Z",
            spaceId = "s-work",
            spaceName = "Work",
        )
        val loose = row(
            id = "l1",
            state = "working",
            updatedAt = "2026-12-01T10:00:00Z",
            spaceId = null,
            spaceName = null,
        )
        val unnamed = row(
            id = "x1",
            state = "working",
            updatedAt = "2026-12-01T09:00:00Z",
            spaceId = "s-extra",
            spaceName = "Extra",
        )
        val machines = listOf(Machine("mac", "Mac", online = true))
        val allRows = listOf(urgent, working, loose, unnamed)

        // Older hub (spaceOrder == null): local priority/updated order puts s-urgent first.
        val legacy = buildAgentList(
            sessions = allRows,
            machines = machines,
            settings = AgentListSettings(grouping = AgentGrouping.MachineSpace, sort = AgentSort.State, spaceOrder = null),
        )
        assertEquals(listOf("mac/s-urgent", "mac/s-work", "mac/-", "mac/s-extra"), legacy.groups.map { it.id })

        // Newer hub supplies explicit space_order (including "" for no-space and a duplicate entry):
        // named spaces go in hub order (first occurrence wins), unnamed space follows in local order.
        val hubOrder = listOf(
            SpaceOrderRef("mac", ""),
            SpaceOrderRef("mac", "s-work"),
            SpaceOrderRef("mac", "s-urgent"),
            SpaceOrderRef("mac", ""),
        )
        val synced = buildAgentList(
            sessions = allRows,
            machines = machines,
            settings = AgentListSettings(grouping = AgentGrouping.MachineSpace, sort = AgentSort.State, spaceOrder = hubOrder),
        )
        assertEquals(listOf("mac/-", "mac/s-work", "mac/s-urgent", "mac/s-extra"), synced.groups.map { it.id })

        // Pinned unmuted space still leads; muted busy space stays after unmuted busy spaces.
        val withPinsAndMutes = buildAgentList(
            sessions = allRows,
            machines = machines,
            pins = AgentPreferences(spaces = listOf("mac/Urgent")),
            mutes = AgentPreferences(spaces = listOf("mac/Work")),
            settings = AgentListSettings(grouping = AgentGrouping.MachineSpace, sort = AgentSort.State, spaceOrder = hubOrder),
        )
        assertEquals(listOf("mac/s-urgent", "mac/-", "mac/s-extra", "mac/s-work"), withPinsAndMutes.groups.map { it.id })

        // MachineProjects also consumes hub space_order directly.
        val projects = machineProjects(allRows, "mac", AgentPreferences(), AgentPreferences(), spaceOrder = hubOrder)
        assertEquals(listOf("mac/-", "mac/s-work", "mac/s-urgent", "mac/s-extra"), projects.busy.map { it.space.id })
    }

    @Test fun multiHubSpaceOrderKeepsEachHubsOrderWhileUnorderedHubUsesLocalRule() {
        val hub1A = row(id = "a", machine = "m1", state = "needs_you", updatedAt = "2026-12-01T12:00:00Z", spaceId = "a", spaceName = "A")
        val hub1B = row(id = "b", machine = "m1", state = "working", updatedAt = "2026-12-01T10:00:00Z", spaceId = "b", spaceName = "B")
        val hub2X = row(id = "x", machine = "m2~g2", state = "unread", updatedAt = "2026-12-01T11:00:00Z", spaceId = "x", spaceName = "X")
        val hub2Y = row(id = "y", machine = "m2~g2", state = "working", updatedAt = "2026-12-01T09:00:00Z", spaceId = "y", spaceName = "Y")
        val local = agentSpaces(listOf(hub1A, hub1B, hub2X, hub2Y), byProject = true)
        assertEquals(listOf("m1/a", "m2~g2/x", "m1/b", "m2~g2/y"), local.map { it.id })

        // Only hub1 (plain namespace) supplies space_order reversing b before a; hub2 (~g2) has none.
        val ordered = orderSpacesByHub(local, listOf(SpaceOrderRef("m1", "b"), SpaceOrderRef("m1", "a")))
        val hub1Order = ordered.filter { it.machineId == "m1" }.map { it.id }
        val hub2Order = ordered.filter { it.machineId == "m2~g2" }.map { it.id }
        assertEquals(listOf("m1/b", "m1/a"), hub1Order)
        assertEquals(listOf("m2~g2/x", "m2~g2/y"), hub2Order)
    }

    @Test fun machineProjectsAndAgentSpacesHonorHubSpaceOrderForWorkspaceKeyedSpaces() {
        // Paseo/other host session carries workspace_id without herdr space_id; locally less urgent than herdr space.
        val herdr = row(
            id = "h1",
            state = "needs_you",
            updatedAt = "2026-12-01T12:00:00Z",
            spaceId = "s-herdr",
            spaceName = "Herdr",
        )
        val paseo = row(
            id = "p1",
            state = "working",
            updatedAt = "2026-12-01T10:00:00Z",
            spaceId = null,
            spaceName = null,
            workspaceId = "ws-paseo",
        )
        val hubOrder = listOf(
            SpaceOrderRef("mac", "ws-paseo"),
            SpaceOrderRef("mac", "s-herdr"),
        )

        // byProject = false (used by machineProjects and AgentsViewModel.spaces): id is "mac/-" yet orderId must be "ws-paseo".
        val defaultSpaces = agentSpaces(listOf(herdr, paseo), byProject = false)
        assertEquals("s-herdr", defaultSpaces.first { it.id == "mac/s-herdr" }.orderId)
        assertEquals("ws-paseo", defaultSpaces.first { it.id == "mac/-" }.orderId)
        assertEquals(listOf("mac/-", "mac/s-herdr"), orderSpacesByHub(defaultSpaces, hubOrder).map { it.id })

        // machineProjects puts herdr first locally, and puts the workspace-keyed group first when hub space_order requests it.
        val localProjects = machineProjects(listOf(herdr, paseo), "mac", AgentPreferences(), AgentPreferences(), spaceOrder = null)
        assertEquals(listOf("mac/s-herdr", "mac/-"), localProjects.busy.map { it.space.id })
        val syncedProjects = machineProjects(listOf(herdr, paseo), "mac", AgentPreferences(), AgentPreferences(), spaceOrder = hubOrder)
        assertEquals(listOf("mac/-", "mac/s-herdr"), syncedProjects.busy.map { it.space.id })
        assertEquals("ws-paseo", syncedProjects.busy.first().space.orderId)

        // By-space list projection (byProject = true) also follows hub space_order for workspace-keyed spaces.
        val listSynced = buildAgentList(
            sessions = listOf(herdr, paseo),
            machines = listOf(Machine("mac", "Mac", online = true)),
            settings = AgentListSettings(grouping = AgentGrouping.MachineSpace, sort = AgentSort.State, spaceOrder = hubOrder),
        )
        assertEquals(listOf("mac/ws-paseo", "mac/s-herdr"), listSynced.groups.map { it.id })

        // Mixed outside-space bucket (a loose session without workspace_id sorted ahead of a workspace-keyed session)
        // still honors the workspace-keyed member's earliest hub rank in machineProjects.
        val loose = row(
            id = "l1",
            state = "working",
            updatedAt = "2026-12-01T09:00:00Z",
            spaceId = null,
            spaceName = null,
            workspaceId = null,
            slotIndex = 0,
        )
        val paseoLaterSlot = row(
            id = "p2",
            state = "working",
            updatedAt = "2026-12-01T10:00:00Z",
            spaceId = null,
            spaceName = null,
            workspaceId = "ws-paseo",
            slotIndex = 1,
        )
        val mixedProjects = machineProjects(listOf(herdr, loose, paseoLaterSlot), "mac", AgentPreferences(), AgentPreferences(), spaceOrder = hubOrder)
        assertEquals(listOf("mac/-", "mac/s-herdr"), mixedProjects.busy.map { it.space.id })

        // Purely loose session (no space_id and no workspace_id) has empty orderId and matches SpaceOrderRef(machine, "").
        val looseOnly = agentSpaces(listOf(loose), byProject = false).single()
        assertEquals("", looseOnly.orderId)
    }
}
