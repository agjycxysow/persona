package persona.feature.settings

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.designsystem.AppStyle
import persona.core.designsystem.AppStyleStore
import persona.core.designsystem.LocalAppStyleStore
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.SidebarIconMode
import java.util.Locale

/**
 * Settings › Appearance › Sidebar icons (#10822): segmented control rendering, persistence across
 * Monochrome / Colored, and tri-locale Settings search discovery.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h2400dp")
class AppearanceSidebarIconsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun prefs() = rule.activity.getSharedPreferences("persona-appearance", Context.MODE_PRIVATE)

    @Before
    @After
    fun clearPrefs() {
        prefs().edit().clear().commit()
    }

    @Test fun appearanceSettingsTogglesSidebarIconsAcrossAllThreeStylesAndPersists() {
        val store = AppStyleStore(rule.activity)
        var style by mutableStateOf(AppStyle.Glass)
        rule.setContent {
            CompositionLocalProvider(LocalAppStyleStore provides store) {
                PersonaTheme(style = style, reduceMotion = true) {
                    AppearanceSettings(Modifier.verticalScroll(rememberScrollState()))
                }
            }
        }
        rule.waitForIdle()

        for (s in AppStyle.entries) {
            rule.runOnIdle { style = s }
            rule.waitForIdle()
            rule.onNodeWithText("Sidebar icons").performScrollTo().assertExists()
            rule.onNodeWithTag("settings-sidebar-icons").performScrollTo().assertExists()
            rule.onNodeWithText("Monochrome").assertExists()
            rule.onNodeWithText("Colored").assertExists()
        }

        assertEquals(SidebarIconMode.Monochrome, store.sidebarIconMode.value)
        assertFalse(prefs().contains("sidebar_icons"))

        rule.onNodeWithText("Colored").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(SidebarIconMode.Colored, store.sidebarIconMode.value)
        assertEquals(SidebarIconMode.Colored, AppStyleStore(rule.activity).sidebarIconMode.value)

        rule.onNodeWithText("Monochrome").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(SidebarIconMode.Monochrome, store.sidebarIconMode.value)
        assertFalse(prefs().contains("sidebar_icons"))
        assertEquals(SidebarIconMode.Monochrome, AppStyleStore(rule.activity).sidebarIconMode.value)
    }

    @Test fun settingsSearchFindsAppearanceBySidebarIconQueriesInAllThreeLocales() {
        val queriesByLocale = mapOf(
            "en" to listOf("Sidebar icons", "Monochrome", "Colored"),
            "zh-CN" to listOf("侧栏图标", "单色", "彩色"),
            "ja" to listOf("サイドバーのアイコン", "モノクロ", "カラー"),
        )
        for ((tag, queries) in queriesByLocale) {
            val config = Configuration(rule.activity.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(tag))
            }
            val res = rule.activity.createConfigurationContext(config).resources
            val title = res.getString(R.string.settings_style_title)
            val aliases = res.getString(R.string.settings_search_appearance_aliases)
            for (query in queries) {
                assertTrue(
                    "$tag: query '$query' must find Appearance ('$title')",
                    settingsSearchMatches(query, title, aliases = aliases),
                )
            }
        }
    }
}
