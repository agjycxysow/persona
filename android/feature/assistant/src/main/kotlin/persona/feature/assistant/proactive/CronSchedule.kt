package persona.feature.assistant.proactive

import java.util.Locale

/** A new cron task's default expression: 09:00 on weekdays (aligned with web DEFAULT_CRON). */
internal const val DefaultCronExpression = "0 9 * * 1-5"

internal enum class CronScheduleKind {
    Daily,
    Weekdays,
    Weekly,
    Monthly,
}

/**
 * The Cron schedules the structured editor can represent without losing information. Anything else stays a custom,
 * raw expression; this module never rewrites one merely because it opened in the editor.
 */
internal sealed interface CronSchedule {
    val kind: CronScheduleKind
    val time: String

    data class Daily(override val time: String) : CronSchedule {
        override val kind: CronScheduleKind get() = CronScheduleKind.Daily
    }

    data class Weekdays(override val time: String) : CronSchedule {
        override val kind: CronScheduleKind get() = CronScheduleKind.Weekdays
    }

    data class Weekly(override val time: String, val weekdays: List<Int>) : CronSchedule {
        override val kind: CronScheduleKind get() = CronScheduleKind.Weekly
    }

    data class Monthly(override val time: String, val day: Int) : CronSchedule {
        override val kind: CronScheduleKind get() = CronScheduleKind.Monthly
    }
}

internal enum class CronValidationError {
    Empty,
    TimezonePrefix,
    UnsupportedAlias,
    FieldCount,
}

private val CronHhmm = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$")
private val CanonicalInteger = Regex("^(0|[1-9]\\d*)$")
private val Whitespace = Regex("\\s+")
private val SupportedCronAliases = setOf(
    "@yearly",
    "@annually",
    "@monthly",
    "@weekly",
    "@daily",
    "@midnight",
    "@hourly",
)

private fun fieldNumber(field: String, min: Int, max: Int): Int? {
    if (!CanonicalInteger.matches(field)) return null
    val value = field.toIntOrNull() ?: return null
    return value.takeIf { it in min..max }
}

private fun timeFields(minute: String, hour: String): String? {
    val m = fieldNumber(minute, 0, 59) ?: return null
    val h = fieldNumber(hour, 0, 23) ?: return null
    return String.format(Locale.ROOT, "%02d:%02d", h, m)
}

/** Compiles one structured rule to the hub's five fields: minute, hour, day of month, month, day of week. */
internal fun compileCronSchedule(rule: CronSchedule): String {
    val match = CronHhmm.matchEntire(rule.time)
        ?: throw IllegalArgumentException("Cron schedule time must be HH:MM")
    val hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].toInt()
    return when (rule) {
        is CronSchedule.Daily -> "$minute $hour * * *"
        is CronSchedule.Weekdays -> "$minute $hour * * 1-5"
        is CronSchedule.Weekly -> {
            val days = rule.weekdays.distinct().sorted()
            require(days.isNotEmpty() && days.all { it in 1..7 }) {
                "A weekly Cron schedule needs days from 1 to 7"
            }
            "$minute $hour * * ${days.joinToString(",")}"
        }
        is CronSchedule.Monthly -> {
            require(rule.day in 1..31) { "A monthly Cron schedule needs a day from 1 to 31" }
            "$minute $hour ${rule.day} * *"
        }
    }
}

/**
 * Reads only canonical five-field rules the compiler emits, plus Sunday written as 0. Ranges, steps, names, aliases,
 * reordered or duplicate day lists and non-canonical numbers remain custom, so opening them cannot normalize them.
 */
internal fun parseCronSchedule(cron: String): CronSchedule? {
    val trimmed = cron.trim()
    if (trimmed.isEmpty()) return null
    val fields = trimmed.split(Whitespace)
    if (fields.size != 5) return null
    val (minute, hour, dayOfMonth, month, dayOfWeek) = fields
    val time = timeFields(minute, hour) ?: return null
    if (month != "*") return null
    if (dayOfMonth == "*") {
        if (dayOfWeek == "*") return CronSchedule.Daily(time)
        if (dayOfWeek == "1-5") return CronSchedule.Weekdays(time)
        val dayFields = dayOfWeek.split(",")
        val days = ArrayList<Int>(dayFields.size)
        for (rawDay in dayFields) {
            val parsed = fieldNumber(if (rawDay == "0") "7" else rawDay, 1, 7) ?: return null
            if (days.isNotEmpty() && parsed <= days.last()) return null
            days.add(parsed)
        }
        return CronSchedule.Weekly(time, days)
    }
    if (dayOfWeek != "*") return null
    val day = fieldNumber(dayOfMonth, 1, 31) ?: return null
    return CronSchedule.Monthly(time, day)
}

/**
 * Minimum client-side validation aligned with server `parseCron`: accepts standard 5-field expressions and supported
 * `@` aliases (`@hourly`, `@daily`, `@midnight`, `@weekly`, `@monthly`, `@yearly`, `@annually`) while rejecting empty
 * text, `TZ=` / `CRON_TZ=` prefixes, unsupported aliases like `@every`, and wrong field counts.
 */
internal fun validateCronExpression(raw: String): CronValidationError? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return CronValidationError.Empty
    val upper = trimmed.uppercase(Locale.ROOT)
    if (upper.startsWith("TZ=") || upper.startsWith("CRON_TZ=")) return CronValidationError.TimezonePrefix
    val fields = trimmed.split(Whitespace)
    if (trimmed.startsWith("@")) {
        val alias = fields[0].lowercase(Locale.ROOT)
        return if (fields.size == 1 && alias in SupportedCronAliases) null else CronValidationError.UnsupportedAlias
    }
    return if (fields.size == 5) null else CronValidationError.FieldCount
}

internal fun isValidCronExpression(raw: String): Boolean = validateCronExpression(raw) == null

internal fun CronSchedule.withTime(time: String): CronSchedule = when (this) {
    is CronSchedule.Daily -> copy(time = time)
    is CronSchedule.Weekdays -> copy(time = time)
    is CronSchedule.Weekly -> copy(time = time)
    is CronSchedule.Monthly -> copy(time = time)
}
