package persona.feature.chat

import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import persona.core.contracts.api.CombinationVerdict
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionSpec
import persona.core.designsystem.JButton
import persona.core.designsystem.JButtonKind
import persona.core.designsystem.JButtonSize
import persona.core.designsystem.JIcon
import persona.core.designsystem.JTag
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Tokens
import persona.core.designsystem.Tone
import persona.core.designsystem.icons.PersonaIcons
import persona.core.designsystem.icons.PhIcon
import persona.core.domain.models.ExecutionRules

/** Human-readable channel name: managed display name, else localized native sign-in or shell launcher label. */
fun executionChannelLabel(res: Resources, catalog: ExecutionCatalog?, name: String?): String {
    val trimmed = name?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val found = catalog?.channels.orEmpty().firstOrNull { it.name == trimmed }
    found?.displayName?.takeIf(String::isNotBlank)?.let { return it }
    if (trimmed.startsWith("native:")) {
        val runtime = ExecutionRules.runtimeLabel(trimmed.removePrefix("native:"))
        return res.getString(R.string.chat_execution_channel_native, runtime)
    }
    if (trimmed.startsWith("shell:")) {
        return res.getString(R.string.chat_execution_channel_shell, trimmed.removePrefix("shell:"))
    }
    return trimmed
}

/** Human-readable model name from [catalog], falling back to default label when blank. */
fun executionModelLabel(res: Resources, catalog: ExecutionCatalog?, model: String?): String {
    val trimmed = model?.trim().orEmpty()
    if (trimmed.isEmpty()) return res.getString(R.string.chat_execution_model_default)
    return ExecutionRules.modelDisplayName(catalog, trimmed)
}

/** Concise one-line description of an execution spec (`model · effort · engine · channel`). */
fun executionSpecText(res: Resources, catalog: ExecutionCatalog?, spec: ExecutionSpec): String = listOfNotNull(
    spec.model?.trim()?.takeIf(String::isNotEmpty)?.let { executionModelLabel(res, catalog, it) },
    spec.effort?.trim()?.takeIf(String::isNotEmpty)?.let { SessionModes.effortLabel(it, res) ?: it },
    ExecutionRules.runtimeLabel(spec.runtime).takeIf(String::isNotEmpty),
    executionChannelLabel(res, catalog, spec.channel).takeIf(String::isNotEmpty),
).joinToString(" · ")

/**
 * Renders the hub's judgement for a four-dimension combination (`POST /api/v1/execution/validate`, aligned with Web's
 * `VerdictNote.tsx`):
 * - `allowed`: renders nothing.
 * - `notice`: quiet container showing optional experimental-bridge pill and deduplicated hub reason text.
 * - `blocked`: assertive alert container with first reason text and one-tap alternative replacement buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VerdictNote(
    verdict: CombinationVerdict?,
    catalog: ExecutionCatalog?,
    modifier: Modifier = Modifier,
    onReplace: ((ExecutionSpec) -> Unit)? = null,
    busy: Boolean = false,
) {
    if (verdict == null || verdict.isAllowed) return
    val palette = PersonaTheme.palette
    val res = LocalResources.current
    val reasons = verdict.reasons
    if (verdict.isBlocked) {
        val firstText = reasons.firstOrNull()?.text?.takeIf(String::isNotBlank)
            ?: stringResource(R.string.chat_execution_blocked_generic)
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(PersonaTheme.shapes.controlShape)
                .background(palette.statusSurface)
                .padding(Tokens.Space.m)
                .semantics { liveRegion = LiveRegionMode.Assertive }
                .testTag("verdict-blocked"),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.s),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            ) {
                JIcon(PersonaIcons.error, null, tint = palette.danger.text, decorative = true)
                Text(
                    text = firstText,
                    modifier = Modifier.weight(1f),
                    style = PersonaTheme.type.caption,
                    color = palette.danger.text,
                )
            }
            if (verdict.alternatives.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                ) {
                    Text(
                        text = stringResource(R.string.chat_execution_alternatives),
                        modifier = Modifier.align(Alignment.CenterVertically),
                        style = PersonaTheme.type.caption,
                        color = palette.ink2,
                    )
                    verdict.alternatives.forEachIndexed { index, alt ->
                        val label = executionSpecText(res, catalog, alt)
                            .ifEmpty { stringResource(R.string.chat_execution_model_default) }
                        JButton(
                            text = label,
                            onClick = { onReplace?.invoke(alt) },
                            modifier = Modifier.testTag("verdict-alternative-$index"),
                            kind = JButtonKind.Secondary,
                            size = JButtonSize.Small,
                            enabled = !busy && onReplace != null,
                        )
                    }
                }
            }
        }
        return
    }

    val uniqueReasons = reasons.distinctBy { it.text }.filter { it.text.isNotBlank() }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(PersonaTheme.shapes.controlShape)
            .background(palette.statusSurface)
            .padding(Tokens.Space.m)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("verdict-notice"),
        verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
    ) {
        if (verdict.isBridgedExperimental) {
            JTag(
                text = stringResource(R.string.chat_execution_bridged_experimental),
                tone = Tone.Caution,
                modifier = Modifier.testTag("verdict-bridged-experimental"),
            )
        }
        uniqueReasons.forEach { reason ->
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            ) {
                JIcon(verdictReasonIcon(reason.code), null, tint = palette.ink3, decorative = true)
                Text(
                    text = reason.text,
                    modifier = Modifier.weight(1f),
                    style = PersonaTheme.type.caption,
                    color = palette.ink2,
                )
            }
        }
    }
}

private fun verdictReasonIcon(code: String): PhIcon = when (code) {
    "bridged_experimental" -> PersonaIcons.ai
    "bridge_warning" -> PersonaIcons.error
    "effort_clamped", "effort_ignored" -> PersonaIcons.settings
    "machine_offline" -> PersonaIcons.machine
    else -> PersonaIcons.info
}
