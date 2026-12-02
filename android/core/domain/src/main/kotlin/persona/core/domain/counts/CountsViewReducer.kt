package persona.core.domain.counts

import persona.core.contracts.CountsViewFeature
import persona.core.contracts.api.ManagerRoster
import persona.core.contracts.generated.CountsView
import persona.core.contracts.generated.CountsViewTotals

/** Kept canonical counts views keyed by hub key -> manager id -> [CountsView]. */
typealias KeptCountsViews = Map<String, Map<String, CountsView>>

/**
 * Transport and lifecycle events for kept counts views (docs/protocol/counts.md, spec/fixtures/counts/views.json).
 */
sealed interface CountsViewEvent {
    val hub: String

    data class Arrived(override val hub: String, val manager: String, val view: CountsView) : CountsViewEvent
    data class ArrivedEmpty(override val hub: String, val manager: String) : CountsViewEvent
    data class WentOffline(override val hub: String, val manager: String) : CountsViewEvent
    data class LeftRoster(override val hub: String, val manager: String) : CountsViewEvent
    data class Unavailable(override val hub: String, val manager: String) : CountsViewEvent
    data class Restarted(override val hub: String) : CountsViewEvent
    data class SignedOut(override val hub: String) : CountsViewEvent
    data class Unsupported(override val hub: String) : CountsViewEvent
}

/** Count ids carried by [CountsView.counts] and [CountsView.totals]. */
enum class CanonicalCountId {
    AgentsNeedsYou,
    TodosNeedsYou,
    PersonaCards,
}

/** Returns this view's canonical count for [id], or null when omitted by the manager build. */
fun CountsView.countOf(id: CanonicalCountId): Int? = when (id) {
    CanonicalCountId.AgentsNeedsYou -> counts.agentsNeedsYou?.n
    CanonicalCountId.TodosNeedsYou -> counts.todosNeedsYou?.n
    CanonicalCountId.PersonaCards -> counts.personaCards?.n
}?.takeIf { it >= 0 }

/**
 * Applies one transport or lifecycle event to [kept] (docs/protocol/counts.md, spec/fixtures/counts/views.json):
 * - Null views ([CountsViewEvent.ArrivedEmpty]), offline managers ([CountsViewEvent.WentOffline]), and hub restarts
 *   ([CountsViewEvent.Restarted]) retain the last kept view to prevent zero-flicker.
 * - A new epoch always replaces the kept view regardless of rev; within the same epoch only a strictly higher rev wins.
 * - Signing out or discovering a hub without `counts_view` drops every view of that hub; leaving the roster or an online
 *   manager losing `counts_view` drops only that manager's view.
 */
fun reduceCountsViews(kept: KeptCountsViews, event: CountsViewEvent): KeptCountsViews = when (event) {
    is CountsViewEvent.SignedOut,
    is CountsViewEvent.Unsupported,
    -> withoutHub(kept, event.hub)

    is CountsViewEvent.LeftRoster -> withoutManager(kept, event.hub, event.manager)
    is CountsViewEvent.Unavailable -> withoutManager(kept, event.hub, event.manager)

    is CountsViewEvent.ArrivedEmpty,
    is CountsViewEvent.WentOffline,
    is CountsViewEvent.Restarted,
    -> kept

    is CountsViewEvent.Arrived -> {
        if (event.manager.isBlank() || event.view.epoch.raw.isEmpty() || event.view.rev < 0) {
            kept
        } else {
            val hubViews = kept[event.hub]
            val previous = hubViews?.get(event.manager)
            if (previous != null && previous.epoch == event.view.epoch && previous.rev >= event.view.rev) {
                kept
            } else {
                val updatedHub = LinkedHashMap<String, CountsView>(hubViews.orEmpty()).apply {
                    put(event.manager, event.view)
                }
                LinkedHashMap<String, Map<String, CountsView>>(kept).apply {
                    put(event.hub, updatedHub)
                }
            }
        }
    }
}

/**
 * Reconciles kept views for [hub] against the latest manager [roster] (matching Web `syncCountsRoster`):
 * removes views for managers no longer installed in the roster and for online managers that lack `counts_view`.
 * Offline managers retain their kept views.
 */
fun reconcileCountsViewsWithRoster(
    kept: KeptCountsViews,
    hub: String,
    features: Set<String>,
    roster: ManagerRoster?,
): KeptCountsViews {
    if (roster == null) return kept
    val currentHub = kept[hub] ?: return kept
    val capable = CountsViewFeature in features
    var next = kept
    for (id in currentHub.keys.toList()) {
        val manager = roster.managers.firstOrNull { it.id == id && !it.isInstalling }
        next = when {
            manager == null -> reduceCountsViews(next, CountsViewEvent.LeftRoster(hub, id))
            capable && manager.online && manager.countsView != true ->
                reduceCountsViews(next, CountsViewEvent.Unavailable(hub, id))
            else -> next
        }
    }
    return next
}

/** Aggregate totals across all kept hubs and managers using generated [CountsViewTotals] (matches `views.json` `then.totals`). */
fun sumKeptCountsTotals(kept: KeptCountsViews): CountsViewTotals {
    var agents: Int? = null
    var todos: Int? = null
    var persona: Int? = null
    for (managers in kept.values) {
        for (view in managers.values) {
            view.counts.agentsNeedsYou?.n?.takeIf { it >= 0 }?.let { agents = (agents ?: 0) + it }
            view.counts.todosNeedsYou?.n?.takeIf { it >= 0 }?.let { todos = (todos ?: 0) + it }
            view.counts.personaCards?.n?.takeIf { it >= 0 }?.let { persona = (persona ?: 0) + it }
        }
    }
    return CountsViewTotals(
        agentsNeedsYou = agents,
        todosNeedsYou = todos,
        personaCards = persona,
    )
}

/**
 * Resolves the canonical server count [id] for one installed assistant ([managerId]), or summed across all installed
 * assistants when [managerId] is null. Returns null whenever the hub lacks `counts_view`, the roster is unknown, any
 * scoped online manager lacks `counts_view`, any scoped manager has no kept view, or its view omits [id] — so callers
 * fall back cleanly as one coherent number without mixing rules.
 */
fun canonicalCount(
    kept: KeptCountsViews,
    hub: String,
    features: Set<String>,
    roster: ManagerRoster?,
    id: CanonicalCountId,
    managerId: String? = null,
): Int? {
    if (CountsViewFeature !in features || roster == null) return null
    val installed = roster.installed
    val managers = if (managerId == null) installed else installed.filter { it.id == managerId }
    if (managers.isEmpty() || (managerId != null && managers.size != 1)) return null
    var total = 0
    for (manager in managers) {
        // Offline retains a kept view (D10, D13). An online manager without the capability is explicitly absent.
        if (manager.online && manager.countsView != true) return null
        val n = kept[hub]?.get(manager.id)?.countOf(id) ?: return null
        total += n
    }
    return total
}

fun agentsNeedsYouCount(
    kept: KeptCountsViews,
    hub: String,
    features: Set<String>,
    roster: ManagerRoster?,
    managerId: String? = null,
): Int? = canonicalCount(kept, hub, features, roster, CanonicalCountId.AgentsNeedsYou, managerId)

fun todosNeedsYouCount(
    kept: KeptCountsViews,
    hub: String,
    features: Set<String>,
    roster: ManagerRoster?,
    managerId: String? = null,
): Int? = canonicalCount(kept, hub, features, roster, CanonicalCountId.TodosNeedsYou, managerId)

fun personaCardsCount(
    kept: KeptCountsViews,
    hub: String,
    features: Set<String>,
    roster: ManagerRoster?,
    managerId: String? = null,
): Int? = canonicalCount(kept, hub, features, roster, CanonicalCountId.PersonaCards, managerId)

private fun withoutHub(kept: KeptCountsViews, hub: String): KeptCountsViews {
    if (hub !in kept) return kept
    return LinkedHashMap<String, Map<String, CountsView>>(kept).apply { remove(hub) }
}

private fun withoutManager(kept: KeptCountsViews, hub: String, manager: String): KeptCountsViews {
    val hubViews = kept[hub] ?: return kept
    if (manager !in hubViews) return kept
    val next = LinkedHashMap<String, Map<String, CountsView>>(kept)
    if (hubViews.size == 1) {
        next.remove(hub)
    } else {
        next[hub] = LinkedHashMap<String, CountsView>(hubViews).apply { remove(manager) }
    }
    return next
}
