package persona.core.designsystem

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SidebarLayoutStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun resetPreferences() {
        context.getSharedPreferences("persona-appearance", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun unsetAndUnknownValuesAutoSelectMergedOnRegularWindowsAndSeparateOnCompact() {
        assertEquals(SidebarLayout.Merged, SidebarLayout.effective(picked = null, regular = true))
        assertEquals(SidebarLayout.Separate, SidebarLayout.effective(picked = null, regular = false))
        assertEquals(SidebarLayout.Separate, SidebarLayout.effective(picked = SidebarLayout.Separate, regular = true))
        assertEquals(SidebarLayout.Merged, SidebarLayout.effective(picked = SidebarLayout.Merged, regular = false))

        val fresh = AppStyleStore(context)
        assertNull(fresh.sidebarChoice.value)
        assertEquals(SidebarLayout.Merged, fresh.effectiveSidebar(regular = true))
        assertEquals(SidebarLayout.Separate, fresh.effectiveSidebar(regular = false))
        assertEquals(SidebarLayout.Separate, fresh.sidebar.value)

        val prefs = context.getSharedPreferences("persona-appearance", Context.MODE_PRIVATE)
        prefs.edit().putString("sidebar-layout", "unknown").commit()
        val unknown = AppStyleStore(context)
        assertNull(unknown.sidebarChoice.value)
        assertEquals(SidebarLayout.Merged, unknown.effectiveSidebar(regular = true))
        assertEquals(SidebarLayout.Separate, unknown.effectiveSidebar(regular = false))
    }

    @Test fun explicitChoicesPersistAndOverrideAutoDefaultsAtEveryWindowSize() {
        val store = AppStyleStore(context)
        store.setSidebar(SidebarLayout.Merged)
        assertEquals(SidebarLayout.Merged, store.sidebarChoice.value)
        assertEquals(SidebarLayout.Merged, store.effectiveSidebar(regular = false))
        assertEquals(SidebarLayout.Merged, store.effectiveSidebar(regular = true))
        assertEquals(SidebarLayout.Merged, store.sidebar.value)

        val reopened = AppStyleStore(context)
        assertEquals(SidebarLayout.Merged, reopened.sidebarChoice.value)
        assertEquals(SidebarLayout.Merged, reopened.effectiveSidebar(regular = false))

        reopened.setSidebar(SidebarLayout.Separate)
        assertEquals(SidebarLayout.Separate, reopened.sidebarChoice.value)
        assertEquals(SidebarLayout.Separate, reopened.effectiveSidebar(regular = true))
        assertEquals(SidebarLayout.Separate, AppStyleStore(context).effectiveSidebar(regular = true))

        reopened.clearSidebarChoice()
        assertNull(reopened.sidebarChoice.value)
        assertEquals(SidebarLayout.Merged, reopened.effectiveSidebar(regular = true))
        assertEquals(SidebarLayout.Separate, reopened.effectiveSidebar(regular = false))
    }
}
