package persona.feature.agents

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import persona.core.contracts.JsonCodec
import persona.core.contracts.Machine
import persona.core.contracts.Session
import persona.core.designsystem.AppStyle
import persona.core.designsystem.HomeChrome
import persona.core.designsystem.LocalHomeChrome
import persona.core.designsystem.PersonaTheme
import persona.core.domain.sort.AgentGrouping
import persona.core.domain.sort.AgentQuickFilter
import java.io.File

/**
 * By Status from the manager's five-phase view (`Session.view`, #15397 P5c): every phase with its reason, frozen `state`
 * fields that disagree with it, and the Needs you filter, which shows only the rows the manager counts. Every style,
 * light and dark. PNGs in `build/agent-view-shots/` (or `-Dpersona.shots=<dir>`).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w400dp-h1400dp-xhdpi")
class AgentViewShotsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val sessions = listOf(
        """"session_id":"export","title":"Approve the export","state":"needs_you","last_text":"Overwrite the old archive?",
           "view":{"phase":"needs_you","reason":{"kind":"terminal_dialog"},"counted":true,"rank":0}""",
        """"session_id":"notes","title":"Tidy the meeting notes","state":"needs_you","pending_interactions":2,"last_text":"Two edits to review.",
           "view":{"phase":"needs_you","reason":{"kind":"cards","n":2,"held":true},"rank":1}""",
        """"session_id":"calendar","title":"Sync the calendar","state":"idle","status":"interrupted","last_text":"Copied 40 of 120 events.",
           "view":{"phase":"error","reason":{"kind":"restart_interrupted","resumable":true},"rank":10}""",
        """"session_id":"limit","title":"Draft the newsletter","state":"unread","turn_error":"Usage limit reached","turn_error_kind":"usage_limit",
           "last_text":"Second section drafted.","view":{"phase":"error","reason":{"kind":"usage_limit"},"rank":10}""",
        """"session_id":"login","title":"Fix the login bug","state":"working","last_text":"Updating the retry logic.",
           "view":{"phase":"working","reason":{"kind":"turn"},"rank":20}""",
        """"session_id":"ci","title":"Watch the CI run","state":"working","background_working":true,"background_waiting":true,
           "last_text":"Waiting for the build.","view":{"phase":"working","reason":{"kind":"background","waiting":true},"rank":22}""",
        """"session_id":"summary","title":"Summarize the logs","state":"unread","last_text":"Three errors, all from the cache.",
           "view":{"phase":"done","reason":{"kind":"unseen"},"rank":30}""",
        """"session_id":"meeting","title":"Plan the team meeting","state":"idle","awaits_reply":true,"asks":"Does Tuesday work?",
           "last_text":"Does Tuesday work?","view":{"phase":"done","reason":{"kind":"asks","question":"Does Tuesday work?"},"rank":31}""",
        """"session_id":"docs","title":"Update the docs","state":"idle","last_text":"The guide is updated.",
           "view":{"phase":"idle","reason":{"kind":"seen"},"rank":40}""",
    ).map {
        JsonCodec.decodeFromString(Session.serializer(),
            """{"machine_id":"box","cwd":"/code/app","agent":"claude",$it,"updated_at":"2026-01-01T00:00:00Z"}""")
    }

    @Test fun everyStyle() {
        val model = agentsModel(sessions, listOf(Machine("box", "Example computer", online = true)))
        var style by mutableStateOf(AppStyle.Glass)
        var dark by mutableStateOf(false)
        rule.setContent {
            PersonaTheme(darkTheme = dark, reduceMotion = true, style = style) {
                CompositionLocalProvider(LocalHomeChrome provides HomeChrome(emptyList(), "Agents", onSelect = {}, leading = {})) {
                    AgentsScreen(model, NoNavigation, AgentsMetadata())
                }
            }
        }
        rule.waitUntil(5_000) { model.page.value.loaded }
        val out = File(System.getProperty("persona.shots") ?: "build/agent-view-shots").also { it.mkdirs() }
        fun save(name: String) {
            rule.waitForIdle()
            val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
            File(out, "$name-${style.name.lowercase()}-${if (dark) "dark" else "light"}.png").outputStream()
                .use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        for (s in AppStyle.entries) for (d in listOf(false, true)) {
            rule.runOnIdle { style = s; dark = d; model.filter(AgentQuickFilter.All); model.grouping(AgentGrouping.State) }
            save("by-status")
            rule.runOnIdle { model.filter(AgentQuickFilter.NeedsYou) }
            save("needs-you")
        }
    }
}
