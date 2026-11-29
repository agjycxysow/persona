package persona.android.ui

import persona.core.contracts.Interaction
import persona.core.contracts.Session
import persona.core.contracts.Todo
import persona.core.contracts.withAgentViews
import persona.core.contracts.api.CurrentAssistant
import persona.core.contracts.api.ManagerRoster
import persona.core.contracts.api.waiting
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
 * What the shell counts beside the pages (docs/assistant/managers.md "Clients"): the current assistant's alone (the tab
 * badges, the sidebar's to-dos), and what waits at each assistant for the switcher's badges and the dot on the
 * sidebar's button. [sessions] are every manager's, [mutes] the phone's muted sessions and spaces.
 */
internal class ShellCounts(
    private val current: CurrentAssistant,
    private val sessions: List<Session>,
    private val mutes: AgentPreferences,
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
     * The Agents tab's badge (#3580): the current assistant's agents waiting for the user, each session once however many
     * cards it has, and each card on no session. Directory-hidden, quiet and muted sessions are left out
     * (spec/fixtures/needs-you). [requests] are its cards outside its own conversations.
     */
    fun agentsWaiting(requests: List<Interaction>): Int = agentRows(requests).size

    /** The rows [agentsWaiting] counts, oldest first: what the blank page's Needs you lists on Glass (#4339 C17). */
    fun agentRows(requests: List<Interaction>): List<NeedsYouRow> {
        val viewed = viewed(requests)
        val waiting = needsYouWaiting(directoryVisibleSessions(viewed).filter { current.ownsOn(it.machineId, it.manager) })
        return needsYouBadgeRows(needsYouRows(needsYouCards(requests, byKey), waiting), viewed.associateBy { it.key }, mutes)
    }

    /** The current assistant's open to-dos, quiet ones left out: the sidebar's count beside To-dos. */
    fun todos(todos: List<Todo>): Int = todos.count { !it.isDone && !it.quiet && current.owns(it.manager) }

    /** What waits at each assistant ([waiting]): the switcher's badges. */
    fun waiting(roster: ManagerRoster?, pending: List<Interaction>): Map<String, Int> {
        val visiblePending = pending.filter(::directoryVisible)
        // A paged window may not hold the parent yet: its children's cards still count as one session there.
        val missing = visiblePending.filter { !it.foldedUnder.isNullOrBlank() && it.homeKey !in byKey }.distinctBy { it.homeKey }
            .map { Session(it.machineId, it.homeKey.sessionId, state = "needs_you", manager = it.manager ?: byKey[it.sessionKey]?.manager) }
        return roster?.waiting(visiblePending.map { it.copy(sessionId = it.homeKey.sessionId) },
            foldedSessions(directoryVisibleSessions(viewed(pending)) + missing), current.group, ::countsCard, ::countsSession).orEmpty()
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
