package persona.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import persona.core.contracts.ModelPick
import persona.core.contracts.Session
import persona.core.contracts.api.AssistantManagement
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionConfig
import persona.core.contracts.api.ExecutionSpec
import persona.core.contracts.api.LastGoodSpec
import persona.core.designsystem.GroupPosition
import persona.core.designsystem.JAction
import persona.core.designsystem.JActionSheet
import persona.core.designsystem.JButton
import persona.core.designsystem.JButtonKind
import persona.core.designsystem.JButtonSize
import persona.core.designsystem.JGroupItem
import persona.core.designsystem.JRow
import persona.core.designsystem.JSheet
import persona.core.designsystem.JTextButton
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.R as DesignR
import persona.core.designsystem.Tokens
import persona.core.designsystem.operationFeedback
import persona.core.domain.models.ExecutionRules
import persona.core.domain.models.RecommendedPick

/**
 * Four-dimension simplified model picker sheet for Persona chats (aligned with Web `SimpleModelSheet.tsx`):
 * - Everyday view exposes only **Model** and **Thinking effort** from the hub's recommended, non-blocked combinations.
 * - **Advanced: engine and channel** folds out all four cascading dimensions ([RouteFields]) validated with
 *   `POST /api/v1/execution/validate` and surfaced via [VerdictNote].
 * - Offers **Restore** when the kept conversation has a last-working setup (`…/model/last-good`, `…/model/restore`).
 * - **All models and providers** opens the classic launcher panel.
 */
@Composable
fun SimpleModelSheet(
    catalog: ExecutionCatalog,
    picks: List<RecommendedPick>,
    machine: String,
    current: ModelPick,
    onApply: suspend (ModelPick) -> Boolean,
    onNotice: (String) -> Unit,
    onMore: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    keptSession: Session? = null,
    management: AssistantManagement? = null,
    execution: ExecutionConfig? = null,
    header: (@Composable () -> Unit)? = null,
    onRestored: ((ModelPick) -> Unit)? = null,
    debounceMs: Long = 200L,
) {
    val res = LocalResources.current
    val palette = PersonaTheme.palette
    val scope = rememberCoroutineScope()

    val startSpec = remember(catalog, current) {
        val alias = ExecutionRules.aliasSpec(catalog, current.launcher)
        ExecutionSpec(
            runtime = current.runtime?.takeIf(String::isNotBlank) ?: alias?.runtime,
            channel = current.channel?.takeIf(String::isNotBlank) ?: alias?.channel,
            model = current.model?.takeIf(String::isNotBlank) ?: alias?.model,
            effort = current.effort?.takeIf(String::isNotBlank) ?: alias?.effort,
        ).cleaned()
    }
    var model by remember(startSpec) { mutableStateOf(startSpec.model ?: picks.firstOrNull()?.model.orEmpty()) }
    var effort by remember(startSpec) { mutableStateOf(startSpec.effort.orEmpty()) }
    var advanced by remember { mutableStateOf(false) }
    var route by remember(startSpec) { mutableStateOf(startSpec) }
    var busy by remember { mutableStateOf(false) }
    var lastGood by remember(keptSession?.key) { mutableStateOf<LastGoodSpec?>(null) }
    var pickingModel by remember { mutableStateOf(false) }
    var pickingEffort by remember { mutableStateOf(false) }

    LaunchedEffect(keptSession?.key, management) {
        val s = keptSession ?: return@LaunchedEffect
        val api = management ?: return@LaunchedEffect
        lastGood = try {
            api.lastGoodModel(s.key)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val models = buildList {
        val list = ExecutionRules.pickModels(picks)
        if (model.isNotEmpty() && model !in list) add(model)
        addAll(list)
    }
    val efforts = buildList {
        val list = ExecutionRules.pickEfforts(picks, model)
        if (effort.isNotEmpty() && effort !in list) add(effort)
        addAll(list)
    }
    val chosen = ExecutionRules.choosePick(picks, model, effort)
    val spec = if (advanced) {
        route.cleaned()
    } else if (chosen != null) {
        chosen.spec.copy(model = model.ifBlank { null }, effort = effort.ifBlank { null }).cleaned()
    } else {
        ExecutionSpec(model = model.ifBlank { null }, effort = effort.ifBlank { null }).cleaned()
    }
    val knownVerdict = if (!advanced && chosen != null && (chosen.effort == effort || effort.isEmpty())) {
        chosen.verdict
    } else {
        null
    }
    val (verdict, checking) = rememberExecutionVerdict(
        execution = execution,
        spec = if (advanced || knownVerdict == null) spec else null,
        machine = machine,
        known = knownVerdict,
        debounceMs = debounceMs,
    )
    val blocked = verdict?.isBlocked == true
    val unchanged = ExecutionRules.sameSpec(spec, startSpec) && (!advanced || ExecutionRules.sameSpec(route, startSpec))
    val resolvedLauncher = verdict?.launcher?.takeIf(String::isNotBlank)
        ?: (if (!advanced) chosen?.launcher?.takeIf(String::isNotBlank) else null)
        ?: ExecutionRules.aliasFor(catalog, spec)
        ?: current.launcher

    fun applyNow() {
        val finalSpec = if (advanced && verdict != null) {
            val cleanedRoute = route.cleaned()
            ExecutionSpec(
                runtime = cleanedRoute.runtime ?: verdict.spec.runtime,
                channel = cleanedRoute.channel ?: verdict.spec.channel,
                model = cleanedRoute.model ?: verdict.spec.model,
                effort = cleanedRoute.effort ?: verdict.spec.effort,
            ).cleaned()
        } else {
            spec
        }
        val pick = ExecutionRules.pickOfSpec(finalSpec, resolvedLauncher, current.launcher)
        busy = true
        scope.launch {
            try {
                if (onApply(pick)) onDismiss()
            } finally {
                busy = false
            }
        }
    }

    fun restoreLastGood() {
        val s = keptSession ?: return
        val api = management ?: return
        busy = true
        scope.launch {
            try {
                val restored = api.restoreLastGoodModel(s.key)
                if (restored == null) {
                    lastGood = null
                    onNotice(res.getString(R.string.chat_execution_restore_none))
                    return@launch
                }
                restored.modelPick?.let { onRestored?.invoke(it) }
                onNotice(res.getString(R.string.chat_execution_restored))
                onDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val reason = operationFeedback(error).text.resolve(res)
                onNotice(res.getString(R.string.chat_execution_restore_failed, reason))
            } finally {
                busy = false
            }
        }
    }

    JSheet(
        onDismiss = onDismiss,
        modifier = modifier.testTag("simple-model-sheet"),
        title = stringResource(R.string.chat_execution_panel_title),
        dismissible = !busy,
        scrollable = true,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.m),
        ) {
            header?.invoke()
            if (!advanced) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    JGroupItem(GroupPosition.of(0, 2)) {
                        JRow(
                            title = stringResource(R.string.chat_execution_model),
                            value = executionModelLabel(res, catalog, model),
                            modifier = Modifier.testTag("sheet-model"),
                            enabled = !busy && models.isNotEmpty(),
                            onClick = { pickingModel = true },
                        )
                    }
                    JGroupItem(GroupPosition.of(1, 2)) {
                        val effortText = effort.takeIf(String::isNotBlank)?.let { SessionModes.effortLabel(it, res) ?: it }
                            ?: stringResource(R.string.chat_execution_automatic)
                        JRow(
                            title = stringResource(R.string.chat_execution_effort),
                            value = effortText,
                            modifier = Modifier.testTag("sheet-effort"),
                            enabled = !busy && efforts.isNotEmpty(),
                            onClick = { pickingEffort = true },
                        )
                    }
                }
            }
            JTextButton(
                text = stringResource(if (advanced) R.string.chat_execution_advanced_hide else R.string.chat_execution_advanced_show),
                onClick = {
                    if (!advanced) {
                        val seed = chosen?.spec ?: startSpec
                        route = seed.copy(model = model.ifBlank { null }, effort = effort.ifBlank { null }).cleaned()
                    }
                    advanced = !advanced
                },
                modifier = Modifier.testTag("sheet-advanced"),
                enabled = !busy,
            )
            if (advanced) {
                Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
                    Text(
                        text = stringResource(R.string.chat_execution_advanced_hint),
                        style = PersonaTheme.type.micro,
                        color = palette.ink3,
                    )
                    RouteFields(
                        catalog = catalog,
                        machine = machine,
                        spec = route,
                        onChange = { route = it },
                        disabled = busy,
                    )
                }
            }
            VerdictNote(
                verdict = verdict,
                catalog = catalog,
                onReplace = { alt ->
                    advanced = true
                    route = alt.cleaned()
                },
                busy = busy,
            )
            if (keptSession != null && lastGood != null) {
                val setupText = executionSpecText(
                    res,
                    catalog,
                    ExecutionSpec(model = lastGood!!.spec.model, effort = lastGood!!.spec.effort),
                ).ifEmpty { stringResource(R.string.chat_execution_model_default) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(PersonaTheme.shapes.controlShape)
                        .background(palette.statusSurface)
                        .padding(Tokens.Space.m)
                        .testTag("sheet-last-good"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
                ) {
                    Text(
                        text = stringResource(R.string.chat_execution_last_good, setupText),
                        modifier = Modifier.weight(1f),
                        style = PersonaTheme.type.caption,
                        color = palette.ink2,
                    )
                    JButton(
                        text = stringResource(R.string.chat_execution_restore),
                        onClick = ::restoreLastGood,
                        modifier = Modifier.testTag("sheet-restore"),
                        kind = JButtonKind.Secondary,
                        size = JButtonSize.Small,
                        enabled = !busy,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            ) {
                JTextButton(
                    text = stringResource(R.string.chat_execution_more_models),
                    onClick = onMore,
                    modifier = Modifier.testTag("model-sheet-more"),
                    enabled = !busy,
                )
                Spacer(Modifier.weight(1f))
                JButton(
                    text = stringResource(DesignR.string.designsystem_cancel),
                    onClick = onDismiss,
                    kind = JButtonKind.Quiet,
                    size = JButtonSize.Small,
                    enabled = !busy,
                )
                JButton(
                    text = stringResource(R.string.chat_execution_apply),
                    onClick = ::applyNow,
                    modifier = Modifier.testTag("model-sheet-apply"),
                    kind = JButtonKind.Primary,
                    size = JButtonSize.Small,
                    loading = busy,
                    enabled = !busy && !blocked && !checking && !unchanged,
                )
            }
        }
    }

    if (pickingModel) {
        JActionSheet(
            actions = models.map { id ->
                JAction(executionModelLabel(res, catalog, id), checked = id == model) {
                    model = id
                    val nextEfforts = ExecutionRules.pickEfforts(picks, id)
                    if (effort !in nextEfforts) effort = nextEfforts.firstOrNull().orEmpty()
                }
            },
            onDismiss = { pickingModel = false },
            title = stringResource(R.string.chat_execution_model),
        )
    }
    if (pickingEffort) {
        val automatic = stringResource(R.string.chat_execution_automatic)
        JActionSheet(
            actions = efforts.map { level ->
                val label = level.takeIf(String::isNotBlank)?.let { SessionModes.effortLabel(it, res) ?: it } ?: automatic
                JAction(label, checked = level == effort) { effort = level }
            },
            onDismiss = { pickingEffort = false },
            title = stringResource(R.string.chat_execution_effort),
        )
    }
}
