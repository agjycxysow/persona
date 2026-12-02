package persona.feature.assistant.proactive

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import persona.core.designsystem.JChip
import persona.core.designsystem.JTextField
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Tokens
import persona.feature.assistant.R

private val CronDayButton = Tokens.Space.Standard.xxl + Tokens.Space.Standard.s
private val MonthDayRows = (1..31).chunked(7)

private data class CronExample(val cron: String, @StringRes val label: Int)

private val CronExamples = listOf(
    CronExample("*/30 9-18 * * 1-5", R.string.assistant_proactive_cron_example_work_hours),
    CronExample("0 9 * * 1-5", R.string.assistant_proactive_cron_example_weekdays),
    CronExample("0 10 1 * *", R.string.assistant_proactive_cron_example_monthly),
)

@StringRes
internal fun cronValidationMessage(error: CronValidationError?): Int = when (error) {
    CronValidationError.Empty -> R.string.assistant_proactive_cron_error_empty
    CronValidationError.TimezonePrefix -> R.string.assistant_proactive_cron_error_zone
    CronValidationError.UnsupportedAlias -> R.string.assistant_proactive_cron_error_alias
    CronValidationError.FieldCount, null -> R.string.assistant_proactive_cron_error_fields
}

/**
 * Cron-free structured visual editor for `repeat = "cron"`, with an explicit Custom Cron expression mode for
 * arbitrary 5-field rules and aliases. Complex or non-canonical expressions open in Custom mode without rewriting.
 */
@Composable
internal fun CronScheduleSection(
    cron: String,
    enabled: Boolean,
    say: ProactiveText,
    onCronChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val parsed = remember(cron) { parseCronSchedule(cron) }
    var customMode by rememberSaveable { mutableStateOf(parsed == null) }
    LaunchedEffect(parsed == null) {
        if (parsed == null) customMode = true
    }

    fun selectStructured(kind: CronScheduleKind) {
        if (!enabled) return
        if (parsed?.kind == kind) {
            customMode = false
            return
        }
        val time = parsed?.time ?: "09:00"
        val next = when (kind) {
            CronScheduleKind.Daily -> CronSchedule.Daily(time)
            CronScheduleKind.Weekdays -> CronSchedule.Weekdays(time)
            CronScheduleKind.Weekly -> CronSchedule.Weekly(time, listOf(1))
            CronScheduleKind.Monthly -> CronSchedule.Monthly(time, 1)
        }
        customMode = false
        onCronChange(compileCronSchedule(next))
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Space.l)) {
        CronFrequencyChips(
            selected = parsed?.kind,
            customMode = customMode || parsed == null,
            enabled = enabled,
            onSelectKind = ::selectStructured,
            onSelectCustom = { if (enabled) customMode = true },
        )
        if (!customMode && parsed != null) {
            CronStructuredControls(
                rule = parsed,
                enabled = enabled,
                say = say,
                onRuleChange = { next -> if (enabled) onCronChange(compileCronSchedule(next)) },
            )
        } else {
            CronCustomEditor(
                cron = cron,
                parsed = parsed,
                enabled = enabled,
                say = say,
                onCronChange = onCronChange,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CronFrequencyChips(
    selected: CronScheduleKind?,
    customMode: Boolean,
    enabled: Boolean,
    onSelectKind: (CronScheduleKind) -> Unit,
    onSelectCustom: () -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
        verticalArrangement = Arrangement.spacedBy(Tokens.Space.s),
    ) {
        CronScheduleKind.entries.forEach { kind ->
            JChip(
                text = stringResource(cronKindLabel(kind)),
                selected = !customMode && selected == kind,
                onClick = if (enabled) ({ onSelectKind(kind) }) else null,
                role = Role.RadioButton,
            )
        }
        JChip(
            text = stringResource(R.string.assistant_proactive_cron_frequency_custom),
            selected = customMode,
            onClick = if (enabled) onSelectCustom else null,
            role = Role.RadioButton,
        )
    }
}

@Composable
private fun CronStructuredControls(
    rule: CronSchedule,
    enabled: Boolean,
    say: ProactiveText,
    onRuleChange: (CronSchedule) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Space.l)) {
        TimeWheel(rule.time, { nextTime ->
            if (enabled && nextTime != rule.time) onRuleChange(rule.withTime(nextTime))
        })
        when (rule) {
            is CronSchedule.Weekly -> CronWeekdayPicker(
                weekdays = rule.weekdays,
                enabled = enabled,
                say = say,
                onWeekdaysChange = { nextDays -> onRuleChange(rule.copy(weekdays = nextDays)) },
            )
            is CronSchedule.Monthly -> CronDayOfMonthPicker(
                day = rule.day,
                enabled = enabled,
                onDayChange = { nextDay -> onRuleChange(rule.copy(day = nextDay)) },
            )
            is CronSchedule.Daily, is CronSchedule.Weekdays -> Unit
        }
        CronSummaryBanner(say.cronScheduleSummary(rule))
    }
}

@Composable
private fun CronWeekdayPicker(
    weekdays: List<Int>,
    enabled: Boolean,
    say: ProactiveText,
    onWeekdaysChange: (List<Int>) -> Unit,
) {
    val palette = PersonaTheme.palette
    val chosen = remember(weekdays) { weekdays.toSet() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
        Text(
            stringResource(R.string.assistant_proactive_cron_which_days),
            style = PersonaTheme.type.caption,
            color = palette.ink2,
        )
        Row(Modifier.fillMaxWidth()) {
            (1..7).forEach { day ->
                val on = day in chosen
                val name = say.weekday(day)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(CronDayButton)
                            .clip(PersonaTheme.shapes.chipShape)
                            .background(if (on) palette.action else palette.surfaceStrong)
                            .clickable(enabled = enabled, role = Role.Checkbox) {
                                val next = if (on) chosen - day else chosen + day
                                if (next.isNotEmpty()) onWeekdaysChange(next.sorted())
                            }
                            .semantics {
                                selected = on
                                contentDescription = name
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            say.dayName(day),
                            style = PersonaTheme.type.label,
                            color = if (on) palette.onAction else palette.ink,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CronDayOfMonthPicker(
    day: Int,
    enabled: Boolean,
    onDayChange: (Int) -> Unit,
) {
    val palette = PersonaTheme.palette
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
        Text(
            stringResource(R.string.assistant_proactive_cron_month_day),
            style = PersonaTheme.type.caption,
            color = palette.ink2,
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs)) {
            MonthDayRows.forEach { rowDays ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs)) {
                    rowDays.forEach { candidate ->
                        val on = candidate == day
                        val label = stringResource(R.string.assistant_proactive_cron_month_day_label, candidate)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier
                                    .size(CronDayButton)
                                    .clip(PersonaTheme.shapes.chipShape)
                                    .background(if (on) palette.action else palette.surfaceStrong)
                                    .clickable(enabled = enabled, role = Role.RadioButton) {
                                        if (candidate != day) onDayChange(candidate)
                                    }
                                    .semantics {
                                        selected = on
                                        contentDescription = label
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    candidate.toString(),
                                    style = PersonaTheme.type.label,
                                    color = if (on) palette.onAction else palette.ink,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    repeat(7 - rowDays.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        Text(
            stringResource(R.string.assistant_proactive_cron_monthly_hint),
            style = PersonaTheme.type.caption,
            color = palette.ink3,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CronCustomEditor(
    cron: String,
    parsed: CronSchedule?,
    enabled: Boolean,
    say: ProactiveText,
    onCronChange: (String) -> Unit,
) {
    val error = remember(cron) { validateCronExpression(cron) }
    val trimmed = cron.trim()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Space.m)) {
        if (parsed == null && error == null) {
            CronSummaryBanner(stringResource(R.string.assistant_proactive_cron_custom_hint))
        }
        JTextField(
            value = cron,
            onValueChange = onCronChange,
            modifier = Modifier.fillMaxWidth(),
            label = stringResource(R.string.assistant_proactive_cron_label),
            placeholder = DefaultCronExpression,
            supportingText = stringResource(error?.let(::cronValidationMessage) ?: R.string.assistant_proactive_cron_syntax_hint),
            singleLine = true,
            enabled = enabled,
            isError = error != null,
            autofill = false,
            monospace = true,
        )
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.s),
        ) {
            CronExamples.forEach { example ->
                val selected = trimmed == example.cron
                JChip(
                    text = stringResource(example.label),
                    selected = selected,
                    onClick = if (enabled) ({ if (!selected) onCronChange(example.cron) }) else null,
                )
            }
        }
        if (parsed != null) {
            CronSummaryBanner(say.cronScheduleSummary(parsed))
        }
    }
}

@Composable
private fun CronSummaryBanner(text: String) {
    val palette = PersonaTheme.palette
    Box(
        Modifier
            .fillMaxWidth()
            .clip(PersonaTheme.shapes.controlShape)
            .background(palette.surfaceStrong)
            .padding(horizontal = Tokens.Space.m, vertical = Tokens.Space.s),
    ) {
        Text(text, style = PersonaTheme.type.caption, color = palette.ink2)
    }
}

@StringRes
private fun cronKindLabel(kind: CronScheduleKind): Int = when (kind) {
    CronScheduleKind.Daily -> R.string.assistant_proactive_cron_frequency_daily
    CronScheduleKind.Weekdays -> R.string.assistant_proactive_cron_frequency_weekdays
    CronScheduleKind.Weekly -> R.string.assistant_proactive_cron_frequency_weekly
    CronScheduleKind.Monthly -> R.string.assistant_proactive_cron_frequency_monthly
}
