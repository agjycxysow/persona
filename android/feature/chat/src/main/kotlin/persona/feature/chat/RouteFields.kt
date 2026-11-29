package persona.feature.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionSpec
import persona.core.designsystem.GroupPosition
import persona.core.designsystem.JAction
import persona.core.designsystem.JActionSheet
import persona.core.designsystem.JGroupItem
import persona.core.designsystem.JRow
import persona.core.designsystem.JTextField
import persona.core.designsystem.Tokens
import persona.core.domain.models.ExecutionRules

enum class RouteDimension {
    Runtime,
    Channel,
    Model,
    Effort,
}

/**
 * Cascading four-dimension route fields (`runtime -> channel -> model -> effort`, aligned with Web `RouteFields.tsx`).
 * Each dimension defaults to "Automatic" (inherited) and narrows dependent downstream choices via [ExecutionRules.narrowSpec].
 */
@Composable
fun RouteFields(
    catalog: ExecutionCatalog?,
    machine: String?,
    spec: ExecutionSpec,
    onChange: (ExecutionSpec) -> Unit,
    modifier: Modifier = Modifier,
    dimensions: List<RouteDimension> = RouteDimension.entries,
    disabled: Boolean = false,
) {
    val res = LocalResources.current
    var picking by remember { mutableStateOf<RouteDimension?>(null) }

    val runtimeOptions = ExecutionRules.runtimeOptions(catalog)
    val channelOptions = ExecutionRules.channelOptions(catalog, machine, spec.runtime)
    val modelOptions = ExecutionRules.modelOptions(catalog, spec.channel)
    val effortOptions = ExecutionRules.effortOptions(catalog, spec.channel, spec.model, spec.runtime)
    val automatic = stringResource(R.string.chat_execution_automatic)

    Column(modifier = modifier.fillMaxWidth().testTag("route-fields")) {
        dimensions.forEachIndexed { index, dimension ->
            val pos = GroupPosition.of(index, dimensions.size)
            when (dimension) {
                RouteDimension.Runtime -> JGroupItem(pos) {
                    JRow(
                        title = stringResource(R.string.chat_execution_runtime),
                        value = ExecutionRules.runtimeLabel(spec.runtime).ifEmpty { automatic },
                        modifier = Modifier.testTag("route-runtime"),
                        enabled = !disabled,
                        onClick = { picking = RouteDimension.Runtime },
                    )
                }
                RouteDimension.Channel -> JGroupItem(pos) {
                    JRow(
                        title = stringResource(R.string.chat_execution_channel),
                        value = executionChannelLabel(res, catalog, spec.channel).ifEmpty { automatic },
                        modifier = Modifier.testTag("route-channel"),
                        enabled = !disabled,
                        onClick = { picking = RouteDimension.Channel },
                    )
                }
                RouteDimension.Model -> if (modelOptions.isNotEmpty()) {
                    JGroupItem(pos) {
                        JRow(
                            title = stringResource(R.string.chat_execution_model),
                            value = spec.model?.takeIf(String::isNotBlank)?.let { executionModelLabel(res, catalog, it) } ?: automatic,
                            modifier = Modifier.testTag("route-model"),
                            enabled = !disabled,
                            onClick = { picking = RouteDimension.Model },
                        )
                    }
                } else {
                    JTextField(
                        value = spec.model.orEmpty(),
                        onValueChange = { typed ->
                            onChange(ExecutionRules.narrowSpec(catalog, machine, spec, model = typed))
                        },
                        modifier = Modifier.fillMaxWidth().padding(vertical = Tokens.Space.xs).testTag("route-model"),
                        label = stringResource(R.string.chat_execution_model),
                        placeholder = automatic,
                        singleLine = true,
                        enabled = !disabled,
                        monospace = true,
                    )
                }
                RouteDimension.Effort -> JGroupItem(pos) {
                    JRow(
                        title = stringResource(R.string.chat_execution_effort),
                        value = spec.effort?.takeIf(String::isNotBlank)?.let { SessionModes.effortLabel(it, res) ?: it } ?: automatic,
                        modifier = Modifier.testTag("route-effort"),
                        enabled = !disabled,
                        onClick = { picking = RouteDimension.Effort },
                    )
                }
            }
        }
    }

    picking?.let { dimension ->
        val (titleRes, choices, current, apply) = when (dimension) {
            RouteDimension.Runtime -> RouteChoiceSheet(
                R.string.chat_execution_runtime,
                runtimeOptions.map { it to ExecutionRules.runtimeLabel(it) },
                spec.runtime.orEmpty(),
            ) { value ->
                onChange(ExecutionRules.narrowSpec(catalog, machine, spec, runtimeChanged = true, runtime = value))
            }
            RouteDimension.Channel -> RouteChoiceSheet(
                R.string.chat_execution_channel,
                channelOptions.map { it.name to executionChannelLabel(res, catalog, it.name) },
                spec.channel.orEmpty(),
            ) { value ->
                onChange(ExecutionRules.narrowSpec(catalog, machine, spec, channelChanged = true, channel = value))
            }
            RouteDimension.Model -> RouteChoiceSheet(
                R.string.chat_execution_model,
                modelOptions.map { it.canonical to executionModelLabel(res, catalog, it.canonical) },
                spec.model.orEmpty(),
            ) { value ->
                onChange(ExecutionRules.narrowSpec(catalog, machine, spec, model = value))
            }
            RouteDimension.Effort -> RouteChoiceSheet(
                R.string.chat_execution_effort,
                effortOptions.map { it to (SessionModes.effortLabel(it, res) ?: it) },
                spec.effort.orEmpty(),
            ) { value ->
                onChange(ExecutionRules.narrowSpec(catalog, machine, spec, effortChanged = true, effort = value))
            }
        }
        val shown = if (current.isNotEmpty() && choices.none { it.first == current }) {
            listOf(current to current) + choices
        } else {
            choices
        }
        val actions = buildList {
            add(JAction(automatic, checked = current.isEmpty()) { apply("") })
            shown.forEach { (id, label) ->
                add(JAction(label, checked = current == id) { apply(id) })
            }
        }
        JActionSheet(actions = actions, onDismiss = { picking = null }, title = stringResource(titleRes))
    }
}

private data class RouteChoiceSheet(
    val titleRes: Int,
    val choices: List<Pair<String, String>>,
    val current: String,
    val onApply: (String) -> Unit,
)
