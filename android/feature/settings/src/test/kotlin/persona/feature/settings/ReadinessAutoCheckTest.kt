package persona.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import persona.core.contracts.Machine
import persona.core.contracts.Session
import persona.core.contracts.api.SessionsRepository
import persona.core.designsystem.AppStyleStore
import persona.core.designsystem.LocalAppStyleStore
import persona.core.designsystem.LocalWindowLayout
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.SidebarLayout
import persona.core.designsystem.WindowLayout

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h1200dp-xhdpi")
class ReadinessAutoCheckTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val sessions = object : SessionsRepository {
        override val machines = MutableStateFlow(emptyList<Machine>())
        override val sessions = MutableStateFlow(emptyList<Session>())
        override suspend fun refresh() = Unit
    }

    @Before fun clearPrefs() {
        context.getSharedPreferences("settings-readiness", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("persona-appearance", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun text(id: Int) = rule.activity.getString(id)

    @Test fun partitionReadinessItemsDefersBatteryAndVendorOnlyDuringOnboarding() {
        val sample = listOf(
            ReadyItem("notifications", "Notifications", "", false, emptyList()),
            ReadyItem("battery", "Battery", "", false, emptyList()),
            ReadyItem("background", "Background", "", true, emptyList()),
            ReadyItem("channel:alerts", "Alerts", "", true, emptyList()),
            ReadyItem("autostart:Android", "Autostart", "", null, emptyList()),
            ReadyItem("local-network", "Local network", "", true, emptyList()),
        )
        val (onboardingPrimary, onboardingDeferred) = partitionReadinessItems(sample, notificationsOnly = false, backgroundOnly = false)
        assertEquals(listOf("notifications", "channel:alerts", "local-network"), onboardingPrimary.map { it.id })
        assertEquals(listOf("battery", "background", "autostart:Android"), onboardingDeferred.map { it.id })

        val (notifyPrimary, notifyDeferred) = partitionReadinessItems(sample, notificationsOnly = true, backgroundOnly = false)
        assertEquals(listOf("notifications", "channel:alerts"), notifyPrimary.map { it.id })
        assertTrue(notifyDeferred.isEmpty())

        val (bgPrimary, bgDeferred) = partitionReadinessItems(sample, notificationsOnly = false, backgroundOnly = true)
        assertEquals(sample.map { it.id }, bgPrimary.map { it.id })
        assertTrue(bgDeferred.isEmpty())
    }

    @Test fun onboardingReadinessPrioritizesNotificationsAutoVerifiesOsStateAndHasNoMarkDone() {
        val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
        val pm = shadowOf(context.getSystemService(PowerManager::class.java))
        nm.setNotificationsEnabled(false)
        pm.setIgnoringBatteryOptimizations(context.packageName, false)

        rule.setContent {
            PersonaTheme(reduceMotion = true) {
                ReadinessScreen(sessions, notificationsOnly = false, onDiagnostics = {}, onDone = {})
            }
        }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag("readiness-item-notifications").fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitForIdle()

        // Notifications card is visible upfront and shows Needs setup; battery/autostart wait behind disclosure.
        rule.onNode(hasTestTag("readiness-item-notifications") and hasAnyDescendant(hasText(text(R.string.settings_ready_needs_setup)))).assertExists()
        rule.onAllNodesWithTag("readiness-item-battery").assertCountEquals(0)
        rule.onNodeWithTag("readiness-background-toggle").assertExists()
        rule.onAllNodes(hasText("Mark done") and hasClickAction()).assertCountEquals(0)

        // Granting notifications in OS and resuming automatically clears Notifications to Done.
        nm.setNotificationsEnabled(true)
        pm.setIgnoringBatteryOptimizations(context.packageName, true)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag("readiness-item-notifications") and hasAnyDescendant(hasText(text(R.string.settings_ready_satisfied))))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Expanding background settings reveals OS-verified Battery (now Done) and vendor guidance without Mark done.
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("readiness-background-toggle"))
        rule.onNodeWithTag("readiness-background-toggle").performClick()
        rule.waitForIdle()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("readiness-item-battery"))
        rule.onNode(hasTestTag("readiness-item-battery") and hasAnyDescendant(hasText(text(R.string.settings_ready_satisfied)))).assertExists()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("readiness-item-task-lock"))
        rule.onNode(hasTestTag("readiness-item-task-lock") and hasAnyDescendant(hasText(text(R.string.settings_ready_optional_guide)))).assertExists()
        rule.onAllNodes(hasText("Mark done") and hasClickAction()).assertCountEquals(0)
    }

    @Test fun appearanceSidebarOptionsReflectsRegularWindowAutoMergedAndPersistsExplicitChoice() {
        val store = AppStyleStore(context)
        assertNull(store.sidebarChoice.value)
        rule.setContent {
            PersonaTheme(reduceMotion = true) {
                CompositionLocalProvider(
                    LocalAppStyleStore provides store,
                    LocalWindowLayout provides WindowLayout(expanded = true, regular = true),
                ) {
                    AppearanceSettings(Modifier.verticalScroll(rememberScrollState()))
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(text(R.string.settings_sidebar_merged)).performScrollTo().assertIsSelected()
        rule.onNodeWithText(text(R.string.settings_sidebar_separate)).assertIsNotSelected()
        rule.onNodeWithTag("settings-sidebar-auto-hint").assertExists()

        // Explicit choice persists and hides the automatic-default caption.
        rule.onNodeWithText(text(R.string.settings_sidebar_separate)).performClick()
        rule.waitForIdle()
        assertEquals(SidebarLayout.Separate, store.sidebarChoice.value)
        rule.onNodeWithText(text(R.string.settings_sidebar_separate)).assertIsSelected()
        rule.onAllNodesWithTag("settings-sidebar-auto-hint").assertCountEquals(0)
    }
}
