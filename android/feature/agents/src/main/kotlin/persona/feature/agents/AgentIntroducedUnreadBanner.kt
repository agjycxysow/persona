package persona.feature.agents

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.*
import persona.core.designsystem.*
import persona.core.designsystem.icons.PersonaIcons

@Composable
internal fun AgentIntroducedUnreadBanner(
    count: Int, hiddenCount: Int, quietSupported: Boolean, hintDismissed: Boolean, showing: Boolean,
    onToggleShowing: () -> Unit, onEnableQuiet: () -> Unit, onDismissHint: () -> Unit,
) {
    if (hiddenCount > 0) JRow(
        pluralStringResource(if (showing) R.plurals.agents_agent_introduced_unread_shown else R.plurals.agents_agent_introduced_unread_hidden, hiddenCount, hiddenCount),
        leadingIcon = PersonaIcons.filter, value = stringResource(if (showing) R.string.agents_agent_introduced_unread_hide else R.string.agents_agent_introduced_unread_show),
        chevron = false, modifier = Modifier.testTag("unread-agent-introduced-filter"), onClick = onToggleShowing,
    ) else if (count > 0 && quietSupported && !hintDismissed) JCard(Modifier.padding(horizontal = Tokens.Space.l, vertical = Tokens.Space.xs).testTag("unread-agent-introduced-hint"), padding = Tokens.Space.m) {
        Row(verticalAlignment = Alignment.Top) {
            Text(pluralStringResource(R.plurals.agents_agent_introduced_unread_hint, count, count), style = PersonaTheme.type.caption, color = PersonaTheme.palette.ink3, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(Tokens.Space.s))
            JIconButton(PersonaIcons.close, stringResource(R.string.agents_agent_introduced_unread_dismiss), onDismissHint, modifier = Modifier.testTag("unread-agent-introduced-dismiss"))
        }
        Spacer(Modifier.height(Tokens.Space.xs))
        JRow(title = stringResource(R.string.agents_agent_introduced_unread_enable), chevron = false, modifier = Modifier.testTag("unread-agent-introduced-enable"), onClick = onEnableQuiet)
    }
}
