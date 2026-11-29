package persona.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import persona.core.contracts.api.ChannelBinding
import persona.core.contracts.api.ChannelCatalogView
import persona.core.contracts.api.ChannelConfig
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionChannelDelete
import persona.core.contracts.api.ExecutionChannelMutation
import persona.core.contracts.api.ExecutionChannelRollback
import persona.core.contracts.api.ExecutionConfig
import persona.core.designsystem.failureReasonText
import persona.core.domain.models.ChannelDraftProblem
import persona.core.domain.models.ExecutionRules

internal enum class ExecutionChannelBusyAction {
    Save,
    Delete,
    Rollback,
}

internal data class ExecutionChannelsState(
    val loading: Boolean = false,
    val channelsUnsupported: Boolean = false,
    val catalogUnsupported: Boolean = false,
    val view: ChannelCatalogView? = null,
    val catalog: ExecutionCatalog? = null,
    val channelsError: ResText? = null,
    val catalogError: ResText? = null,
    val busyAction: ExecutionChannelBusyAction? = null,
    val actionError: ResText? = null,
    val conflict: Boolean = false,
) {
    val busy: Boolean get() = busyAction != null
    val availableRuntimes: List<String>
        get() = catalog?.runtimes?.map { it.runtime }?.takeIf { it.isNotEmpty() } ?: DEFAULT_RUNTIMES

    companion object {
        val DEFAULT_RUNTIMES: List<String> = listOf("claude", "codex", "agy")
    }
}

internal sealed interface ExecutionChannelSaveOutcome {
    data class Saved(val channelName: String) : ExecutionChannelSaveOutcome
    data object Conflict : ExecutionChannelSaveOutcome
    data class ValidationFailed(val problem: ChannelDraftProblem) : ExecutionChannelSaveOutcome
    data class Failed(val error: ResText) : ExecutionChannelSaveOutcome
}

/**
 * State controller for Settings › Models › Channels and Engines (`ExecutionChannelsScreen` & `RuntimesCard`).
 * Handles 404 (older hubs) cleanly and guards channel writes with catalog revision concurrency (409).
 */
internal class ExecutionChannelsModel(private val api: ExecutionConfig) {
    private val mutable = MutableStateFlow(ExecutionChannelsState())
    val state = mutable.asStateFlow()

    suspend fun load() {
        if (state.value.loading) return
        mutable.update { it.copy(loading = true) }
        try {
            coroutineScope {
                launch { loadChannelsOnly() }
                launch { loadCatalogOnly() }
            }
        } finally {
            mutable.update { it.copy(loading = false) }
        }
    }

    suspend fun loadChannelsOnly() {
        try {
            val view = api.channels()
            if (view == null) {
                mutable.update { it.copy(view = null, channelsUnsupported = true, channelsError = null) }
            } else {
                mutable.update { it.copy(view = view, channelsUnsupported = false, channelsError = null) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutable.update {
                it.copy(channelsError = ResText.of(R.string.settings_src_read_failed, failureReasonText(error)))
            }
        }
    }

    suspend fun loadCatalogOnly() {
        try {
            val catalog = api.catalog()
            if (catalog == null) {
                mutable.update { it.copy(catalog = null, catalogUnsupported = true, catalogError = null) }
            } else {
                mutable.update { it.copy(catalog = catalog, catalogUnsupported = false, catalogError = null) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutable.update {
                it.copy(catalogError = ResText.of(R.string.settings_src_read_failed, failureReasonText(error)))
            }
        }
    }

    suspend fun save(config: ChannelConfig, revision: Long? = state.value.view?.revision): ExecutionChannelSaveOutcome {
        if (state.value.busy) return ExecutionChannelSaveOutcome.Failed(ResText.of(R.string.settings_src_not_saved, ""))
        val normalized = config.copy(name = config.name.trim(), baseUrl = config.baseUrl.trim())
        val problem = ExecutionRules.validateChannelDraft(normalized)
        if (problem != null) {
            return ExecutionChannelSaveOutcome.ValidationFailed(problem)
        }
        mutable.update { it.copy(busyAction = ExecutionChannelBusyAction.Save, actionError = null, conflict = false) }
        return try {
            when (api.saveChannel(normalized, revision)) {
                is ExecutionChannelMutation.Saved -> {
                    loadChannelsOnly()
                    loadCatalogOnly()
                    ExecutionChannelSaveOutcome.Saved(normalized.name)
                }
                ExecutionChannelMutation.Conflict -> {
                    mutable.update {
                        it.copy(conflict = true, actionError = ResText.of(R.string.settings_execution_conflict))
                    }
                    loadChannelsOnly()
                    ExecutionChannelSaveOutcome.Conflict
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val message = ResText.of(R.string.settings_src_not_saved, failureReasonText(error))
            mutable.update { it.copy(actionError = message) }
            ExecutionChannelSaveOutcome.Failed(message)
        } finally {
            mutable.update { it.copy(busyAction = null) }
        }
    }

    suspend fun delete(name: String): Boolean {
        if (state.value.busy) return false
        val rev = state.value.view?.revision
        mutable.update { it.copy(busyAction = ExecutionChannelBusyAction.Delete, actionError = null, conflict = false) }
        return try {
            when (api.deleteChannel(name, rev)) {
                is ExecutionChannelDelete.Deleted -> {
                    loadChannelsOnly()
                    loadCatalogOnly()
                    true
                }
                ExecutionChannelDelete.Conflict -> {
                    mutable.update {
                        it.copy(conflict = true, actionError = ResText.of(R.string.settings_execution_conflict))
                    }
                    loadChannelsOnly()
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutable.update {
                it.copy(actionError = ResText.of(R.string.settings_src_not_saved, failureReasonText(error)))
            }
            false
        } finally {
            mutable.update { it.copy(busyAction = null) }
        }
    }

    suspend fun rollback(revision: Long? = null): Boolean {
        if (state.value.busy) return false
        mutable.update { it.copy(busyAction = ExecutionChannelBusyAction.Rollback, actionError = null, conflict = false) }
        return try {
            when (api.rollbackChannels(revision)) {
                is ExecutionChannelRollback.RolledBack -> {
                    loadChannelsOnly()
                    loadCatalogOnly()
                    true
                }
                ExecutionChannelRollback.Conflict -> {
                    mutable.update {
                        it.copy(conflict = true, actionError = ResText.of(R.string.settings_execution_conflict))
                    }
                    loadChannelsOnly()
                    false
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutable.update {
                it.copy(actionError = ResText.of(R.string.settings_src_not_saved, failureReasonText(error)))
            }
            false
        } finally {
            mutable.update { it.copy(busyAction = null) }
        }
    }

    fun clearErrors() {
        mutable.update { it.copy(actionError = null, conflict = false) }
    }
}

internal fun emptyExecutionChannel(defaultRuntime: String = "claude"): ChannelConfig = ChannelConfig(
    name = "",
    baseUrl = "",
    endpoints = listOf("anthropic_messages"),
    bindings = listOf(ChannelBinding(runtime = defaultRuntime, alias = "")),
    share = "all",
)

internal fun channelDraftFromExisting(channel: ChannelConfig): ChannelConfig = channel.copy(
    apiKey = "",
    apiKeyReference = "",
    headers = "",
    bindings = channel.bindings.ifEmpty { listOf(ChannelBinding(runtime = "claude", alias = "")) },
    share = channel.share?.takeIf(String::isNotBlank) ?: "all",
)

internal fun ChannelDraftProblem.messageRes(): Int = when (this) {
    ChannelDraftProblem.InvalidName -> R.string.settings_execution_err_name
    ChannelDraftProblem.MissingBaseUrl -> R.string.settings_execution_err_base_url
    ChannelDraftProblem.MissingEndpoints -> R.string.settings_execution_err_endpoints
    ChannelDraftProblem.InvalidBindings -> R.string.settings_execution_err_bindings
}

/** [ModelConfiguration.namingOwner] for execution channels and runtime catalog. */
internal fun ExecutionConfig.namingOwner(owner: String, default: String?): ExecutionConfig =
    if (default == null || owner.isBlank() || owner == default) this else forManager(owner)

/** One-shot handoff when "Edit in Channels" is tapped on a read-only provider alias. */
internal object ExecutionChannelNavigation {
    private var pending: String? = null
    fun requestOpen(channel: String) {
        pending = channel.trim().takeIf(String::isNotEmpty)
    }
    fun take(): String? = pending.also { pending = null }
}
