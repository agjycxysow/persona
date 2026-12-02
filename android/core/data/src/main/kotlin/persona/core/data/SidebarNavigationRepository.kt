package persona.core.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import persona.core.contracts.Hello
import persona.core.contracts.NavigationEvent
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.NavigationFetchResult
import persona.core.contracts.api.NavigationPreferencesApi
import persona.core.contracts.api.NavigationSaveResult
import persona.core.contracts.api.NavigationSyncStatus
import persona.core.contracts.api.SidebarNavigationState
import persona.core.contracts.api.SidebarNavigationStore
import persona.core.contracts.api.SidebarPrefs
import java.util.concurrent.atomic.AtomicLong

@Serializable
private data class CachedSidebarNavigation(
    val prefs: SidebarPrefs = SidebarPrefs.Empty,
    val pendingUpload: Boolean = false,
)

/**
 * Hub-backed and locally cached sidebar navigation preferences (`GET`/`PUT /api/v1/navigation` + live `navigation`
 * WebSocket events). Restores cached preferences immediately for offline/cold-start rendering, degrades gracefully on
 * older hubs (404/405 -> local-only) and read-only devices (403 -> clear read-only notice; reverts to hub state when
 * an authoritative hub record exists, or preserves local cached prefs when the hub has no record yet).
 */
class SidebarNavigationRepository(
    private val api: NavigationPreferencesApi?,
    private val connection: HubConnection?,
    scope: CoroutineScope,
    private val snapshots: ListSnapshotStore? = null,
    initialPrefs: SidebarPrefs = SidebarPrefs.Empty,
) : SidebarNavigationStore {
    private val mutableState = MutableStateFlow(
        SidebarNavigationState(
            prefs = initialPrefs,
            syncStatus = if (api == null) NavigationSyncStatus.LocalOnly else NavigationSyncStatus.Unknown,
        ),
    )
    override val state: StateFlow<SidebarNavigationState> = mutableState.asStateFlow()

    private val lock = Mutex()
    private val editSeq = AtomicLong(0L)
    private var authoritativeRemote: SidebarPrefs? = null
    private var pendingUpload: Boolean = false

    private val restored = scope.async {
        val cached = snapshots.restore<CachedSidebarNavigation>(SNAPSHOT_KEY) ?: return@async
        pendingUpload = cached.pendingUpload
        if (editSeq.get() == 0L) {
            mutableState.update { it.copy(prefs = cached.prefs) }
        }
    }

    init {
        if (api != null) {
            scope.launch { quietly { refresh() } }
        }
        connection?.let { conn ->
            scope.launch {
                conn.events.collect { event ->
                    when (event) {
                        is Hello -> if (event.resumed != true && api != null) quietly { refresh() }
                        is NavigationEvent -> event.pages?.let { pages ->
                            quietly { adoptPush(pages) }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    override suspend fun refresh() = lock.withLock {
        restored.await()
        val remoteApi = api ?: run {
            mutableState.update { it.copy(syncStatus = NavigationSyncStatus.LocalOnly, errorMessage = null) }
            return@withLock
        }
        val seqAtStart = editSeq.get()
        val fetched = try {
            remoteApi.readNavigation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock
        }
        when (fetched) {
            NavigationFetchResult.Unsupported -> {
                authoritativeRemote = null
                pendingUpload = false
                saveCache(mutableState.value.prefs, pending = false)
                mutableState.update { it.copy(syncStatus = NavigationSyncStatus.LocalOnly, errorMessage = null) }
            }
            is NavigationFetchResult.Loaded -> {
                if (editSeq.get() != seqAtStart) return@withLock
                val remotePages = fetched.pages
                authoritativeRemote = remotePages
                if (pendingUpload) {
                    pushLocked(remoteApi, mutableState.value.prefs, seqAtStart)
                } else if (remotePages != null) {
                    if (editSeq.get() != seqAtStart) return@withLock
                    pendingUpload = false
                    saveCache(remotePages, pending = false)
                    if (editSeq.get() != seqAtStart) return@withLock
                    mutableState.update {
                        it.copy(prefs = remotePages, syncStatus = NavigationSyncStatus.Synced, errorMessage = null)
                    }
                } else if (mutableState.value.prefs.isChosen) {
                    // Hand over local preferences once when the hub has no stored record yet (matching Web).
                    // authoritativeRemote stays null so a 403 ReadOnly keeps the device's cached prefs intact.
                    pushLocked(remoteApi, mutableState.value.prefs, seqAtStart)
                } else {
                    mutableState.update {
                        it.copy(syncStatus = NavigationSyncStatus.Synced, errorMessage = null)
                    }
                }
            }
        }
    }

    override suspend fun update(prefs: SidebarPrefs): Boolean {
        val seq = editSeq.incrementAndGet()
        mutableState.update { it.copy(prefs = prefs, saving = true, errorMessage = null) }
        return lock.withLock {
            restored.await()
            val remoteApi = api
            if (remoteApi == null) {
                authoritativeRemote = null
                pendingUpload = false
                saveCache(prefs, pending = false)
                mutableState.update {
                    it.copy(
                        prefs = if (editSeq.get() == seq) prefs else it.prefs,
                        syncStatus = NavigationSyncStatus.LocalOnly,
                        saving = editSeq.get() != seq,
                        errorMessage = null,
                    )
                }
                return@withLock true
            }
            // If a newer edit is already queued behind us, persist locally and let the latest edit send.
            if (editSeq.get() != seq) {
                saveCache(mutableState.value.prefs, pending = true)
                return@withLock true
            }
            pushLocked(remoteApi, prefs, seq)
        }
    }

    override fun clearError() {
        mutableState.update { it.copy(errorMessage = null) }
    }

    private suspend fun adoptPush(remotePrefs: SidebarPrefs) = lock.withLock {
        restored.await()
        if (pendingUpload || mutableState.value.saving) return@withLock
        authoritativeRemote = remotePrefs
        saveCache(remotePrefs, pending = false)
        mutableState.update {
            it.copy(
                prefs = remotePrefs,
                syncStatus = if (it.syncStatus == NavigationSyncStatus.ReadOnly) {
                    NavigationSyncStatus.ReadOnly
                } else {
                    NavigationSyncStatus.Synced
                },
                errorMessage = null,
            )
        }
    }

    private suspend fun pushLocked(
        remoteApi: NavigationPreferencesApi,
        prefs: SidebarPrefs,
        seq: Long,
    ): Boolean {
        saveCache(prefs, pending = true)
        val result = try {
            remoteApi.putSidebarPages(prefs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            pendingUpload = true
            saveCache(prefs, pending = true)
            mutableState.update {
                it.copy(
                    prefs = if (editSeq.get() == seq) prefs else it.prefs,
                    syncStatus = NavigationSyncStatus.Error,
                    saving = editSeq.get() != seq,
                    errorMessage = failure.message,
                )
            }
            return false
        }
        return when (result) {
            is NavigationSaveResult.Saved -> {
                val settled = result.pages ?: prefs
                authoritativeRemote = settled
                pendingUpload = false
                saveCache(settled, pending = false)
                mutableState.update {
                    it.copy(
                        prefs = if (editSeq.get() == seq) settled else it.prefs,
                        syncStatus = NavigationSyncStatus.Synced,
                        saving = editSeq.get() != seq,
                        errorMessage = null,
                    )
                }
                true
            }
            NavigationSaveResult.Unsupported -> {
                authoritativeRemote = null
                pendingUpload = false
                saveCache(prefs, pending = false)
                mutableState.update {
                    it.copy(
                        prefs = if (editSeq.get() == seq) prefs else it.prefs,
                        syncStatus = NavigationSyncStatus.LocalOnly,
                        saving = editSeq.get() != seq,
                        errorMessage = null,
                    )
                }
                true
            }
            NavigationSaveResult.ReadOnly -> {
                pendingUpload = false
                val authoritative = authoritativeRemote
                if (authoritative != null) {
                    saveCache(authoritative, pending = false)
                    mutableState.update {
                        it.copy(
                            prefs = authoritative,
                            syncStatus = NavigationSyncStatus.ReadOnly,
                            saving = false,
                            errorMessage = null,
                        )
                    }
                } else {
                    saveCache(prefs, pending = false)
                    mutableState.update {
                        it.copy(
                            prefs = if (editSeq.get() == seq) prefs else it.prefs,
                            syncStatus = NavigationSyncStatus.ReadOnly,
                            saving = editSeq.get() != seq,
                            errorMessage = null,
                        )
                    }
                }
                false
            }
        }
    }

    private suspend fun saveCache(prefs: SidebarPrefs, pending: Boolean) {
        snapshots.save(SNAPSHOT_KEY, CachedSidebarNavigation(prefs = prefs, pendingUpload = pending))
    }

    private companion object {
        const val SNAPSHOT_KEY = "sidebar-navigation"
    }
}
