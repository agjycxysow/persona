package persona.core.domain.tasks

import persona.core.contracts.AgentState
import persona.core.contracts.GroupKeys
import persona.core.contracts.Interaction
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.Todo

/**
 * Who owns a task run's pending cards (web `lib/todos.ts` `cardOwner` + `lib/supervisor-held.ts`, #17453):
 * - [User]: at least one pending card is not marked `delegating` (including escalated cards) — owner action takes priority.
 * - [Supervisor]: every pending card on the run is held by its supervisor (`delegating == true && kind != "question"`).
 * - [Assistant]: every pending card is `delegating`, with at least one delegating question (assistant triage, not supervisor-held).
 */
enum class CardOwner { User, Supervisor, Assistant }

/**
 * Pending authoritative cards indexed by both their origin run and folded home run (web `runCardIndex`).
 * Display mirrors (`mirror_of`) are skipped so aggregate surfaces count only authoritative requests.
 */
fun indexPendingCards(interactions: List<Interaction>): Map<SessionKey, List<Interaction>> {
    if (interactions.isEmpty()) return emptyMap()
    val runs = LinkedHashMap<SessionKey, MutableList<Interaction>>()
    fun add(key: SessionKey, ix: Interaction) {
        runs.getOrPut(key) { mutableListOf() }.add(ix)
    }
    for (ix in interactions) {
        if (ix.isDisplayMirror) continue
        val origin = GroupKeys.rawKey(ix.sessionKey)
        val home = GroupKeys.rawKey(ix.homeKey)
        add(origin, ix)
        if (home != origin) add(home, ix)
    }
    return runs
}

/** Owner of the pending cards on [key] (own or folded), or null when the run has no pending cards. */
fun cardOwner(key: SessionKey, pendingCards: Map<SessionKey, List<Interaction>>): CardOwner? {
    if (pendingCards.isEmpty()) return null
    val cards = pendingCards[GroupKeys.rawKey(key)]
    if (cards.isNullOrEmpty()) return null
    if (cards.any { !it.delegating }) return CardOwner.User
    return if (cards.all { it.isSupervisorHeld }) CardOwner.Supervisor else CardOwner.Assistant
}

/** A task agent's effective state given pending cards (web `todoAgentState`): pending card ownership leads stale session state. */
fun todoAgentState(key: SessionKey, session: Session?, pendingCards: Map<SessionKey, List<Interaction>>): AgentState =
    when (cardOwner(key, pendingCards)) {
        CardOwner.User -> AgentState.NeedsYou
        CardOwner.Supervisor -> AgentState.Working
        CardOwner.Assistant, null -> session?.agentState ?: AgentState.Offline
    }

/** Authoritative pending cards actionable by the owner (excludes display mirrors and supervisor-held cards). */
fun List<Interaction>.ownerPendingCards(): List<Interaction> =
    filterNot { it.isDisplayMirror || it.isSupervisorHeld }

/**
 * True when a Working task's pending cards are all held by its supervisor (web `todoSupervisorLabel`, #17453).
 * Any owner-actionable card, delegating question, wait, user check, or user-unblock hold takes priority.
 */
fun Todo.isSupervisorHandling(status: TriageStatus, pendingCards: Map<SessionKey, List<Interaction>>): Boolean {
    if (status != TriageStatus.Working || pendingCards.isEmpty() || wait != null ||
        waitsForOwner() || reviewState == "user_check" || hold?.unblock == HoldUnblock.User) {
        return false
    }
    return allPendingCardsSupervisorHeld(pendingCards)
}

/** [isSupervisorHandling] overload for [TaskState] surfaces (task card, detail sheet/page, board). */
fun Todo.isSupervisorHandling(state: TaskState, pendingCards: Map<SessionKey, List<Interaction>>): Boolean {
    if (state != TaskState.Working || pendingCards.isEmpty() || wait != null ||
        waitsForOwner() || reviewState == "user_check" || hold?.unblock == HoldUnblock.User) {
        return false
    }
    return allPendingCardsSupervisorHeld(pendingCards)
}

private fun Todo.allPendingCardsSupervisorHeld(pendingCards: Map<SessionKey, List<Interaction>>): Boolean {
    var held = false
    for (a in currentAgents) {
        if (!a.startError.isNullOrEmpty()) continue
        val owner = cardOwner(a.key, pendingCards) ?: continue
        if (owner != CardOwner.Supervisor) return false
        held = true
    }
    return held
}
