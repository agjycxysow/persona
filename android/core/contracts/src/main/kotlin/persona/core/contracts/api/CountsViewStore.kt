package persona.core.contracts.api

import kotlinx.coroutines.flow.StateFlow
import persona.core.contracts.generated.CountsView

/**
 * Per-hub / per-manager canonical counts views (docs/protocol/counts.md, spec/fixtures/counts/views.json).
 * Views are keyed by hub scope key -> manager id -> latest accepted generated [CountsView].
 */
interface CountsViewStore {
    /** Hub key indexing this store's active hub group inside [views]. */
    val hubKey: String

    /** Latest accepted canonical counts views keyed by hub key -> manager id -> [CountsView]. */
    val views: StateFlow<Map<String, Map<String, CountsView>>>

    /** Drops kept views for managers removed from [roster] or online managers without `counts_view`. */
    fun syncRoster(roster: ManagerRoster?, features: Set<String>)

    /** Clears all kept views for [hub] (for sign-out / unpair isolation). */
    fun clearHub(hub: String = hubKey)
}
