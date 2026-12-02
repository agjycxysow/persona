package persona.core.hub

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import persona.core.contracts.api.NavigationFetchResult
import persona.core.contracts.api.NavigationPreferencesApi
import persona.core.contracts.api.NavigationSaveResult
import persona.core.contracts.api.NavigationWire
import persona.core.contracts.api.RequestManager
import persona.core.contracts.api.SidebarPrefs

/**
 * Hub HTTP transport for `GET`/`PUT /api/v1/navigation` (default manager, docs/protocol/protocol.md "Navigation").
 * Older hubs without the route (404/405) return [NavigationFetchResult.Unsupported] / [NavigationSaveResult.Unsupported],
 * and read-only devices (403) return [NavigationSaveResult.ReadOnly] without breaking the session.
 */
class HttpNavigationApi(
    private val connection: OkHttpHubConnection,
    private val isCurrent: () -> Boolean = { true },
) : NavigationPreferencesApi {

    override suspend fun readNavigation(): NavigationFetchResult = withContext(RequestManager("")) {
        if (!isCurrent()) throw CancellationException("Pairing changed")
        try {
            val raw = connection.request(PATH, "GET").use { response ->
                if (!isCurrent()) throw CancellationException("Pairing changed")
                response.body?.string().orEmpty()
            }
            NavigationFetchResult.Loaded(NavigationWire.decodePagesResponse(raw))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: HubFailure) {
            if (failure.status == 404 || failure.status == 405) NavigationFetchResult.Unsupported
            else throw failure
        }
    }

    override suspend fun putSidebarPages(pages: SidebarPrefs): NavigationSaveResult = withContext(RequestManager("")) {
        if (!isCurrent()) throw CancellationException("Pairing changed")
        val payload = NavigationWire.encodePagesUpdate(pages)
        try {
            val raw = connection.request(PATH, "PUT", payload.toRequestBody(JsonMediaType)).use { response ->
                if (!isCurrent()) throw CancellationException("Pairing changed")
                response.body?.string().orEmpty()
            }
            NavigationSaveResult.Saved(NavigationWire.decodePagesResponse(raw) ?: pages)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: HubFailure) {
            when {
                failure.status == 404 || failure.status == 405 -> NavigationSaveResult.Unsupported
                failure.status == 403 || failure.code == "forbidden" -> NavigationSaveResult.ReadOnly
                else -> throw failure
            }
        }
    }

    private companion object {
        const val PATH = "/api/v1/navigation"
        val JsonMediaType = "application/json".toMediaType()
    }
}
