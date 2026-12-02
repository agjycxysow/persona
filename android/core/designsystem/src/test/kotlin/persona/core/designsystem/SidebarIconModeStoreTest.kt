package persona.core.designsystem

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SidebarIconModeStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun prefs() = context.getSharedPreferences("persona-appearance", Context.MODE_PRIVATE)

    @Before fun resetPreferences() {
        prefs().edit().clear().commit()
    }

    @Test fun defaultsToMonochromeWithoutWritingPreferenceKey() {
        assertEquals(SidebarIconMode.Monochrome, SidebarIconMode.fromKey(null))
        assertEquals(SidebarIconMode.Monochrome, SidebarIconMode.fromKey("monochrome"))
        assertEquals(SidebarIconMode.Colored, SidebarIconMode.fromKey("colored"))
        assertEquals(SidebarIconMode.Monochrome, SidebarIconMode.fromKey("unknown"))

        val fresh = AppStyleStore(context)
        assertEquals(SidebarIconMode.Monochrome, fresh.sidebarIconMode.value)
        assertFalse("default Monochrome must not write a preference key", prefs().contains("sidebar_icons"))
    }

    @Test fun coloredPersistsAndReturningToMonochromeClearsStoredKey() {
        val store = AppStyleStore(context)
        store.setSidebarIconMode(SidebarIconMode.Colored)
        assertEquals(SidebarIconMode.Colored, store.sidebarIconMode.value)
        assertEquals("colored", prefs().getString("sidebar_icons", null))
        assertEquals(SidebarIconMode.Colored, AppStyleStore(context).sidebarIconMode.value)

        store.setSidebarIconMode(SidebarIconMode.Monochrome)
        assertEquals(SidebarIconMode.Monochrome, store.sidebarIconMode.value)
        assertFalse("switching back to Monochrome must remove stored key", prefs().contains("sidebar_icons"))
        assertEquals(SidebarIconMode.Monochrome, AppStyleStore(context).sidebarIconMode.value)
    }

    @Test fun unknownOrCorruptStoredValuesFallBackToMonochrome() {
        prefs().edit().putString("sidebar_icons", "rainbow").commit()
        assertEquals(SidebarIconMode.Monochrome, AppStyleStore(context).sidebarIconMode.value)

        prefs().edit().putBoolean("sidebar_icons", true).commit()
        assertTrue(prefs().contains("sidebar_icons"))
        assertEquals(SidebarIconMode.Monochrome, AppStyleStore(context).sidebarIconMode.value)
    }
}
