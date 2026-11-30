package persona.core.designsystem

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Base64

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-w400dp-h900dp-xhdpi")
class ViewerImageDecodeTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun onlyGifAndWebpChooseAnimatedDecodingUnlessMotionIsReduced() {
        assertEquals(ViewerImageDecode.Animated, viewerImageDecode(GIF_2_FRAMES, reduceMotion = false))
        assertEquals(ViewerImageDecode.Static, viewerImageDecode(GIF_2_FRAMES, reduceMotion = true))

        val webp = encodeStillWebp(16, 16)
        assertEquals(ViewerImageDecode.Animated, viewerImageDecode(webp, reduceMotion = false))
        assertEquals(ViewerImageDecode.Static, viewerImageDecode(webp, reduceMotion = true))

        val png = encodePng(16, 16, Color.BLUE)
        assertEquals(ViewerImageDecode.Static, viewerImageDecode(png, reduceMotion = false))
        assertEquals(ViewerImageDecode.Static, viewerImageDecode(png, reduceMotion = true))
    }

    @Test
    fun animatedGifDecodesIntoAnimatedDrawableAndReducedMotionDecodesStaticFrame() {
        val animated = decodeViewerPicture(GIF_2_FRAMES, maxSide = 2048, reduceMotion = false)
        assertTrue("Expected Animated decode for 2-frame GIF", animated is DecodedViewerPicture.Animated)
        val drawable = (animated as DecodedViewerPicture.Animated).drawable
        drawable.start()
        assertTrue(drawable.isRunning)
        drawable.stop()

        val reduced = decodeViewerPicture(GIF_2_FRAMES, maxSide = 2048, reduceMotion = true)
        assertTrue("Expected Static decode when reduceMotion is true", reduced is DecodedViewerPicture.Static)
    }

    @Test
    fun staticWebpFallsBackToStaticBitmap() {
        val stillWebp = encodeStillWebp(24, 16)
        val decoded = decodeViewerPicture(stillWebp, maxSide = 2048, reduceMotion = false)
        assertTrue("Expected static WebP to fall back to Static bitmap", decoded is DecodedViewerPicture.Static)
        assertEquals(24, decoded.width)
        assertEquals(16, decoded.height)
    }

    @Test
    fun largeAnimatedGifAppliesTargetSampleSizeDownsampling() {
        val largeGif = buildTwoFrameGif(width = 512, height = 512)
        val decoded = decodeViewerPicture(largeGif, maxSide = 128, reduceMotion = false)
        assertTrue(decoded is DecodedViewerPicture.Animated)
        val anim = decoded as DecodedViewerPicture.Animated
        assertEquals(4, anim.sampleSize)
        assertTrue("Expected downsampled width <= 128, got ${anim.width}", anim.width <= 128)
        assertTrue("Expected downsampled height <= 128, got ${anim.height}", anim.height <= 128)
    }

    @Test
    fun imageViewerOpensAtInitialIndexSwipesAcrossGalleryAndRespectsReduceMotionForGif() {
        val png1 = encodePng(64, 48, Color.RED)
        val png3 = encodePng(64, 48, Color.GREEN)
        val images = listOf(
            ViewerImage("img-1", "first.png") { png1 },
            ViewerImage("img-2", "loop.gif") { GIF_2_FRAMES },
            ViewerImage("img-3", "third.png") { png3 },
        )
        var reduceMotion by mutableStateOf(false)
        var dismissed = false

        rule.setContent {
            PersonaTheme(reduceMotion = reduceMotion) {
                Box(Modifier.size(400.dp, 800.dp)) {
                    ImageViewer(
                        images = images,
                        initialIndex = 1,
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }

        rule.waitUntil(10_000) {
            runCatching { rule.onNodeWithContentDescription("loop.gif").assertExists(); true }.getOrDefault(false)
        }
        rule.onNodeWithText("2 / 3").assertExists()

        // Toggle reduceMotion live: viewer switches cleanly without crashing and keeps the page.
        reduceMotion = true
        rule.waitForIdle()
        rule.waitUntil(10_000) {
            runCatching { rule.onNodeWithContentDescription("loop.gif").assertExists(); true }.getOrDefault(false)
        }
        reduceMotion = false
        rule.waitForIdle()

        // Swipe left to 3 / 3, then swipe right back to 2 / 3 and 1 / 3.
        rule.onNodeWithContentDescription("loop.gif").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("3 / 3").assertExists()
        rule.waitUntil(10_000) {
            runCatching { rule.onNodeWithContentDescription("third.png").assertExists(); true }.getOrDefault(false)
        }

        rule.onNodeWithContentDescription("third.png").performTouchInput { swipeRight() }
        rule.waitForIdle()
        rule.onNodeWithText("2 / 3").assertExists()

        rule.onNodeWithContentDescription("loop.gif").performTouchInput { swipeRight() }
        rule.waitForIdle()
        rule.onNodeWithText("1 / 3").assertExists()

        assertFalse(dismissed)
        rule.onNodeWithContentDescription("关闭").performClick()
        rule.waitForIdle()
        assertTrue(dismissed)
    }

    companion object {
        val GIF_2_FRAMES: ByteArray = Base64.getDecoder().decode(
            "R0lGODlhAQABAIAAAAAAAP///yH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAAQABAAACAkQBACH5BAAKAAAALAAAAAABAAEAAAICTAEAOw==",
        )

        private fun encodePng(w: Int, h: Int, color: Int): ByteArray {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(color)
            return ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                bmp.recycle()
                out.toByteArray()
            }
        }

        private fun encodeStillWebp(w: Int, h: Int): ByteArray {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.MAGENTA)
            return ByteArrayOutputStream().use { out ->
                @Suppress("DEPRECATION")
                val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                bmp.compress(format, 90, out)
                bmp.recycle()
                out.toByteArray()
            }
        }

        /** Minimal valid 2-frame GIF89a with custom canvas dimensions and two 1x1 local frames at (0,0). */
        private fun buildTwoFrameGif(width: Int, height: Int): ByteArray {
            val out = ByteArrayOutputStream()
            fun le16(v: Int) {
                out.write(v and 0xFF)
                out.write((v ushr 8) and 0xFF)
            }
            // Header + Logical Screen Descriptor (2-color GCT)
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            le16(width)
            le16(height)
            out.write(0x80) // GCT flag = 1, 2 colors
            out.write(0x00)
            out.write(0x00)
            // GCT: black, white
            out.write(byteArrayOf(0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
            // NETSCAPE2.0 loop extension
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))

            fun frame(colorIndex: Int) {
                // GCE: 100ms delay
                out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x00, 0x0A, 0x00, 0x00, 0x00))
                // Image Descriptor: 1x1 at (0,0)
                out.write(0x2C)
                le16(0); le16(0); le16(1); le16(1)
                out.write(0x00)
                // LZW min code size = 2, 1 pixel
                out.write(0x02)
                out.write(0x02)
                out.write(if (colorIndex == 0) 0x44 else 0x4C)
                out.write(0x01)
                out.write(0x00)
            }
            frame(0)
            frame(1)
            out.write(0x3B) // Trailer
            return out.toByteArray()
        }
    }
}
