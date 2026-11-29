package persona.feature.settings

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionConfig
import persona.core.contracts.api.RuntimeCapability
import persona.core.designsystem.GroupPosition
import persona.core.designsystem.JGroupItem
import persona.core.designsystem.JIconButton
import persona.core.designsystem.JListPage
import persona.core.designsystem.JLoading
import persona.core.designsystem.JNotice
import persona.core.designsystem.JRow
import persona.core.designsystem.JSectionHeader
import persona.core.designsystem.JTag
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Status
import persona.core.designsystem.Tokens
import persona.core.designsystem.Tone
import persona.core.designsystem.rowPadding
import persona.core.designsystem.icons.PersonaIcons
import persona.core.domain.models.ExecutionRules

/**
 * Settings › Models › Engines (aligned with Web's `RuntimesCard.tsx`):
 * displays the hub's declared runtimes, what wire protocols and thinking efforts each speaks,
 * which dimensions switch without a restart, and which computers have it online or offline.
 */
@Composable
internal fun RuntimesPage(
    execution: ExecutionConfig?,
    onBack: () -> Unit,
    owner: String = "",
) {
    if (execution == null) {
        JListPage(title = stringResource(R.string.settings_execution_runtimes_title), onBack = onBack) {
            item("demo") { JNotice(stringResource(R.string.settings_src_model_demo)) }
        }
        return
    }
    val model = remember(execution) { ExecutionChannelsModel(execution) }
    val state by model.state.collectAsState()
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    LaunchedEffect(model) { model.loadCatalogOnly() }

    val refreshing = state.loading && state.catalog != null
    fun refresh() {
        scope.launch { model.loadCatalogOnly() }
    }
    JListPage(
        title = stringResource(R.string.settings_execution_runtimes_title),
        onBack = onBack,
        refreshing = refreshing,
        onRefresh = ::refresh,
        actions = {
            JIconButton(PersonaIcons.retry, stringResource(R.string.settings_src_refresh), ::refresh, enabled = !state.loading)
        },
    ) {
        if (owner.isNotBlank()) {
            item("manager") { ModelConfigurationOwner(owner) }
        }
        runtimesCardSection(
            res = res,
            catalog = state.catalog,
            loading = state.loading,
            unsupported = state.catalogUnsupported,
            error = state.catalogError,
            onRetry = ::refresh,
        )
    }
}

/**
 * Reusable Engines card section rendered inside [RuntimesPage] or embedded in a Settings list.
 * Hidden cleanly on older hubs when [unsupported] is true.
 */
internal fun LazyListScope.runtimesCardSection(
    res: Resources,
    catalog: ExecutionCatalog?,
    loading: Boolean,
    unsupported: Boolean,
    error: ResText?,
    onRetry: () -> Unit,
) {
    if (unsupported) return
    item("runtimes-header") {
        JSectionHeader(
            title = stringResource(R.string.settings_execution_runtimes_title),
            count = catalog?.runtimes?.size,
        )
    }
    when {
        catalog == null && error != null -> item("runtimes-error") {
            JNotice(
                error.text(),
                Modifier.padding(top = Tokens.Space.s),
                status = Status.NeedsYou,
                actionLabel = stringResource(R.string.settings_src_retry),
                onAction = onRetry,
            )
        }
        catalog == null && loading -> item("runtimes-loading") { JLoading() }
        catalog != null && catalog.runtimes.isEmpty() -> item("runtimes-empty") {
            SettingsCaption(
                stringResource(R.string.settings_execution_runtimes_empty),
                Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.s),
            )
        }
        catalog != null -> {
            itemsIndexed(catalog.runtimes, key = { _, item -> "runtime-${item.runtime}" }) { index, runtime ->
                JGroupItem(GroupPosition.of(index, catalog.runtimes.size)) {
                    RuntimeCapabilityRow(runtime = runtime, catalog = catalog, res = res)
                }
            }
        }
    }
    item("runtimes-footer") {
        SettingsCaption(
            stringResource(R.string.settings_execution_runtimes_footer),
            Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.s),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RuntimeCapabilityRow(
    runtime: RuntimeCapability,
    catalog: ExecutionCatalog,
    res: Resources,
    modifier: Modifier = Modifier,
) {
    val palette = PersonaTheme.palette
    val ready = remember(catalog, runtime.runtime) { ExecutionRules.runtimeReadiness(catalog, runtime.runtime) }
    val readyTone = when {
        ready.online.isNotEmpty() -> Tone.Positive
        ready.total > 0 -> Tone.Caution
        else -> Tone.Neutral
    }
    val readyText = if (ready.total > 0) {
        stringResource(R.string.settings_execution_runtime_ready, ready.online.size, ready.total)
    } else {
        stringResource(R.string.settings_execution_runtime_nowhere)
    }
    JRow(modifier = modifier.testTag("runtime-row-${runtime.runtime}"), chevron = false) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            ) {
                Text(
                    text = ExecutionRules.runtimeLabel(runtime.runtime),
                    style = PersonaTheme.type.callout,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = runtime.runtime,
                    modifier = Modifier.weight(1f),
                    style = PersonaTheme.type.code,
                    color = palette.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                JTag(text = readyText, tone = readyTone)
            }
            if (runtime.protocols.isNotEmpty()) {
                val protocols = runtime.protocols.joinToString(", ", transform = ExecutionRules::protocolLabel)
                Text(
                    text = stringResource(R.string.settings_execution_runtime_protocols, protocols),
                    style = PersonaTheme.type.caption,
                    color = palette.ink2,
                )
            }
            if (runtime.efforts.isNotEmpty()) {
                val efforts = runtime.efforts.joinToString(", ") { effortLabel(res, it) }
                Text(
                    text = stringResource(R.string.settings_execution_runtime_efforts, efforts),
                    style = PersonaTheme.type.caption,
                    color = palette.ink3,
                )
            }
            if (runtime.liveSwitch.isNotEmpty()) {
                val dims = runtime.liveSwitch.joinToString(", ") { liveDimensionLabel(res, it) }
                Text(
                    text = stringResource(R.string.settings_execution_runtime_live_switch, dims),
                    style = PersonaTheme.type.caption,
                    color = palette.ink3,
                )
            }
            if (ready.total > 0) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                ) {
                    (ready.online + ready.offline).forEach { machine ->
                        val label = machine.name?.takeIf(String::isNotBlank) ?: machine.machine
                        val text = if (machine.online) {
                            label
                        } else {
                            stringResource(R.string.settings_execution_machine_offline, label)
                        }
                        JTag(text = text, tone = if (machine.online) Tone.Neutral else Tone.Caution)
                    }
                }
            }
        }
    }
}

internal fun effortLabel(res: Resources, level: String): String = when (level) {
    "low" -> res.getString(R.string.settings_pedit_effort_low)
    "medium" -> res.getString(R.string.settings_pedit_effort_medium)
    "high" -> res.getString(R.string.settings_pedit_effort_high)
    "xhigh" -> res.getString(R.string.settings_pedit_effort_xhigh)
    "max" -> res.getString(R.string.settings_pedit_effort_max)
    else -> level
}

private fun liveDimensionLabel(res: Resources, dim: String): String = when (dim) {
    "model" -> res.getString(R.string.settings_execution_model)
    "effort" -> res.getString(R.string.settings_execution_effort)
    "channel" -> res.getString(R.string.settings_execution_channel)
    else -> dim
}
