package persona.platform.shortcuts

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.designsystem.PersonaState
import persona.core.designsystem.renderPersonaFaceBitmap

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class MainChatWidgetBitmapCacheTest {
    private val ringLight = Color(0xFFD97706)
    private val ringDark = Color(0xFFF59E0B)

    @Test
    fun reusesSameBitmapInstanceForIdenticalRenderKey() {
        var renderCount = 0
        val cache = MainChatFaceBitmapCache(maxEntries = 8) { state, sizePx, dark, ring, density, compact ->
            renderCount += 1
            renderPersonaFaceBitmap(state, sizePx, dark, ring, density, compact)
        }

        val first = cache.get(PersonaState.Idle, sizePx = 72, dark = false, needsYouRing = ringLight, density = 3f, compact = true)
        val second = cache.get(PersonaState.Idle, sizePx = 72, dark = false, needsYouRing = ringLight, density = 3f, compact = true)

        assertSame(first, second)
        assertEquals(1, renderCount)
        assertEquals(1, cache.size())
    }

    @Test
    fun returnsNewBitmapWhenAnyRenderParameterChanges() {
        val cache = MainChatFaceBitmapCache(maxEntries = 12)
        val base = cache.get(PersonaState.Idle, sizePx = 72, dark = false, needsYouRing = ringLight, density = 3f, compact = true)
        val diffState = cache.get(PersonaState.NeedsYou, sizePx = 72, dark = false, needsYouRing = ringLight, density = 3f, compact = true)
        val diffSize = cache.get(PersonaState.Idle, sizePx = 96, dark = false, needsYouRing = ringLight, density = 3f, compact = true)
        val diffDark = cache.get(PersonaState.Idle, sizePx = 72, dark = true, needsYouRing = ringLight, density = 3f, compact = true)
        val diffRing = cache.get(PersonaState.Idle, sizePx = 72, dark = false, needsYouRing = ringDark, density = 3f, compact = true)
        val diffCompact = cache.get(PersonaState.Idle, sizePx = 72, dark = false, needsYouRing = ringLight, density = 3f, compact = false)

        assertNotSame(base, diffState)
        assertNotSame(base, diffSize)
        assertNotSame(base, diffDark)
        assertNotSame(base, diffRing)
        assertNotSame(base, diffCompact)
        assertEquals(6, cache.size())
    }

    @Test
    fun evictsLeastRecentlyUsedEntriesBeyondBoundedCapacity() {
        val capacity = 8
        val cache = MainChatFaceBitmapCache(maxEntries = capacity)
        val created = ArrayList<Bitmap>()

        for (i in 0 until capacity) {
            created += cache.get(PersonaState.Idle, sizePx = 40 + i, dark = false, needsYouRing = ringLight)
        }
        assertEquals(capacity, cache.size())

        // Touch index 0 so index 1 becomes the least recently used entry.
        val touchedZero = cache.get(PersonaState.Idle, sizePx = 40, dark = false, needsYouRing = ringLight)
        assertSame(created[0], touchedZero)

        // Insert two more entries to trigger eviction of index 1 and index 2.
        cache.get(PersonaState.Idle, sizePx = 100, dark = false, needsYouRing = ringLight)
        cache.get(PersonaState.Idle, sizePx = 101, dark = false, needsYouRing = ringLight)
        assertEquals(capacity, cache.size())

        // Touched index 0 is still cached; evicted index 1 produces a fresh bitmap.
        assertSame(created[0], cache.get(PersonaState.Idle, sizePx = 40, dark = false, needsYouRing = ringLight))
        assertNotSame(created[1], cache.get(PersonaState.Idle, sizePx = 41, dark = false, needsYouRing = ringLight))
        assertEquals(capacity, cache.size())
    }

    @Test
    fun neverReturnsRecycledBitmap() {
        val cache = MainChatFaceBitmapCache(maxEntries = 8)
        val original = cache.get(PersonaState.Working, sizePx = 64, dark = true, needsYouRing = ringDark)
        original.recycle()

        val replacement = cache.get(PersonaState.Working, sizePx = 64, dark = true, needsYouRing = ringDark)
        assertNotSame(original, replacement)
        assertFalse(replacement.isRecycled)
    }
}
