package persona.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import persona.core.contracts.ModelPick
import persona.core.contracts.api.CombinationVerdict
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionConfig
import persona.core.contracts.api.ExecutionSpec
import persona.core.designsystem.JButton
import persona.core.designsystem.JButtonKind
import persona.core.designsystem.JButtonSize
import persona.core.designsystem.JTextButton
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Tokens
import persona.core.domain.models.ExecutionRules

/**
 * Loads `GET /api/v1/execution/catalog?machine=` for a picker, or returns [controlled] directly in tests/parents.
 * Returns null on older hubs (404) so pickers seamlessly fall back to their existing launcher lists.
 */
@Composable
fun rememberExecutionCatalog(
    execution: ExecutionConfig?,
    machine: String?,
    enabled: Boolean = true,
    controlled: ExecutionCatalog? = null,
): ExecutionCatalog? {
    if (controlled != null) return controlled
    var catalog by remember(execution, machine) { mutableStateOf<ExecutionCatalog?>(null) }
    LaunchedEffect(execution, machine, enabled) {
        if (!enabled || execution == null) return@LaunchedEffect
        catalog = try {
            execution.catalog(machine?.takeIf(String::isNotBlank))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    return catalog
}

/**
 * Validates [spec] on [machine] via `POST /api/v1/execution/validate` with a short debounce, or returns [known]
 * immediately when the catalog already supplies the verdict. A failed check returns null and blocks nothing.
 */
@Composable
fun rememberExecutionVerdict(
    execution: ExecutionConfig?,
    spec: ExecutionSpec?,
    machine: String?,
    known: CombinationVerdict? = null,
    debounceMs: Long = 200L,
): Pair<CombinationVerdict?, Boolean> {
    if (known != null) return known to false
    val cleaned = spec?.cleaned()
    var verdict by remember(execution, cleaned, machine) { mutableStateOf<CombinationVerdict?>(null) }
    var checking by remember(execution, cleaned, machine) { mutableStateOf(false) }
    LaunchedEffect(execution, cleaned, machine) {
        if (execution == null || cleaned == null || cleaned.isEmpty()) {
            verdict = null
            checking = false
            return@LaunchedEffect
        }
        checking = true
        if (debounceMs > 0L) delay(debounceMs)
        verdict = try {
            execution.validate(cleaned, machine?.takeIf(String::isNotBlank))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            checking = false
        }
    }
    return verdict to checking
}

/**
 * Four-dimension combination check under a form that picks a launcher, model, and effort (New Agent, presets;
 * aligned with Web `ExecutionCheck.tsx`):
 * - Silent when `allowed`;
 * - Shows hub notice (and experimental bridge badge) when `notice`;
 * - Reports `blocked = true` via [onBlocked] and shows one-tap alternatives when `blocked`;
 * - Folds out "Engine and channel" ([RouteFields]) to pick a specific route and return its resolved launcher alias.
 */
@Composable
fun ExecutionCheck(
    execution: ExecutionConfig?,
    machine: String,
    launcher: String,
    onPick: (ModelPick) -> Unit,
    modifier: Modifier = Modifier,
    model: String? = null,
    effort: String? = null,
    runtime: String? = null,
    channel: String? = null,
    onBlocked: ((Boolean) -> Unit)? = null,
    disabled: Boolean = false,
    controlledCatalog: ExecutionCatalog? = null,
    debounceMs: Long = 200L,
) {
    val catalog = rememberExecutionCatalog(execution, machine, enabled = true, controlled = controlledCatalog)
    val alias = ExecutionRules.aliasSpec(catalog, launcher)
    val known = catalog != null && (!runtime.isNullOrBlank() || !channel.isNullOrBlank() || alias != null)
    val spec: ExecutionSpec? = if (known) {
        ExecutionSpec(
            runtime = runtime?.takeIf(String::isNotBlank) ?: alias?.runtime,
            channel = channel?.takeIf(String::isNotBlank) ?: alias?.channel,
            model = model?.takeIf(String::isNotBlank) ?: alias?.model,
            effort = effort?.takeIf(String::isNotBlank) ?: alias?.effort,
        ).cleaned()
    } else {
        null
    }
    val (verdict, _) = rememberExecutionVerdict(execution, spec, machine, debounceMs = debounceMs)
    val blocked = verdict?.isBlocked == true

    var open by remember { mutableStateOf(false) }
    var route by remember { mutableStateOf(ExecutionSpec()) }
    val routeSpec = if (open && (!route.runtime.isNullOrBlank() || !route.channel.isNullOrBlank())) {
        ExecutionSpec(route.runtime, route.channel, model, effort).cleaned()
    } else {
        null
    }
    val (routeVerdict, _) = rememberExecutionVerdict(execution, routeSpec, machine, debounceMs = debounceMs)

    LaunchedEffect(blocked) { onBlocked?.invoke(blocked) }
    DisposableEffect(Unit) { onDispose { onBlocked?.invoke(false) } }

    if (catalog == null) return
    if (!known && !open) {
        if (catalog.runtimes.isNotEmpty()) {
            JTextButton(
                text = stringResource(R.string.chat_execution_route_show),
                onClick = { open = true },
                modifier = modifier.testTag("execution-route-toggle"),
                enabled = !disabled,
            )
        }
        return
    }

    val res = LocalResources.current
    val palette = PersonaTheme.palette
    val current = spec ?: ExecutionSpec()
    val routeSummary = listOfNotNull(
        ExecutionRules.runtimeLabel(current.runtime).takeIf(String::isNotEmpty),
        executionChannelLabel(res, catalog, current.channel).takeIf(String::isNotEmpty),
    ).joinToString(" · ")

    fun take(alt: ExecutionSpec, launcherOf: String? = null) {
        val resolvedLauncher = launcherOf?.takeIf(String::isNotBlank) ?: ExecutionRules.aliasFor(catalog, alt)
        onPick(ExecutionRules.pickOfSpec(alt, resolvedLauncher, launcher))
    }

    Column(
        modifier = modifier.fillMaxWidth().testTag("execution-check"),
        verticalArrangement = Arrangement.spacedBy(Tokens.Space.s),
    ) {
        VerdictNote(
            verdict = verdict,
            catalog = catalog,
            onReplace = { alt ->
                take(alt.copy(model = alt.model ?: model, effort = alt.effort ?: effort))
            },
            busy = disabled,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
        ) {
            JTextButton(
                text = stringResource(if (open) R.string.chat_execution_route_hide else R.string.chat_execution_route_show),
                onClick = {
                    if (!open) route = ExecutionSpec(runtime = current.runtime, channel = current.channel).cleaned()
                    open = !open
                },
                modifier = Modifier.testTag("execution-route-toggle"),
                enabled = !disabled,
            )
            if (!open && routeSummary.isNotEmpty()) {
                Text(
                    text = routeSummary,
                    modifier = Modifier.weight(1f),
                    style = PersonaTheme.type.micro,
                    color = palette.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (open) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = Tokens.Space.xs).testTag("execution-route"),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            ) {
                RouteFields(
                    catalog = catalog,
                    machine = machine,
                    spec = route,
                    onChange = { route = it },
                    dimensions = listOf(RouteDimension.Runtime, RouteDimension.Channel),
                    disabled = disabled,
                )
                VerdictNote(
                    verdict = routeVerdict,
                    catalog = catalog,
                    onReplace = { alt ->
                        route = ExecutionSpec(runtime = alt.runtime, channel = alt.channel).cleaned()
                    },
                    busy = disabled,
                )
                JButton(
                    text = stringResource(R.string.chat_execution_route_use),
                    onClick = {
                        val rv = routeVerdict ?: return@JButton
                        take(
                            rv.spec.copy(
                                model = model?.takeIf(String::isNotBlank),
                                effort = effort?.takeIf(String::isNotBlank) ?: rv.spec.effort,
                            ),
                            rv.launcher,
                        )
                        open = false
                    },
                    modifier = Modifier.testTag("execution-route-use"),
                    kind = JButtonKind.Secondary,
                    size = JButtonSize.Small,
                    enabled = !disabled && routeVerdict != null && !routeVerdict.isBlocked,
                )
            }
        }
    }
}
