package persona.feature.settings

import persona.core.designsystem.text
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import persona.core.contracts.api.AgentModel
import persona.core.contracts.api.ClaudeSetting
import persona.core.contracts.api.MachineManagement
import persona.core.contracts.api.SessionsRepository
import persona.core.designsystem.*
import persona.core.designsystem.icons.PhIcons
import persona.core.domain.models.ModelPanel
import persona.core.domain.models.OrchestratorModelLogic
import persona.core.domain.models.OrchestratorRoleProblem
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Settings › Claude Code / Codex / Antigravity settings: the common options of each computer's agent ([kind]), written to
 * one or all online machines. [owns] keeps the computers listed (the current assistant's, docs/assistant/managers.md "Clients").
 */
@Composable
internal fun ClaudeSettingsPage(sessions: SessionsRepository, management: MachineManagement?, onBack: () -> Unit,
    kind: AgentSettingsKind = AgentSettingsKind.Claude, owns: (persona.core.contracts.Machine) -> Boolean = { true }) {
    if (management == null) {
        JListPage(title = stringResource(kind.title), onBack = onBack) { item { JNotice(stringResource(kind.demo)) } }
        return
    }
    val context = LocalContext.current
    val res = LocalResources.current
    val model = remember(management, kind) { ClaudeSettingsModel(management, StoredClaudeSettingsChoices(context), kind) }
    val state by model.state.collectAsState()
    val machines by sessions.machines.collectAsState()
    val online = machines.filter { it.online && owns(it) }
    val scope = rememberCoroutineScope()
    val feedback = LocalAppFeedback.current
    var picking by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf<ClaudeSetting?>(null) }
    val drafts = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(online.map { it.id }) { model.follow(online) }
    LaunchedEffect(state.machineId) { drafts.clear(); model.load() }
    // "Live Replies" and "Blocked config directories" are Claude Code's alone.
    val (liveReplies, liveRepliesState) = rememberLiveReplies(management, if (kind == AgentSettingsKind.Claude) state.machineId else "")
    val (dirs, dirsState) = rememberClaudeDirs(management, if (kind == AgentSettingsKind.Claude) state.machineId else "")
    var dirInput by remember { mutableStateOf("") }
    LaunchedEffect(state.machineId) { dirInput = "" }
    val saveDirs = claudeDirsSaver(dirs, machineId = { state.machineId }) { dirInput = "" }
    fun set(key: String, value: JsonElement) {
        scope.launch { model.set(key, value, online)?.let { feedback?.notice(it.resolve(res)) } }
    }
    JListPage(title = stringResource(kind.title), onBack = onBack, actions = {
        JIconButton(PhIcons.ArrowClockwise, stringResource(R.string.settings_src_refresh), {
            scope.launch {
                model.load()
                if (kind == AgentSettingsKind.Claude) {
                    liveReplies.load(state.machineId)
                    dirs.load(state.machineId)
                }
            }
        }, enabled = !state.loading && state.machineId.isNotBlank())
    }) {
        item("target") {
            JGroupItem(GroupPosition.of(0, 2), Modifier.padding(top = Tokens.Space.s)) {
                JRow(stringResource(R.string.settings_src_claude_machine), leadingIcon = PhIcons.Laptop, value = machines.firstOrNull { it.id == state.machineId }?.displayName
                    ?: if (online.isEmpty()) stringResource(R.string.settings_src_claude_no_online) else null, enabled = online.isNotEmpty(), onClick = { picking = true })
            }
        }
        item("apply-all") {
            JGroupItem(GroupPosition.of(1, 2)) {
                JSwitchRow(stringResource(R.string.settings_src_claude_apply_all), state.applyAll, model::applyAll, leadingIcon = PhIcons.Stack)
            }
        }
        item("target-note") {
            SettingsCaption(stringResource(kind.caption),
                Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.s))
        }
        state.error?.let { error -> item("error") { JInlineStatus(error.text(), Modifier.padding(vertical = Tokens.Space.s), tone = InlineTone.Failed) } }
        when {
            online.isEmpty() -> item("none") { JEmptyState(stringResource(R.string.settings_src_claude_no_online), stringResource(R.string.settings_src_claude_no_online_hint), icon = PhIcons.Laptop) }
            state.settings.isEmpty() && state.loading -> item("loading") { JLoading() }
        }
        itemsIndexed(state.settings, key = { _, it -> "setting-${it.key}" }) { index, setting ->
            JGroupItem(GroupPosition.of(index, state.settings.size), if (index == 0) Modifier.padding(top = Tokens.Space.m) else Modifier) {
                when (setting.type) {
                    "bool" -> JRow(onClick = { set(setting.key, JsonPrimitive(!setting.boolValue)) }, chevron = false, role = Role.Switch,
                        trailing = { JSwitch(setting.boolValue, null) }) { SettingTitle(setting) }
                    "enum" -> Column {
                        val allowsDefault = setting.allowsDefaultEnum()
                        val shownValue = setting.stringValue.ifEmpty { if (allowsDefault) stringResource(R.string.settings_src_default) else "" }
                        JRow(onClick = { choosing = setting }, trailing = {
                            Text(shownValue, style = PersonaTheme.type.callout, color = PersonaTheme.palette.ink3, maxLines = 1)
                        }, chevron = true) { SettingTitle(setting) }
                        if (!setting.ignoredValue.isNullOrBlank()) {
                            IgnoredSettingActions(
                                setting = setting,
                                modifier = Modifier.padding(start = rowPadding, end = rowPadding, bottom = Tokens.Space.m),
                                onPick = { set(setting.key, it) },
                            )
                        }
                    }
                    else -> Column(Modifier.padding(horizontal = rowPadding, vertical = Tokens.Space.m), verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
                        SettingTitle(setting)
                        val focus = LocalFocusManager.current
                        val draftText = drafts[setting.key] ?: setting.stringValue
                        val isOrchRole = setting.isOrchestratorRoleSetting()
                        val orchValidation = if (isOrchRole) OrchestratorModelLogic.validateRole(draftText) else null
                        val invalidModel = setting.key == "model" && draftText.trim().let { it.isNotEmpty() && ModelPanel.typedModelId(it) == null }
                        val suggestion = if (invalidModel) {
                            ModelPanel.suggestModelId(draftText, setting.options.orEmpty().map { AgentModel(it, it) })
                        } else null
                        fun commit() {
                            focus.clearFocus()
                            val value = drafts[setting.key]?.trim() ?: return
                            if (setting.key == "model" && value.isNotEmpty() && ModelPanel.typedModelId(value) == null) return
                            if (isOrchRole && OrchestratorModelLogic.validateRole(value).problem != null) return
                            drafts.remove(setting.key)
                            // Emptied: back to the agent's default (the node removes the key).
                            if (value != setting.stringValue) set(setting.key, if (value.isEmpty()) JsonNull else JsonPrimitive(value))
                        }
                        JTextField(draftText, { drafts[setting.key] = it }, Modifier.fillMaxWidth(),
                            placeholder = setting.placeholder.text(), singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { commit() }))
                        if (invalidModel) {
                            ModelIdValidationNotice(
                                suggestion = suggestion,
                                onUseSuggestion = { slug ->
                                    drafts.remove(setting.key)
                                    set(setting.key, JsonPrimitive(slug))
                                },
                            )
                        }
                        when (orchValidation?.problem) {
                            OrchestratorRoleProblem.Recursive -> JInlineStatus(stringResource(R.string.settings_src_orch_err_recursive), tone = InlineTone.Failed)
                            OrchestratorRoleProblem.Invalid -> JInlineStatus(stringResource(R.string.settings_src_orch_err_model_id), tone = InlineTone.Failed)
                            null -> Unit
                        }
                        if (!setting.ignoredValue.isNullOrBlank()) {
                            IgnoredSettingActions(setting = setting, onPick = { set(setting.key, it) })
                        }
                    }
                }
            }
        }
        if (kind == AgentSettingsKind.Claude && state.machineId.isNotBlank()) {
            // A frame can pass between picking another computer and its read starting: until it does, the section reads
            // this computer's own state, or it would show - and a tap would write - the computer shown before (iOS
            // draws the section only when `live.ref == ref`).
            val live = liveRepliesState.forMachine(state.machineId)
            if (!live.unsupported) {
                val others = if (state.applyAll) online.filter { it.id != state.machineId } else emptyList()
                val shownName = online.firstOrNull { it.id == state.machineId }?.displayName
                liveRepliesSection(
                    live,
                    onToggle = { next -> scope.launch { liveReplies.set(next, others, shownName)?.let { feedback?.notice(it.resolve(res)) } } },
                    onRetry = { scope.launch { liveReplies.load(state.machineId) } },
                )
            }
        }
        if (kind == AgentSettingsKind.Claude && state.machineId.isNotBlank()) {
            // A frame can pass between picking another computer and its read starting: until it does, the section reads
            // this computer's own state, or it would show - and a tap would write - the computer shown before (#9276).
            val dirsUi = dirsState.forMachine(state.machineId)
            if (!dirsUi.unsupported) {
                claudeDirsSection(
                    dirsUi,
                    dirInput,
                    { dirInput = it },
                    onRetry = { scope.launch { dirs.load(state.machineId) } },
                    onSave = { blocked, key, done -> saveDirs(blocked, key, done) },
                )
            }
        }
    }
    if (picking) JActionSheet(online.map { machine ->
        JAction(machine.displayName, PhIcons.Laptop, checked = machine.id == state.machineId, onClick = { model.choose(machine.id) })
    }, { picking = false }, title = stringResource(R.string.settings_src_claude_pick_machine))
    choosing?.let { setting ->
        val actions = buildList {
            if (setting.allowsDefaultEnum()) {
                add(JAction(stringResource(R.string.settings_src_default), checked = setting.isDefault, onClick = {
                    if (!setting.isDefault) set(setting.key, JsonNull)
                }))
            }
            setting.visibleEnumOptions().forEach { option ->
                add(JAction(option, checked = !setting.isDefault && option == setting.stringValue, onClick = {
                    if (setting.isDefault || option != setting.stringValue) set(setting.key, JsonPrimitive(option))
                }))
            }
        }
        JActionSheet(actions, { choosing = null }, title = setting.title.ifBlank { setting.key })
    }
}

internal fun ClaudeSetting.isOrchestratorRoleSetting(): Boolean =
    key == "orchestrator.planner" || key == "orchestrator.executor"

internal fun ClaudeSetting.visibleEnumOptions(): List<String> =
    if (isOrchestratorRoleSetting()) options.orEmpty().filterNot(OrchestratorModelLogic::isOrchestratorModelId)
    else options.orEmpty()

private fun ClaudeSetting.allowsDefaultEnum(): Boolean =
    key == "model" || default == null || default is JsonNull || (default as? JsonPrimitive)?.contentOrNull == ""

/** An option's title, "Default" while it is unset, and what it does. */
@Composable
private fun SettingTitle(setting: ClaudeSetting) {
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.xxs)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
            Text(setting.title.ifBlank { setting.key }, Modifier.weight(1f, fill = false), style = PersonaTheme.type.body,
                color = PersonaTheme.palette.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (setting.isDefault) JTag(stringResource(R.string.settings_src_default))
        }
        if (!setting.ignoredValue.isNullOrBlank()) {
            val ignoredText = if (setting.key == "model") {
                val ignored = setting.ignoredValue.orEmpty()
                val suggestion = ModelPanel.suggestModelId(ignored, setting.options.orEmpty().map { AgentModel(it, it) })
                if (suggestion != null) {
                    stringResource(R.string.settings_src_codex_model_ignored_suggest, ignored, suggestion)
                } else {
                    stringResource(R.string.settings_src_codex_model_ignored, ignored)
                }
            } else {
                setting.detail
            }
            if (ignoredText.isNotBlank()) {
                JInlineStatus(ignoredText, tone = InlineTone.Failed)
            }
        } else if (setting.detail.isNotBlank()) {
            Text(setting.detail, style = PersonaTheme.type.caption, color = PersonaTheme.palette.ink2)
        }
    }
}

@Composable
private fun IgnoredSettingActions(
    setting: ClaudeSetting,
    modifier: Modifier = Modifier,
    onPick: (JsonElement) -> Unit,
) {
    val ignored = setting.ignoredValue?.takeIf(String::isNotBlank) ?: return
    val suggestion = if (setting.key == "model") {
        ModelPanel.suggestModelId(ignored, setting.options.orEmpty().map { AgentModel(it, it) })
    } else null
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
        suggestion?.let { slug ->
            JButton(
                text = stringResource(R.string.settings_src_model_use_suggestion, slug),
                onClick = { onPick(JsonPrimitive(slug)) },
                kind = JButtonKind.Secondary,
                size = JButtonSize.Small,
            )
        }
        JButton(
            text = stringResource(R.string.settings_src_reset_to_default),
            onClick = { onPick(JsonNull) },
            kind = JButtonKind.Secondary,
            size = JButtonSize.Small,
        )
    }
}

@Composable
internal fun ModelIdValidationNotice(
    suggestion: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onUseSuggestion: (String) -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs)) {
        JInlineStatus(stringResource(R.string.settings_src_model_invalid_id), tone = InlineTone.Failed)
        suggestion?.let { slug ->
            JButton(
                text = stringResource(R.string.settings_src_model_use_suggestion, slug),
                onClick = { onUseSuggestion(slug) },
                enabled = enabled,
                kind = JButtonKind.Secondary,
                size = JButtonSize.Small,
            )
        }
    }
}
