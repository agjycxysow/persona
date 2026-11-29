package persona.core.designsystem

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class UndoToastTest {
    private val undo = FeedbackAction("Undo") {}

    @Test fun anActionHasAtLeastEightSeconds() {
        assertEquals(8_000L, toastMillis(FeedbackNotice("Done", undo)))
        assertEquals(8_000L, toastMillis(FeedbackNotice("Done", undo, durationMillis = 100L)))
        assertEquals(10_000L, toastMillis(FeedbackNotice("Done", undo, durationMillis = 10_000L)))
        assertEquals(2_500L, toastMillis(FeedbackNotice("Copied")))
    }

    @Test fun accessibilityFocusPausesAndResumesTheRemainingTime() {
        val toast = Rect(10, 20, 210, 72)
        val action = Rect(170, 19, 211, 73)
        val elsewhere = Rect(0, 73, 220, 300)
        val clock = ToastClock(UndoToastMillis)
        assertTrue(screenReaderFocusOnToast(action, toast))
        assertFalse(screenReaderFocusOnToast(elsewhere, toast))
        assertFalse(screenReaderFocusOnToast(null, toast))
        clock.advance(2_000L, held = false)
        clock.advance(60_000L, held = screenReaderFocusOnToast(action, toast))
        assertFalse(clock.done)
        assertEquals(6_000L, clock.remaining)
        clock.advance(5_999L, held = false)
        assertEquals(1L, clock.nextStep())
        clock.advance(1L, held = false)
        assertTrue(clock.done)
    }
}
