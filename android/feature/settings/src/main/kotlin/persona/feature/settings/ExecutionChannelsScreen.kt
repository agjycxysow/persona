package persona.feature.settings

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import persona.core.contracts.Machine
import persona.core.contracts.api.ChannelBinding
import persona.core.contracts.api.ChannelConfig
import persona.core.contracts.api.ChannelRevision
import persona.core.contracts.api.ExecutionConfig
import persona.core.contracts.parseTime
import persona.core.designsystem.GroupPosition
import persona.core.designsystem.InlineTone
import persona.core.designsystem.JAction
import persona.core.designsystem.JActionSheet
import persona.core.designsystem.JButton
import persona.core.designsystem.JButtonKind
import persona.core.designsystem.JButtonSize
import persona.core.designsystem.JCheckbox
import persona.core.designsystem.JDialog
import persona.core.designsystem.JGroupItem
import persona.core.designsystem.JIconButton
import persona.core.designsystem.JInlineStatus
import persona.core.designsystem.JListPage
import persona.core.designsystem.JLoading
import persona.core.designsystem.JNotice
import persona.core.designsystem.JRow
import persona.core.designsystem.JSectionHeader
import persona.core.designsystem.JTag
import persona.core.designsystem.JTextButton
import persona.core.designsystem.JTextField
import persona.core.designsystem.LocalAppFeedback
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Status
import persona.core.designsystem.Tokens
import persona.core.designsystem.Tone
import persona.core.designsystem.rowPadding
import persona.core.designsystem.icons.PersonaIcons
import persona.core.domain.models.ExecutionRules

/**
 * Settings › Models › Channels (aligned with Web's `ExecutionChannelsCard.tsx`):
 * lists managed channels with write-only key/header indicators, engine bindings, computer scope,
 * create/edit/delete flows with revision concurrency (409 reload), and a 10-point rollback ledger.
 */
@Composable
internal fun ExecutionChannelsScreen(
    execution: ExecutionConfig?,
    machines: List<Machine>,
    onBack: () -> Unit,
    owner: String = "",
    initialChannel: String? = null,
    onInitialChannelConsumed: (() -> Unit)? = null,
) {
    if (execution == null) {
        JListPage(title = stringResource(R.string.settings_execution_channels_title), onBack = onBack) {
            item("demo") { JNotice(stringResource(R.string.settings_src_model_demo)) }
        }
        return
    }
    val model = remember(execution) { ExecutionChannelsModel(execution) }
    val state by model.state.collectAsState()
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    val feedback = LocalAppFeedback.current
    var editing by remember { mutableStateOf<ChannelEditorTarget?>(null) }
    var deleting by remember { mutableStateOf<ChannelConfig?>(null) }
    var consumedInitial by remember(initialChannel) { mutableStateOf(false) }

    LaunchedEffect(model) { model.load() }
    LaunchedEffect(state.view, initialChannel, consumedInitial) {
        val target = initialChannel?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        val loaded = state.view ?: return@LaunchedEffect
        if (consumedInitial) return@LaunchedEffect
        consumedInitial = true
        onInitialChannelConsumed?.invoke()
        loaded.channels.firstOrNull { it.name == target }?.let { channel ->
            model.clearErrors()
            editing = ChannelEditorTarget.Existing(channel)
        }
    }

    editing?.let { target ->
        ExecutionChannelEditorPage(
            existing = (target as? ChannelEditorTarget.Existing)?.channel,
            revision = state.view?.revision,
            runtimes = state.availableRuntimes,
            machines = machines,
            busy = state.busy,
            onBack = {
                editing = null
                model.clearErrors()
            },
            onSave = { draft, rev -> model.save(draft, rev) },
            onSaved = { channelName ->
                editing = null
                feedback?.notice(res.getString(R.string.settings_execution_channel_saved, channelName))
            },
        )
        return
    }

    val view = state.view
    val refreshing = state.loading && view != null
    fun refresh() {
        scope.launch { model.load() }
    }
    JListPage(
        title = stringResource(R.string.settings_execution_channels_title),
        onBack = onBack,
        refreshing = refreshing,
        onRefresh = ::refresh,
        actions = {
            if (view != null) {
                JIconButton(
                    PersonaIcons.add,
                    stringResource(R.string.settings_execution_channel_add),
                    {
                        model.clearErrors()
                        editing = ChannelEditorTarget.New
                    },
                    modifier = Modifier.testTag("channel-add"),
                    enabled = !state.busy,
                )
            }
            JIconButton(PersonaIcons.retry, stringResource(R.string.settings_src_refresh), ::refresh, enabled = !state.loading)
        },
    ) {
        if (owner.isNotBlank()) {
            item("manager") { ModelConfigurationOwner(owner) }
        }
        state.actionError?.let { error ->
            item("action-error") {
                JInlineStatus(error.text(), Modifier.padding(top = Tokens.Space.s), tone = InlineTone.Failed)
            }
        }
        when {
            state.channelsUnsupported -> item("unsupported") {
                JNotice(stringResource(R.string.settings_execution_channels_unsupported), Modifier.padding(top = Tokens.Space.m), status = Status.NeedsYou)
            }
            view == null && state.channelsError != null -> item("error") {
                JNotice(
                    state.channelsError!!.text(),
                    Modifier.padding(top = Tokens.Space.m),
                    status = Status.NeedsYou,
                    actionLabel = stringResource(R.string.settings_src_retry),
                    onAction = ::refresh,
                )
            }
            view == null -> item("loading") { JLoading() }
            else -> {
                channelsListSection(
                    channels = view.channels,
                    busy = state.busy,
                    res = res,
                    onEdit = { channel ->
                        model.clearErrors()
                        editing = ChannelEditorTarget.Existing(channel)
                    },
                    onDelete = { deleting = it },
                )
                if (view.rollbacks.isNotEmpty()) {
                    channelRollbacksSection(
                        rollbacks = view.rollbacks.take(10),
                        busy = state.busy,
                        res = res,
                        onUndoLast = {
                            scope.launch {
                                if (model.rollback(null)) {
                                    feedback?.notice(res.getString(R.string.settings_execution_rolled_back))
                                }
                            }
                        },
                        onRollbackTo = { revision ->
                            scope.launch {
                                if (model.rollback(revision)) {
                                    feedback?.notice(res.getString(R.string.settings_execution_rolled_back))
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    deleting?.let { channel ->
        JDialog(
            onDismiss = { deleting = null },
            title = stringResource(R.string.settings_execution_channel_delete_confirm),
            text = stringResource(R.string.settings_execution_channel_delete_body, channel.displayName?.takeIf(String::isNotBlank) ?: channel.name),
            destructive = true,
            confirm = stringResource(R.string.settings_execution_channel_delete_confirm) to {
                val targetName = channel.name
                deleting = null
                val _ = scope.launch {
                    if (model.delete(targetName)) {
                        feedback?.notice(res.getString(R.string.settings_execution_channel_deleted, targetName))
                    }
                }
            },
            confirmEnabled = !state.busy,
        )
    }
}

private sealed interface ChannelEditorTarget {
    data object New : ChannelEditorTarget
    data class Existing(val channel: ChannelConfig) : ChannelEditorTarget
}

private fun LazyListScope.channelsListSection(
    channels: List<ChannelConfig>,
    busy: Boolean,
    res: Resources,
    onEdit: (ChannelConfig) -> Unit,
    onDelete: (ChannelConfig) -> Unit,
) {
    item("channels-header") {
        JSectionHeader(stringResource(R.string.settings_execution_channels_title), count = channels.size)
    }
    if (channels.isEmpty()) {
        item("channels-empty") {
            SettingsCaption(
                stringResource(R.string.settings_execution_channels_empty),
                Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.s),
            )
        }
    } else {
        itemsIndexed(channels, key = { _, channel -> "channel-${channel.name}" }) { index, channel ->
            JGroupItem(GroupPosition.of(index, channels.size)) {
                ExecutionChannelRow(
                    channel = channel,
                    busy = busy,
                    res = res,
                    onEdit = { onEdit(channel) },
                    onDelete = { onDelete(channel) },
                )
            }
        }
    }
    item("channels-footer") {
        SettingsCaption(
            stringResource(R.string.settings_execution_channels_footer),
            Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.s),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExecutionChannelRow(
    channel: ChannelConfig,
    busy: Boolean,
    res: Resources,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = PersonaTheme.palette
    val title = channel.displayName?.takeIf(String::isNotBlank) ?: channel.name
    val scopeText = channelScopeLabel(res, channel)
    JRow(modifier = Modifier.testTag("channel-row-${channel.name}"), chevron = false) {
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
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    style = PersonaTheme.type.callout,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!channel.displayName.isNullOrBlank()) {
                    Text(
                        text = channel.name,
                        style = PersonaTheme.type.code,
                        color = palette.ink3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.weight(1f))
                JTag(
                    text = stringResource(if (channel.hasKey) R.string.settings_execution_key_saved else R.string.settings_execution_key_none),
                    tone = if (channel.hasKey) Tone.Positive else Tone.Neutral,
                )
                if (channel.hasHeaders) {
                    JTag(text = stringResource(R.string.settings_execution_headers_saved), tone = Tone.Neutral)
                }
            }
            if (channel.baseUrl.isNotBlank()) {
                Text(
                    text = channel.baseUrl,
                    style = PersonaTheme.type.code,
                    color = palette.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (channel.bindings.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                ) {
                    channel.bindings.forEach { binding ->
                        val chip = listOfNotNull(
                            ExecutionRules.runtimeLabel(binding.runtime).takeIf(String::isNotBlank),
                            binding.alias.takeIf(String::isNotBlank),
                        ).joinToString(" · ")
                        if (chip.isNotEmpty()) JTag(text = chip, tone = Tone.Neutral)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            ) {
                Text(
                    text = scopeText,
                    modifier = Modifier.weight(1f),
                    style = PersonaTheme.type.caption,
                    color = palette.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                JButton(
                    text = stringResource(R.string.settings_execution_channel_delete),
                    onClick = onDelete,
                    modifier = Modifier.testTag("channel-delete-${channel.name}"),
                    kind = JButtonKind.Quiet,
                    size = JButtonSize.Small,
                    enabled = !busy,
                )
                JButton(
                    text = stringResource(R.string.settings_execution_channel_edit),
                    onClick = onEdit,
                    modifier = Modifier.testTag("channel-edit-${channel.name}"),
                    kind = JButtonKind.Secondary,
                    size = JButtonSize.Small,
                    enabled = !busy,
                )
            }
        }
    }
}

private fun LazyListScope.channelRollbacksSection(
    rollbacks: List<ChannelRevision>,
    busy: Boolean,
    res: Resources,
    onUndoLast: () -> Unit,
    onRollbackTo: (Long) -> Unit,
) {
    item("history-header") {
        JSectionHeader(
            title = pluralStringResource(R.plurals.settings_execution_history_title, rollbacks.size, rollbacks.size),
            trailing = stringResource(R.string.settings_execution_undo_last),
            onClick = if (busy) null else onUndoLast,
        )
    }
    itemsIndexed(rollbacks, key = { _, point -> "rollback-${point.revision}" }) { index, point ->
        val actionLabel = rollbackActionText(res, point)
        val whenText = parseTime(point.at)?.let { agoText(res, it) } ?: point.at
        JGroupItem(GroupPosition.of(index, rollbacks.size)) {
            JRow(
                title = actionLabel,
                subtitle = stringResource(R.string.settings_execution_point_meta, point.revision, whenText),
                modifier = Modifier.testTag("channel-rollback-${point.revision}"),
                chevron = false,
                trailing = {
                    JButton(
                        text = stringResource(R.string.settings_execution_rollback),
                        onClick = { onRollbackTo(point.revision) },
                        kind = JButtonKind.Secondary,
                        size = JButtonSize.Small,
                        enabled = !busy,
                    )
                },
            )
        }
    }
    item("history-footer") {
        SettingsCaption(
            stringResource(R.string.settings_execution_history_footer),
            Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.s),
        )
    }
}

@Composable
internal fun ExecutionChannelEditorPage(
    existing: ChannelConfig?,
    revision: Long?,
    runtimes: List<String>,
    machines: List<Machine>,
    busy: Boolean,
    onBack: () -> Unit,
    onSave: suspend (ChannelConfig, Long?) -> ExecutionChannelSaveOutcome,
    onSaved: (String) -> Unit,
) {
    val isNew = existing == null
    var draft by remember(existing) {
        mutableStateOf(
            if (existing != null) channelDraftFromExisting(existing)
            else emptyExecutionChannel(runtimes.firstOrNull() ?: "claude"),
        )
    }
    var problem by remember(existing) { mutableStateOf<ResText?>(null) }
    var conflict by remember(existing) { mutableStateOf(false) }
    var authSheet by remember { mutableStateOf(false) }
    var scopeSheet by remember { mutableStateOf(false) }
    var runtimePickerIndex by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val res = LocalResources.current

    fun submit() {
        scope.launch {
            problem = null
            conflict = false
            when (val outcome = onSave(draft, revision)) {
                is ExecutionChannelSaveOutcome.Saved -> onSaved(outcome.channelName)
                ExecutionChannelSaveOutcome.Conflict -> {
                    conflict = true
                    problem = ResText.of(R.string.settings_execution_conflict)
                }
                is ExecutionChannelSaveOutcome.ValidationFailed -> {
                    problem = ResText.of(outcome.problem.messageRes())
                }
                is ExecutionChannelSaveOutcome.Failed -> {
                    problem = outcome.error
                }
            }
        }
    }

    val title = if (existing != null) {
        stringResource(R.string.settings_execution_channel_edit_title, existing.displayName?.takeIf(String::isNotBlank) ?: existing.name)
    } else {
        stringResource(R.string.settings_execution_channel_new_title)
    }

    JListPage(
        title = title,
        onBack = onBack,
        actions = {
            JTextButton(
                text = stringResource(R.string.settings_execution_channel_save),
                onClick = ::submit,
                modifier = Modifier.testTag("channel-save"),
                enabled = !busy && !conflict,
            )
        },
    ) {
        item("live-note") {
            SettingsCaption(
                stringResource(R.string.settings_execution_channels_live_note),
                Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.xs),
            )
        }
        problem?.let { err ->
            item("problem") {
                JNotice(
                    err.text(),
                    Modifier.padding(top = Tokens.Space.s).testTag("channel-editor-error"),
                    status = Status.NeedsYou,
                    actionLabel = if (conflict) stringResource(R.string.settings_execution_conflict_reload) else null,
                    onAction = if (conflict) onBack else null,
                )
            }
        }
        channelBasicsFields(
            draft = draft,
            existing = existing,
            isNew = isNew,
            busy = busy,
            res = res,
            onDraft = { draft = it },
            onPickAuth = { authSheet = true },
        )
        channelEndpointsFields(
            endpoints = draft.endpoints,
            busy = busy,
            onToggle = { protocol, checked ->
                val next = if (checked) (draft.endpoints + protocol).distinct() else draft.endpoints.filterNot { it == protocol }
                draft = draft.copy(endpoints = next)
            },
        )
        channelBindingsFields(
            bindings = draft.bindings,
            busy = busy,
            onUpdate = { index, updated ->
                draft = draft.copy(bindings = draft.bindings.mapIndexed { i, b -> if (i == index) updated else b })
            },
            onPickRuntime = { runtimePickerIndex = it },
            onRemove = { index ->
                if (draft.bindings.size > 1) {
                    draft = draft.copy(bindings = draft.bindings.filterIndexed { i, _ -> i != index })
                }
            },
            onAdd = {
                draft = draft.copy(bindings = draft.bindings + ChannelBinding(runtime = runtimes.firstOrNull() ?: "claude", alias = ""))
            },
        )
        channelScopeFields(
            draft = draft,
            machines = machines,
            busy = busy,
            res = res,
            onPickScope = { scopeSheet = true },
            onToggleMachine = { machineId, checked ->
                val next = if (checked) (draft.scopeMachines + machineId).distinct() else draft.scopeMachines.filterNot { it == machineId }
                draft = draft.copy(scopeMachines = next)
            },
        )
    }

    if (authSheet) {
        JActionSheet(
            actions = listOf(
                JAction(stringResource(R.string.settings_execution_automatic), checked = draft.auth.isNullOrBlank()) {
                    draft = draft.copy(auth = null)
                },
                JAction(stringResource(R.string.settings_execution_auth_x_api_key), checked = draft.auth == "x-api-key") {
                    draft = draft.copy(auth = "x-api-key")
                },
                JAction(stringResource(R.string.settings_execution_auth_bearer), checked = draft.auth == "bearer") {
                    draft = draft.copy(auth = "bearer")
                },
            ),
            onDismiss = { authSheet = false },
            title = stringResource(R.string.settings_execution_channel_auth),
        )
    }
    if (scopeSheet) {
        val currentShare = draft.share?.takeIf(String::isNotBlank) ?: "all"
        JActionSheet(
            actions = listOf(
                JAction(stringResource(R.string.settings_execution_scope_all), checked = currentShare == "all") {
                    draft = draft.copy(share = "all")
                },
                JAction(stringResource(R.string.settings_execution_scope_pick), checked = currentShare == "selected") {
                    draft = draft.copy(share = "selected")
                },
                JAction(stringResource(R.string.settings_execution_scope_none), checked = currentShare == "none") {
                    draft = draft.copy(share = "none")
                },
            ),
            onDismiss = { scopeSheet = false },
            title = stringResource(R.string.settings_execution_channel_scope),
        )
    }
    runtimePickerIndex?.let { index ->
        val current = draft.bindings.getOrNull(index)?.runtime.orEmpty()
        val choices = (listOf(current) + runtimes).filter(String::isNotBlank).distinct()
        JActionSheet(
            actions = choices.map { runtime ->
                JAction(ExecutionRules.runtimeLabel(runtime), checked = runtime == current) {
                    draft = draft.copy(
                        bindings = draft.bindings.mapIndexed { i, b -> if (i == index) b.copy(runtime = runtime) else b },
                    )
                }
            },
            onDismiss = { runtimePickerIndex = null },
            title = stringResource(R.string.settings_execution_runtime),
        )
    }
}

private fun LazyListScope.channelBasicsFields(
    draft: ChannelConfig,
    existing: ChannelConfig?,
    isNew: Boolean,
    busy: Boolean,
    res: Resources,
    onDraft: (ChannelConfig) -> Unit,
    onPickAuth: () -> Unit,
) {
    item("field-name") {
        JTextField(
            value = draft.name,
            onValueChange = { onDraft(draft.copy(name = it)) },
            modifier = Modifier.fillMaxWidth().padding(top = Tokens.Space.s).testTag("channel-name"),
            label = stringResource(R.string.settings_execution_channel_name),
            singleLine = true,
            enabled = isNew && !busy,
            monospace = true,
        )
    }
    item("field-display") {
        JTextField(
            value = draft.displayName.orEmpty(),
            onValueChange = { onDraft(draft.copy(displayName = it)) },
            modifier = Modifier.fillMaxWidth().padding(top = Tokens.Space.s).testTag("channel-display"),
            label = stringResource(R.string.settings_execution_channel_display_name),
            singleLine = true,
            enabled = !busy,
        )
    }
    item("field-base-url") {
        JTextField(
            value = draft.baseUrl,
            onValueChange = { onDraft(draft.copy(baseUrl = it)) },
            modifier = Modifier.fillMaxWidth().padding(top = Tokens.Space.s).testTag("channel-base-url"),
            label = stringResource(R.string.settings_execution_channel_base_url),
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            monospace = true,
        )
    }
    item("field-key") {
        JTextField(
            value = draft.apiKey.orEmpty(),
            onValueChange = { onDraft(draft.copy(apiKey = it)) },
            modifier = Modifier.fillMaxWidth().padding(top = Tokens.Space.s).testTag("channel-key"),
            label = stringResource(R.string.settings_execution_channel_key),
            placeholder = if (existing?.hasKey == true) stringResource(R.string.settings_execution_secret_kept) else null,
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation(),
            autofill = false,
            monospace = true,
        )
    }
    item("field-headers") {
        JTextField(
            value = draft.headers.orEmpty(),
            onValueChange = { onDraft(draft.copy(headers = it)) },
            modifier = Modifier.fillMaxWidth().padding(top = Tokens.Space.s).testTag("channel-headers"),
            label = stringResource(R.string.settings_execution_channel_headers),
            placeholder = stringResource(
                if (existing?.hasHeaders == true) R.string.settings_execution_secret_kept else R.string.settings_execution_headers_placeholder,
            ),
            minLines = 2,
            maxLines = 4,
            enabled = !busy,
            autofill = false,
            monospace = true,
        )
    }
    item("field-auth") {
        JGroupItem(GroupPosition.Single, Modifier.padding(top = Tokens.Space.m)) {
            JRow(
                title = stringResource(R.string.settings_execution_channel_auth),
                value = authOptionLabel(res, draft.auth),
                enabled = !busy,
                onClick = onPickAuth,
            )
        }
    }
    item("field-proxy") {
        JTextField(
            value = draft.proxy.orEmpty(),
            onValueChange = { onDraft(draft.copy(proxy = it)) },
            modifier = Modifier.fillMaxWidth().padding(top = Tokens.Space.s),
            label = stringResource(R.string.settings_execution_channel_proxy),
            singleLine = true,
            enabled = !busy,
            monospace = true,
        )
    }
}

private fun LazyListScope.channelEndpointsFields(
    endpoints: List<String>,
    busy: Boolean,
    onToggle: (String, Boolean) -> Unit,
) {
    item("endpoints-header") {
        JSectionHeader(stringResource(R.string.settings_execution_channel_endpoints))
    }
    itemsIndexed(ExecutionRules.CHANNEL_PROTOCOLS, key = { _, protocol -> "endpoint-$protocol" }) { index, protocol ->
        val checked = protocol in endpoints
        JGroupItem(GroupPosition.of(index, ExecutionRules.CHANNEL_PROTOCOLS.size)) {
            JRow(
                title = ExecutionRules.protocolLabel(protocol),
                modifier = Modifier.testTag("channel-endpoint-$protocol"),
                chevron = false,
                enabled = !busy,
                onClick = { onToggle(protocol, !checked) },
                trailing = { JCheckbox(checked, null, enabled = !busy) },
            )
        }
    }
}

private fun LazyListScope.channelBindingsFields(
    bindings: List<ChannelBinding>,
    busy: Boolean,
    onUpdate: (Int, ChannelBinding) -> Unit,
    onPickRuntime: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onAdd: () -> Unit,
) {
    item("bindings-header") {
        JSectionHeader(stringResource(R.string.settings_execution_channel_bindings), count = bindings.size)
    }
    itemsIndexed(bindings, key = { index, _ -> "binding-$index" }) { index, binding ->
        JGroupItem(GroupPosition.of(index, bindings.size)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = rowPadding, vertical = Tokens.Space.s),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            ) {
                JRow(
                    title = stringResource(R.string.settings_execution_runtime),
                    value = ExecutionRules.runtimeLabel(binding.runtime),
                    enabled = !busy,
                    onClick = { onPickRuntime(index) },
                )
                JTextField(
                    value = binding.alias,
                    onValueChange = { onUpdate(index, binding.copy(alias = it)) },
                    modifier = Modifier.fillMaxWidth().testTag("binding-alias-$index"),
                    label = stringResource(R.string.settings_execution_binding_alias),
                    singleLine = true,
                    enabled = !busy,
                    monospace = true,
                )
                JTextField(
                    value = binding.model.orEmpty(),
                    onValueChange = { onUpdate(index, binding.copy(model = it)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.settings_execution_binding_model),
                    singleLine = true,
                    enabled = !busy,
                    monospace = true,
                )
                if (bindings.size > 1) {
                    JButton(
                        text = stringResource(R.string.settings_execution_binding_remove),
                        onClick = { onRemove(index) },
                        kind = JButtonKind.Quiet,
                        size = JButtonSize.Small,
                        enabled = !busy,
                    )
                }
            }
        }
    }
    item("bindings-add") {
        Row(modifier = Modifier.padding(top = Tokens.Space.s)) {
            JButton(
                text = stringResource(R.string.settings_execution_binding_add),
                onClick = onAdd,
                kind = JButtonKind.Secondary,
                size = JButtonSize.Small,
                enabled = !busy,
            )
        }
    }
}

private fun LazyListScope.channelScopeFields(
    draft: ChannelConfig,
    machines: List<Machine>,
    busy: Boolean,
    res: Resources,
    onPickScope: () -> Unit,
    onToggleMachine: (String, Boolean) -> Unit,
) {
    item("scope-header") {
        JSectionHeader(stringResource(R.string.settings_execution_channel_scope))
    }
    val selectedMode = draft.share == "selected"
    val totalRows = 1 + if (selectedMode) machines.size else 0
    item("scope-mode") {
        JGroupItem(GroupPosition.of(0, totalRows)) {
            JRow(
                title = stringResource(R.string.settings_execution_channel_scope),
                value = scopeModeLabel(res, draft.share),
                enabled = !busy,
                onClick = onPickScope,
            )
        }
    }
    if (selectedMode) {
        itemsIndexed(machines, key = { _, machine -> "scope-machine-${machine.id}" }) { index, machine ->
            val checked = machine.id in draft.scopeMachines
            JGroupItem(GroupPosition.of(index + 1, totalRows)) {
                JRow(
                    title = machine.name.ifBlank { machine.id },
                    chevron = false,
                    enabled = !busy,
                    onClick = { onToggleMachine(machine.id, !checked) },
                    trailing = { JCheckbox(checked, null, enabled = !busy) },
                )
            }
        }
    }
}

internal fun channelScopeLabel(res: Resources, channel: ChannelConfig): String = when (channel.share) {
    "selected" -> res.getQuantityString(R.plurals.settings_execution_scope_selected, channel.scopeMachines.size, channel.scopeMachines.size)
    "none" -> res.getString(R.string.settings_execution_scope_none)
    else -> res.getString(R.string.settings_execution_scope_all)
}

private fun scopeModeLabel(res: Resources, share: String?): String = when (share) {
    "selected" -> res.getString(R.string.settings_execution_scope_pick)
    "none" -> res.getString(R.string.settings_execution_scope_none)
    else -> res.getString(R.string.settings_execution_scope_all)
}

private fun authOptionLabel(res: Resources, auth: String?): String = when (auth) {
    "x-api-key" -> res.getString(R.string.settings_execution_auth_x_api_key)
    "bearer" -> res.getString(R.string.settings_execution_auth_bearer)
    else -> res.getString(R.string.settings_execution_automatic)
}

internal fun rollbackActionText(res: Resources, point: ChannelRevision): String {
    val label = point.channel?.takeIf(String::isNotBlank) ?: point.channels.joinToString(", ")
    return when (point.action) {
        "delete" -> res.getString(R.string.settings_execution_point_delete, label)
        "rollback" -> res.getString(R.string.settings_execution_point_rollback)
        "rotate" -> res.getString(R.string.settings_execution_point_rotate, label)
        else -> res.getString(R.string.settings_execution_point_save, label)
    }
}
