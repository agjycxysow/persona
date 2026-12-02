package persona.feature.assistant.proactive

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.api.ScheduledTask

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class CronScheduleTest {
    private val canonicalCases = listOf(
        Triple("daily", CronSchedule.Daily("09:30"), "30 9 * * *"),
        Triple("weekdays", CronSchedule.Weekdays("09:30"), "30 9 * * 1-5"),
        Triple("one weekday", CronSchedule.Weekly("18:05", listOf(5)), "5 18 * * 5"),
        Triple("multiple weekdays", CronSchedule.Weekly("09:30", listOf(1, 3, 5)), "30 9 * * 1,3,5"),
        Triple("monthly day 28", CronSchedule.Monthly("00:00", 28), "0 0 28 * *"),
        Triple("monthly day 31", CronSchedule.Monthly("23:59", 31), "59 23 31 * *"),
    )

    @Test fun compilesAndParsesCanonicalRulesWithoutLosingInformation() {
        for ((name, rule, cron) in canonicalCases) {
            assertEquals("$name compile", cron, compileCronSchedule(rule))
            assertEquals("$name parse", rule, parseCronSchedule(cron))
            assertEquals("$name round-trip", cron, compileCronSchedule(parseCronSchedule(cron)!!))
        }
    }

    @Test fun normalizesNewMultiSelectionAndReadsSundayAsZeroOrSeven() {
        assertEquals("15 7 * * 1,3,7", compileCronSchedule(CronSchedule.Weekly("07:15", listOf(7, 3, 1, 3))))
        assertEquals(CronSchedule.Weekly("07:15", listOf(7)), parseCronSchedule("15 7 * * 0"))
        assertEquals(CronSchedule.Weekly("07:15", listOf(7)), parseCronSchedule("15 7 * * 7"))
        assertEquals(CronSchedule.Weekly("07:15", listOf(1, 7)), parseCronSchedule("15 7 * * 1,0"))
        assertNull("duplicate Sunday 0,7 stays custom", parseCronSchedule("0 9 * * 0,7"))
        assertNull("out-of-order Sunday 0,1 stays custom", parseCronSchedule("0 9 * * 0,1"))
    }

    @Test fun leavesNonCanonicalAndCustomExpressionsToTheRawEditor() {
        val customExpressions = listOf(
            "*/15 * * * *",
            "0 9,18 * * *",
            "0 9 1,15 * *",
            "0 9 * * 5,1",
            "0 9 * * 1,1",
            "0 9 * * MON",
            "0 9 * * 1-3",
            "0 9 * * 1-5/2",
            "0 9 1 * 1",
            "0 9 1 6 *",
            "@hourly",
            "@daily",
            "@weekly",
            "@monthly",
            "@yearly",
            "00 09 * * *",
            "0 09 * * *",
            "0 9 01 * *",
            "0 9 0 * *",
            "0 9 32 * *",
            "60 9 * * *",
            "0 24 * * *",
            "not a cron",
            "0 9 * *",
            "",
            "   ",
        )
        for (cron in customExpressions) {
            assertNull("expected null for custom/non-canonical '$cron'", parseCronSchedule(cron))
        }
    }

    @Test fun refusesIncompleteOrOutOfRangeStructuredRules() {
        val invalid = listOf(
            CronSchedule.Daily("") to "HH:MM",
            CronSchedule.Daily("24:00") to "HH:MM",
            CronSchedule.Daily("9:00") to "HH:MM",
            CronSchedule.Weekly("09:00", emptyList()) to "needs days",
            CronSchedule.Weekly("09:00", listOf(0)) to "needs days",
            CronSchedule.Weekly("09:00", listOf(8)) to "needs days",
            CronSchedule.Monthly("09:00", 0) to "day from 1 to 31",
            CronSchedule.Monthly("09:00", 32) to "day from 1 to 31",
        )
        for ((rule, expectedFragment) in invalid) {
            val failure = runCatching { compileCronSchedule(rule) }.exceptionOrNull()
            assertNotNull("expected failure for $rule", failure)
            assertTrue("expected '$expectedFragment' in '${failure!!.message}'", failure.message.orEmpty().contains(expectedFragment))
        }
    }

    @Test fun validatesMinimumRawCronSyntaxAlignedWithServer() {
        val valid = listOf(
            "0 9 * * 1-5",
            "*/15 8-18 * * 1,3,5",
            "0 9 * * MON",
            "@hourly",
            "@daily",
            "@midnight",
            "@weekly",
            "@monthly",
            "@yearly",
            "@annually",
            "@DAILY",
        )
        for (expr in valid) {
            assertNull("expected valid '$expr'", validateCronExpression(expr))
            assertTrue(isValidCronExpression(expr))
        }
        assertEquals(CronValidationError.Empty, validateCronExpression(""))
        assertEquals(CronValidationError.Empty, validateCronExpression("   "))
        assertEquals(CronValidationError.TimezonePrefix, validateCronExpression("TZ=UTC 0 9 * * *"))
        assertEquals(CronValidationError.TimezonePrefix, validateCronExpression("cron_tz=Asia/Shanghai 0 9 * * *"))
        assertEquals(CronValidationError.UnsupportedAlias, validateCronExpression("@every 15m"))
        assertEquals(CronValidationError.UnsupportedAlias, validateCronExpression("@bogus"))
        assertEquals(CronValidationError.UnsupportedAlias, validateCronExpression("@daily extra"))
        assertEquals(CronValidationError.FieldCount, validateCronExpression("0 9 * *"))
        assertEquals(CronValidationError.FieldCount, validateCronExpression("0 0 9 * * *"))
        assertEquals(CronValidationError.FieldCount, validateCronExpression("not a cron"))
        assertFalse(isValidCronExpression("0 9 * *"))
    }

    @Test fun localizedStructuredCronSummariesMatchEverydayWordsInEnZhAndJa() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val weekly = CronSchedule.Weekly("09:30", listOf(1, 3))
        val expected = mapOf(
            "en" to listOf(
                "Every day at 09:30",
                "Every weekday at 09:30",
                "Every Mon, Wed at 09:30",
                "On day 31 of every month at 09:30",
            ),
            "zh" to listOf(
                "每天 09:30",
                "每个工作日 09:30",
                "每周一、三 09:30",
                "每月 31 日 09:30",
            ),
            "ja" to listOf(
                "毎日09:30",
                "平日09:30",
                "毎週月・水曜日09:30",
                "毎月31日09:30",
            ),
        )
        for ((lang, want) in expected) {
            val config = Configuration(baseContext.resources.configuration).apply { setLocale(Locale.forLanguageTag(lang)) }
            val say = ProactiveText(baseContext.createConfigurationContext(config))
            val actual = listOf(
                say.cronScheduleSummary(CronSchedule.Daily("09:30")),
                say.cronScheduleSummary(CronSchedule.Weekdays("09:30")),
                say.cronScheduleSummary(weekly),
                say.cronScheduleSummary(CronSchedule.Monthly("09:30", 31)),
            )
            assertEquals("summaries in $lang", want, actual)
        }
    }

    @Test fun proactiveTextRendersStructuredAndCustomCronTasksWithoutFallingBackToOnce() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(baseContext.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val say = ProactiveText(baseContext.createConfigurationContext(config))
        val now = Instant.parse("2026-11-02T02:00:00Z")
        val zone = ZoneId.of("UTC")

        val structured = ScheduledTask(id = "c1", title = "Monthly", prompt = "Check", repeats = ScheduledTask.CRON, cron = "30 9 15 * *", enabled = true)
        assertEquals(TaskRepeat.Cron, structured.repeat)
        assertEquals("On day 15 of every month at 09:30", say.rule(structured, now, zone))

        val customRaw = ScheduledTask(id = "c2", title = "Custom", prompt = "Check", repeats = ScheduledTask.CRON, cron = "*/15 8-18 * * 1,3,5", enabled = true)
        assertEquals("*/15 8-18 * * 1,3,5", say.rule(customRaw, now, zone))

        val customDescribed = customRaw.copy(cronText = "Every 15 minutes")
        assertEquals("*/15 8-18 * * 1,3,5 · Every 15 minutes", say.rule(customDescribed, now, zone))
    }
}
