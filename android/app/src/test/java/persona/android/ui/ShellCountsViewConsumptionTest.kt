package persona.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.CountsViewFeature
import persona.core.contracts.Interaction
import persona.core.contracts.Session
import persona.core.contracts.Todo
import persona.core.contracts.api.AssistantManagerChoice
import persona.core.contracts.api.CurrentAssistant
import persona.core.contracts.api.HubManager
import persona.core.contracts.api.ManagerRoster
import persona.core.contracts.generated.CountsEpoch
import persona.core.contracts.generated.CountsView
import persona.core.contracts.generated.CountsViewCount
import persona.core.contracts.generated.CountsViewCounts
import persona.core.contracts.generated.CountsViewTotals
import persona.core.domain.counts.KeptCountsViews
import persona.core.domain.sort.AgentPreferences

/**
 * Verifies canonical `counts_view` consumption across Android shell badges (Agents, To-dos, Persona, switcher, and
 * avatar waiting dot), matching `web/src/lib/counts-view-consumption.test.tsx` plus legacy-hub and multi-hub fallbacks.
 */
class ShellCountsViewConsumptionTest {
    private val hub = "hub-a/gen-1"
    private val roster = ManagerRoster(
        managers = listOf(
            HubManager("assistant", "Personal", online = true, isDefault = true, builtin = true, inboxNeedsYou = 1, countsView = true),
            HubManager("m-two", "Studio", online = true, inboxNeedsYou = 2, countsView = true),
        ),
        defaultId = "assistant",
    )

    private fun current(manager: String?, r: ManagerRoster? = roster) =
        CurrentAssistant(r, AssistantManagerChoice.Choice(hubId = "hub-a", manager = manager, defaultId = r?.defaultManagerId ?: "assistant"))

    private fun view(
        agents: Int? = null,
        todos: Int? = null,
        persona: Int? = null,
        rev: Int = 1,
        epoch: String = "run",
    ) = CountsView(
        epoch = CountsEpoch(epoch),
        rev = rev,
        asOf = 1_795_593_605_000L,
        build = "1.0.0",
        counts = CountsViewCounts(
            agentsNeedsYou = agents?.let { CountsViewCount(n = it, more = it.takeIf { n -> n > 0 }) },
            todosNeedsYou = todos?.let { CountsViewCount(n = it, more = it.takeIf { n -> n > 0 }) },
            personaCards = persona?.let { CountsViewCount(n = it, more = it.takeIf { n -> n > 0 }) },
        ),
        totals = CountsViewTotals(
            agentsNeedsYou = agents,
            todosNeedsYou = todos,
            personaCards = persona,
        ),
    )

    private val localSessions = listOf(
        Session("mac", "one", state = "needs_you", manager = "assistant"),
        Session("mac", "two", state = "needs_you", manager = "m-two"),
    )
    private val localTodos = listOf(
        Todo(id = "t1", title = "A", manager = "assistant"),
        Todo(id = "t2", title = "B", manager = "assistant"),
        Todo(id = "t3", title = "C", manager = "m-two"),
    )

    @Test fun prefersServerCountsAcrossSingleAndMultiAssistantSwitching() {
        val views: KeptCountsViews = mapOf(
            hub to mapOf(
                "assistant" to view(agents = 7, todos = 5, persona = 2),
                "m-two" to view(agents = 3, todos = 0, persona = 4),
            ),
        )
        val ctx = CanonicalCountsContext(hub, views, setOf(CountsViewFeature), roster)

        val onDefault = ShellCounts(current(null), localSessions, AgentPreferences(), ctx)
        assertEquals(7, onDefault.agentsWaiting(emptyList()))
        assertEquals(7, onDefault.agentsBadgeCount(fallback = 1))
        assertEquals(5, onDefault.todos(localTodos))
        assertEquals(2, onDefault.personaCards(emptyList()))
        assertEquals(mapOf("assistant" to 8, "m-two" to 5), onDefault.waiting(roster, emptyList()))
        assertTrue(onDefault.othersWaiting(roster, emptyList()))

        val onSecond = ShellCounts(current("m-two"), localSessions, AgentPreferences(), ctx)
        assertEquals(3, onSecond.agentsWaiting(emptyList()))
        // Explicit server 0 overrides non-zero local fallback (known 0, never unknown).
        assertEquals(0, onSecond.todos(localTodos))
        assertEquals(4, onSecond.personaCards(emptyList()))
        assertEquals(mapOf("assistant" to 8, "m-two" to 5), onSecond.waiting(roster, emptyList()))
        assertTrue(onSecond.othersWaiting(roster, emptyList()))
    }

    @Test fun keepsPersonaConversationCardInSwitcherAndWaitingDotWithoutDoubleCountingAgents() {
        val noInboxTwo = roster.copy(managers = roster.managers.map { if (it.id == "m-two") it.copy(inboxNeedsYou = 0) else it })
        val views: KeptCountsViews = mapOf(
            hub to mapOf(
                "assistant" to view(agents = 7),
                "m-two" to view(agents = 0),
            ),
        )
        val chatSession = Session("mac", "chat", state = "idle", assistant = true, manager = "m-two")
        val card = Interaction(id = "owner-question", machineId = "mac", sessionId = "chat", manager = "m-two")
        val ctx = CanonicalCountsContext(hub, views, setOf(CountsViewFeature), noInboxTwo)

        val onDefault = ShellCounts(current(null, noInboxTwo), listOf(chatSession), AgentPreferences(), ctx)
        assertEquals(mapOf("assistant" to 8, "m-two" to 1), onDefault.waiting(noInboxTwo, listOf(card)))
        assertTrue(onDefault.othersWaiting(noInboxTwo, listOf(card)))

        // Two cards on one Persona conversation count once, and a local ordinary Agent session is not added on top of
        // canonical agents_needs_you.
        val mixedViews: KeptCountsViews = mapOf(
            hub to mapOf(
                "assistant" to view(agents = 7),
                "m-two" to view(agents = 3),
            ),
        )
        val mixedSessions = localSessions + chatSession
        val twoPersonaCards = listOf(
            card,
            Interaction(id = "second-owner-question", machineId = "mac", sessionId = "chat", manager = "m-two"),
        )
        val mixed = ShellCounts(current(null), mixedSessions, AgentPreferences(), CanonicalCountsContext(hub, mixedViews, setOf(CountsViewFeature), roster))
        // m-two: 3 canonical Agents + 1 Persona conversation (2 cards count once) + 2 Inbox = 6.
        assertEquals(mapOf("assistant" to 8, "m-two" to 6), mixed.waiting(roster, twoPersonaCards))
    }

    @Test fun fallsBackCleanlyOnLegacyHubMissingFieldOrPartialManagerViews() {
        val views: KeptCountsViews = mapOf(
            hub to mapOf(
                // todos_needs_you omitted (manager has not counted to-dos yet), persona_cards omitted
                "assistant" to view(agents = 7, todos = null, persona = null),
                // m-two missing its view completely
            ),
        )
        val personaSession = Session("mac", "chat", state = "idle", assistant = true, manager = "assistant")
        val personaCard = Interaction(id = "p1", machineId = "mac", sessionId = "chat", manager = "assistant")

        // 1. Old hub without counts_view feature falls back identically to existing local calculations everywhere.
        val baseline = ShellCounts(current(null), localSessions + personaSession, AgentPreferences())
        val oldHub = CanonicalCountsContext(hub, views, emptySet(), roster)
        val onOldHub = ShellCounts(current(null), localSessions + personaSession, AgentPreferences(), oldHub)
        assertEquals(baseline.agentsWaiting(emptyList()), onOldHub.agentsWaiting(emptyList()))
        assertEquals(baseline.todos(localTodos), onOldHub.todos(localTodos))
        assertEquals(1, onOldHub.personaCards(listOf(personaCard)))
        assertEquals(baseline.waiting(roster, listOf(personaCard)), onOldHub.waiting(roster, listOf(personaCard)))

        // 2. Capable hub with partial view: assistant uses canonical agents_needs_you (7), falls back for omitted
        // todos_needs_you (local 2) and omitted persona_cards (local 1), while m-two falls back independently.
        val capable = CanonicalCountsContext(hub, views, setOf(CountsViewFeature), roster)
        val onDefault = ShellCounts(current(null), localSessions + personaSession, AgentPreferences(), capable)
        assertEquals(7, onDefault.agentsWaiting(emptyList()))
        assertEquals(2, onDefault.todos(localTodos))
        assertEquals(1, onDefault.personaCards(listOf(personaCard)))
        // Switcher: assistant = 7 canonical + 1 persona conv + 1 inbox = 9; m-two = local 1 agent + 2 inbox = 3.
        assertEquals(mapOf("assistant" to 9, "m-two" to 3), onDefault.waiting(roster, listOf(personaCard)))

        val onSecond = ShellCounts(current("m-two"), localSessions + personaSession, AgentPreferences(), capable)
        assertEquals(1, onSecond.agentsWaiting(emptyList()))
        assertEquals(1, onSecond.todos(localTodos))
    }

    @Test fun onlineManagerWithoutCountsViewFallsBackWhileOfflineManagerKeepsLastView() {
        val mixedRoster = ManagerRoster(
            managers = listOf(
                HubManager("assistant", "Personal", online = true, isDefault = true, inboxNeedsYou = 0, countsView = null),
                HubManager("m-offline", "Laptop", online = false, inboxNeedsYou = 0, countsView = null),
            ),
            defaultId = "assistant",
        )
        val views: KeptCountsViews = mapOf(
            hub to mapOf(
                "assistant" to view(agents = 9, todos = 8, persona = 7),
                "m-offline" to view(agents = 4, todos = 2, persona = 1),
            ),
        )
        val ctx = CanonicalCountsContext(hub, views, setOf(CountsViewFeature), mixedRoster)

        val mixedSessions = listOf(
            Session("mac", "one", state = "needs_you", manager = "assistant"),
            Session("mac", "off", state = "needs_you", manager = "m-offline"),
        )
        val mixedTodos = listOf(
            Todo(id = "t1", title = "A", manager = "assistant"),
            Todo(id = "t2", title = "B", manager = "assistant"),
            Todo(id = "t3", title = "C", manager = "m-offline"),
        )

        // Online assistant lacks counts_view -> falls back to local.
        val onOldAssistant = ShellCounts(current(null, mixedRoster), mixedSessions, AgentPreferences(), ctx)
        assertEquals(1, onOldAssistant.agentsWaiting(emptyList()))
        assertEquals(2, onOldAssistant.todos(mixedTodos))
        assertEquals(0, onOldAssistant.personaCards(emptyList()))

        // Offline m-offline keeps its last canonical view without flickering to 0.
        val onOffline = ShellCounts(current("m-offline", mixedRoster), mixedSessions, AgentPreferences(), ctx)
        assertEquals(4, onOffline.agentsWaiting(emptyList()))
        assertEquals(2, onOffline.todos(mixedTodos))
        assertEquals(1, onOffline.personaCards(emptyList()))
        assertEquals(mapOf("assistant" to 1, "m-offline" to 4), onOffline.waiting(mixedRoster, emptyList()))
    }

    @Test fun multiHubScopeKeepsSelectedHubTodosAndSwitcherCanonicalWhileFallingBackMergedTabBadges() {
        val views: KeptCountsViews = mapOf(
            hub to mapOf(
                "assistant" to view(agents = 7, todos = 5, persona = 2),
                "m-two" to view(agents = 3, todos = 1, persona = 0),
            ),
        )
        val multiHub = CanonicalCountsContext(hub, views, setOf(CountsViewFeature), roster, singleHubScope = false)
        val sessionsAcrossTwoHubs = listOf(
            Session("mac", "one", state = "needs_you", manager = "assistant"),
            Session("hub-b::box", "remote", state = "needs_you", manager = "assistant"),
        )
        val counts = ShellCounts(current(null), sessionsAcrossTwoHubs, AgentPreferences(), multiHub)
        // Merged Agents and Persona badges span all paired hubs -> fall back so secondary hub waits are never dropped.
        assertEquals(2, counts.agentsWaiting(emptyList()))
        assertEquals(0, counts.personaCards(emptyList()))
        // Selected-hub To-dos and switcher badges remain scoped to the selected hub -> stay canonical.
        assertEquals(5, counts.todos(localTodos))
        assertEquals(mapOf("assistant" to 8, "m-two" to 5), counts.waiting(roster, emptyList()))
    }
}
