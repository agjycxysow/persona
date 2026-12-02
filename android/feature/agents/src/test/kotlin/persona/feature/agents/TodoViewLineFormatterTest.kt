package persona.feature.agents

import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.JsonCodec
import persona.core.contracts.generated.OwnerAsk
import persona.core.contracts.generated.OwnerAskHome
import persona.core.contracts.generated.OwnerAskKind
import persona.core.contracts.generated.TodoLine
import persona.core.contracts.generated.TodoLineArg
import persona.core.contracts.generated.TodoLineKey
import persona.core.contracts.generated.TodoSummary

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class TodoViewLineFormatterTest {
    private val now = Instant.parse("2026-11-10T12:00:00Z")

    private fun resourcesFor(locale: Locale) =
        ApplicationProvider.getApplicationContext<android.content.Context>()
            .createConfigurationContext(Configuration().apply { setLocale(locale) })
            .resources

    @Test
    fun allKnownLineKeysFormatAcrossEnZhJaAndUnknownReturnsNull() {
        val locales = listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.JAPANESE)
        val sampleArgs = mapOf(
            TodoLineArg.ERROR to "Desk Mac is offline",
            TodoLineArg.RUN to "Travel Planner",
            TodoLineArg.TEXT to "Which option?",
            TodoLineArg.RECOMMEND to "Option A",
            TodoLineArg.DEFAULT_AT to "2026-11-13T09:00:00Z",
            TodoLineArg.REASON to "Waiting on partner",
            TodoLineArg.UNTIL to "2026-11-15T09:00:00Z",
            TodoLineArg.RESETS_AT to "2026-11-10T15:00:00Z",
            TodoLineArg.ON to "agent",
            TodoLineArg.AT to "2026-11-09T10:00:00Z",
            TodoLineArg.BY to "auto",
        )
        for (locale in locales) {
            val res = resourcesFor(locale)
            for (key in TodoLineKey.ALL) {
                val formatted = formatTodoViewLine(
                    res = res,
                    line = TodoLine(key = key.raw, args = sampleArgs),
                    since = "2026-11-10T09:00:00Z",
                    closedReason = "Completed automatically",
                    asks = emptyList(),
                    canWait = false,
                    supervisorHandling = false,
                    now = now,
                    zone = ZoneOffset.UTC,
                    locale = locale,
                )
                assertNotNull("Expected non-null line for ${key.raw} in $locale", formatted)
                assertTrue("Expected non-blank line for ${key.raw} in $locale", formatted!!.joined().isNotBlank())
            }
            assertNull(
                formatTodoViewLine(
                    res = res,
                    line = TodoLine(key = "future_line_key"),
                    since = null,
                    closedReason = null,
                    asks = emptyList(),
                    canWait = false,
                    supervisorHandling = false,
                    now = now,
                    zone = ZoneOffset.UTC,
                    locale = locale,
                )
            )
        }
    }

    @Test
    fun stepPrefixIsPrependedOnceAndAskKindFallbackApplies() {
        val res = resourcesFor(Locale.ENGLISH)
        val stepLine = formatTodoViewLine(
            res = res,
            line = TodoLine(
                key = TodoLineKey.Decision.raw,
                args = mapOf(TodoLineArg.STEP to "Ryokan", TodoLineArg.TEXT to "Which of 3?"),
            ),
            since = null,
            closedReason = null,
            asks = emptyList(),
            canWait = false,
            supervisorHandling = false,
            now = now,
            zone = ZoneOffset.UTC,
            locale = Locale.ENGLISH,
        )
        assertEquals("Ryokan${TodoViewSeparator}Which of 3?", stepLine?.lead)

        val planAsk = OwnerAsk(id = "run:m1/s1@t", kind = OwnerAskKind.PLAN, home = OwnerAskHome.RUN)
        val askLine = formatTodoViewLine(
            res = res,
            line = TodoLine(key = TodoLineKey.AgentAsks.raw, args = mapOf(TodoLineArg.RUN to "Builder")),
            since = null,
            closedReason = null,
            asks = listOf(planAsk),
            canWait = false,
            supervisorHandling = false,
            now = now,
            zone = ZoneOffset.UTC,
            locale = Locale.ENGLISH,
        )
        assertEquals("Builder needs you", askLine?.lead)
        assertEquals("Plan awaiting approval", askLine?.rest)
    }

    @Test
    fun everyFixtureLineInTodoViewJsonFormatsCleanly() {
        val root = File(System.getProperty("persona.repo.root"))
        val file = File(root, "spec/fixtures/todo-view/todo_view.json")
        val cases = JsonCodec.parseToJsonElement(file.readText()).jsonObject.getValue("cases").jsonArray
        val res = resourcesFor(Locale.ENGLISH)
        var checked = 0
        for (entry in cases) {
            val obj = entry.jsonObject
            val caseName = obj.getValue("name").jsonPrimitive.content
            val caseNow = Instant.parse(obj.getValue("input").jsonObject.getValue("now").jsonPrimitive.content)
            val view = JsonCodec.decodeFromJsonElement<TodoSummary>(
                obj.getValue("expected").jsonObject.getValue("view")
            )
            val line = view.line ?: continue
            val formatted = formatTodoViewLine(
                res = res,
                line = line,
                since = view.since,
                closedReason = null,
                asks = view.asks.orEmpty(),
                canWait = view.canWait == true,
                supervisorHandling = false,
                now = caseNow,
                zone = ZoneOffset.UTC,
                locale = Locale.ENGLISH,
            )
            assertNotNull("$caseName failed to format ${line.key}", formatted)
            assertTrue("$caseName produced blank text", formatted!!.joined().isNotBlank())
            checked++
        }
        assertTrue("Expected at least 50 fixture lines formatted, got $checked", checked >= 50)
    }
}
