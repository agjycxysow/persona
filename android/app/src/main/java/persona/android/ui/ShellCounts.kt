package persona.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import persona.core.contracts.CountsViewFeature
import persona.core.contracts.GroupKeys
import persona.core.contracts.Interaction
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.Todo
import persona.core.contracts.withAgentViews
import persona.core.contracts.api.CountsViewStore
import persona.core.contracts.api.CurrentAssistant
import persona.core.contracts.api.ManagerRoster
import persona.core.contracts.api.waiting
import persona.core.domain.counts.KeptCountsViews
import persona.core.domain.counts.agentsNeedsYouCount
import persona.core.domain.counts.personaCardsCount
import persona.core.domain.counts.todosNeedsYouCount
import persona.core.domain.inbox.InboxInteraction
import persona.core.domain.sort.AgentPreferences
import persona.core.domain.sort.NeedsYouRow
import persona.core.domain.sort.directoryVisibleSessions
import persona.core.domain.sort.foldedSessions
import persona.core.domain.sort.isDirectoryVisible
import persona.core.domain.sort.needsYouBadgeRows
import persona.core.domain.sort.needsYouCards
import persona.core.domain.sort.needsYouRows
import persona.core.domain.sort.needsYouWaiting
import persona.core.inbox.InboxRecord

/**
 * Inputs for resolving server-authoritative `counts_view` counts inside [ShellCounts]
 * (docs/protocol/counts.md, web `web/src/lib/counts-view.ts`).
 */
internal data class CanonicalCountsContext(
    val hubKey: String,
    val views: KeptCountsViews,
    val features: Set<String>,
    val roster: ManagerRoster?,
    /**
     * True when only one hub group is paired. When multiple hub groups are paired, merged Agents and Persona tab
     * badges span every group so they fall back to the merged local calculation rather than dropping other hubs,
     * while selected-hub To-dos and switcher badges remain canonical.
     */
    val singleHubScope: Boolean = true,
)

/**
 * Observes the selected hub's canonical `counts_view` store, reconciles it with roster changes, and builds
 * [ShellCounts] without adding compose-budget lines/effects to `PersonaShell`.
 */
@Composable
internal fun shellCounts(
    current: CurrentAssistant,
    sessions: List<Session>,
    mutes: AgentPreferences,
    countsViews: CountsViewStore?,
    hubFeatures: Set<String>,
    roster: ManagerRoster?,
    singleHubScope: Boolean,
): ShellCounts {
    val kept by (countsViews?.views ?: remember { MutableStateFlow(emptyMap()) }).collectAsStateWithLifecycle()
    LaunchedEffect(countsViews, roster, hubFeatures) {
        countsViews?.syncRoster(roster, hubFeatures)
    }
    val canonical = remember(countsViews?.hubKey, kept, hubFeatures, roster, singleHubScope) {
        countsViews?.hubKey?.let { hubKey ->
            CanonicalCountsContext(hubKey, kept, hubFeatures, roster, singleHubScope)
        }
    }
    return remember(current, sessions, mutes, canonical) { ShellCounts(current, sessions, mutes, canonical) }
}

/**
 * What the shell counts beside the pages (docs/assistant/managers.md "Clients"): the current assistant's alone (the tab
 * badges, the sidebar's to-dos), and what waits at each assistant for the switcher's badges and the dot on the
 * sidebar's button. [sessions] are every manager's, [mutes] the phone's muted sessions and spaces.
 *
 * When [canonical] provides a complete server-authoritative `counts_view` for a surface's scope, the canonical number
 * is preferred; otherwise the existing local calculation serves as a lossless fallback.
 */
internal class ShellCounts(
    private val current: CurrentAssistant,
    private val sessions: List<Session>,
    private val mutes: AgentPreferences,
    private val canonical: CanonicalCountsContext? = null,
) {
    private val byKey = sessions.associateBy { it.key }

    /**
     * [sessions] with the manager's view on every row (#15397): core:data already resolved an older manager's rows, so
     * this only fills a row that reached here without one, from [cards] and [mutes] as that manager would.
     */
    private fun viewed(cards: List<Interaction>): List<Session> = withAgentViews(sessions, cards) {
        mutes.mutes(it.key.path, it.spaceName?.let { space -> "${it.machineId}/$space" })
    }

    /** A card is its own manager's, else its session's (an older hub stamps neither: the default's). */
    fun owned(request: Interaction): Boolean =
        current.ownsOn(request.machineId, request.manager ?: byKey[request.sessionKey]?.manager)

    fun directoryVisible(request: Interaction): Boolean = request.isDirectoryVisible(byKey)

    /** A badge counts cards from visible, unmuted sessions outside quiet tasks (#1731). */
    fun countsCard(request: Interaction): Boolean {
        val session = byKey[request.homeKey]
        return directoryVisible(request) && session?.quiet != true &&
            !mutes.mutes(request.homeKey.path, session?.spaceName?.let { "${request.machineId}/$it" })
    }

    /** A session the switcher's badges count: visible, unmuted and outside a quiet task. */
    fun countsSession(session: Session): Boolean =
        !session.hiddenByDirectory && !session.quiet && !mutes.mutes(session.key.path, session.spaceName?.let { "${session.machineId}/$it" })

    /**
     * The Agents tab's badge (#3580): prefers server-authoritative `agents_needs_you` when available for the current
     * assistant, falling back to [agentRows].size.
     */
    fun agentsWaiting(requests: List<Interaction>): Int = agentsBadgeCount(agentRows(requests).size)

    /** Resolves the Agents badge count using a precomputed [fallback] count when canonical `agents_needs_you` is absent. */
    fun agentsBadgeCount(fallback: Int): Int =
        canonical?.takeIf { it.singleHubScope }?.let {
            agentsNeedsYouCount(it.views, it.hubKey, it.features, it.roster, current.id)
        } ?: fallback

    /** The rows [agentsWaiting] counts, oldest first: what the blank page's Needs you lists on Glass (#4339 C17). */
    fun agentRows(requests: List<Interaction>): List<NeedsYouRow> {
        val viewed = viewed(requests)
        val waiting = needsYouWaiting(directoryVisibleSessions(viewed).filter { current.ownsOn(it.machineId, it.manager) })
        return needsYouBadgeRows(needsYouRows(needsYouCards(requests, byKey), waiting), viewed.associateBy { it.key }, mutes)
    }

    /**
     * The current assistant's To-dos Needs you badge: prefers server-authoritative `todos_needs_you` when available,
     * falling back to open non-quiet to-dos.
     */
    fun todos(todos: List<Todo>): Int =
        canonical?.let {
            todosNeedsYouCount(it.views, it.hubKey, it.features, it.roster, current.id)
        } ?: todos.count { !it.isDone && !it.quiet && current.owns(it.manager) }

    /**
     * The Persona tab's badge: prefers server-authoritative `persona_cards` when available for the current assistant,
     * falling back to local [assistantRequests].size.
     */
    fun personaCards(assistantRequests: List<Interaction>): Int =
        canonical?.takeIf { it.singleHubScope }?.let {
            personaCardsCount(it.views, it.hubKey, it.features, it.roster, current.id)
        } ?: assistantRequests.size

    /**
     * What waits at each assistant ([waiting]): the switcher's badges.
     *
     * For each installed manager that has a canonical `agents_needs_you` view, combines that canonical number with
     * local waiting Persona conversations (each conversation counted once, matching Web `manager-attention.ts`) and
     * the roster's `inbox_needs_you`; managers without a usable view fall back independently to the local rule.
     */
    fun waiting(roster: ManagerRoster?, pending: List<Interaction>): Map<String, Int> {
        val visiblePending = pending.filter(::directoryVisible)
        // A paged window may not hold the parent yet: its children's cards still count as one session there.
        val missing = visiblePending.filter { !it.foldedUnder.isNullOrBlank() && it.homeKey !in byKey }.distinctBy { it.homeKey }
            .map { Session(it.machineId, it.homeKey.sessionId, state = "needs_you", manager = it.manager ?: byKey[it.sessionKey]?.manager) }
        val local = roster?.waiting(visiblePending.map { it.copy(sessionId = it.homeKey.sessionId) },
            foldedSessions(directoryVisibleSessions(viewed(pending)) + missing), current.group, ::countsCard, ::countsSession).orEmpty()
        val ctx = canonical ?: return local
        if (roster == null || CountsViewFeature !in ctx.features) return local
        val personaByManager by lazy { personaConversationWaiting(roster, visiblePending) }
        val result = LinkedHashMap<String, Int>()
        for (manager in roster.installed) {
            val canonicalAgents = agentsNeedsYouCount(ctx.views, ctx.hubKey, ctx.features, roster, manager.id)
            val total = if (canonicalAgents != null) {
                canonicalAgents + (personaByManager[manager.id] ?: 0) + (manager.inboxNeedsYou ?: 0).coerceAtLeast(0)
            } else {
                local[manager.id] ?: 0
            }
            if (total > 0) result[manager.id] = total
        }
        return result
    }

    /**
     * Persona conversations with at least one visible, unmuted, owner-actionable pending card, counted once per
     * conversation per manager (matching Web `personaConversationCards` in `web/src/lib/manager-attention.ts`).
     * Ordinary Agents and sessionless cards are already in canonical `agents_needs_you` and are excluded here.
     */
    private fun personaConversationWaiting(roster: ManagerRoster, visiblePending: List<Interaction>): Map<String, Int> {
        val personaSessions = sessions.filter {
            it.assistant && GroupKeys.namespaceOf(it.machineId) == current.group && countsSession(it)
        }.associateBy { it.key }
        if (personaSessions.isEmpty()) return emptyMap()
        val waiting = HashSet<Pair<String, SessionKey>>()
        for (card in visiblePending) {
            if (card.isDisplayMirror || card.isSupervisorHeld) continue
            if (card.sessionId.isEmpty() || GroupKeys.namespaceOf(card.machineId) != current.group) continue
            if (!countsCard(card)) continue
            val session = personaSessions[card.homeKey] ?: continue
            waiting += roster.shownUnder(card.manager ?: session.manager) to session.key
        }
        val tally = HashMap<String, Int>()
        waiting.forEach { (manager, _) -> tally.merge(manager, 1, Int::plus) }
        return tally
    }

    /** The dot on the sidebar's button: something waits at another assistant than the current one. */
    fun othersWaiting(roster: ManagerRoster?, pending: List<Interaction>): Boolean = current.othersWaiting(waiting(roster, pending))

    companion object {
        /** The current assistant's inbox items (no stamp: the default's), what the sidebar's Inbox count and "Needs you now" read. */
        fun records(current: CurrentAssistant, records: List<InboxRecord>): List<InboxRecord> = records.filter { current.owns(it.manager) }

        /** The current assistant's agents' cards as the inbox lists them. */
        fun interactions(current: CurrentAssistant, interactions: List<InboxInteraction>): List<InboxInteraction> =
            interactions.filter { current.ownsOn(it.machineId, it.manager) }
    }
}
