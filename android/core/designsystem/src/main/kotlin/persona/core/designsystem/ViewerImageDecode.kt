package persona.core.designsystem

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** How [ImageViewer] decodes a picture, aligned with file preview's GIF/WebP policy (#18429). */
internal enum class ViewerImageDecode {
    /** One downsampled frame: still formats, static WebP fallback, and all formats when motion is reduced. */
    Static,

    /** Animated frames from Android's [ImageDecoder], sampled within the viewer's pixel budget. */
    Animated,
}

internal fun viewerImageDecode(bytes: ByteArray, reduceMotion: Boolean): ViewerImageDecode {
    if (reduceMotion) return ViewerImageDecode.Static
    return when (ImageMath.sniffMime(bytes, fallback = "")) {
        "image/gif", "image/webp" -> ViewerImageDecode.Animated
        else -> ViewerImageDecode.Static
    }
}

internal sealed interface DecodedViewerPicture {
    val width: Int
    val height: Int

    class Static(val bitmap: Bitmap) : DecodedViewerPicture {
        override val width: Int get() = bitmap.width
        override val height: Int get() = bitmap.height
    }

    class Animated(val drawable: AnimatedImageDrawable, val sampleSize: Int) : DecodedViewerPicture {
        override val width: Int get() = drawable.intrinsicWidth
        override val height: Int get() = drawable.intrinsicHeight
    }
}

/**
 * Decodes [bytes] for [ImageViewer] off the main thread. Only GIF and animated WebP opt into [AnimatedImageDrawable]
 * when [reduceMotion] is false, with [ImageMath.sampleFor] downsampling so large animations stay bounded; static WebP
 * and reduced-motion sessions use single-frame [Bitmap] decoding.
 */
internal fun decodeViewerPicture(bytes: ByteArray, maxSide: Int, reduceMotion: Boolean): DecodedViewerPicture {
    if (viewerImageDecode(bytes, reduceMotion) == ViewerImageDecode.Static) {
        return DecodedViewerPicture.Static(decodePicture(bytes, maxSide))
    }
    var sampleSize = 1
    val drawable = runCatching {
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            sampleSize = ImageMath.sampleFor(info.size.width, info.size.height, maxSide, atMost = true)
            decoder.setTargetSampleSize(sampleSize)
        }
    }.getOrNull()
    if (drawable is AnimatedImageDrawable && drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
        drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        return DecodedViewerPicture.Animated(drawable, sampleSize)
    }
    val bitmap = (drawable as? BitmapDrawable)?.bitmap?.takeIf { it.width > 0 && it.height > 0 }
        ?: decodePicture(bytes, maxSide)
    return DecodedViewerPicture.Static(bitmap)
}

@Composable
internal fun rememberViewerPainter(picture: DecodedViewerPicture, reduceMotion: Boolean): Painter = when (picture) {
    is DecodedViewerPicture.Static -> remember(picture.bitmap) { BitmapPainter(picture.bitmap.asImageBitmap()) }
    is DecodedViewerPicture.Animated -> {
        val painter = remember(picture.drawable) { AnimatedDrawablePainter(picture.drawable) }
        DisposableEffect(picture.drawable, reduceMotion) {
            picture.drawable.callback = painter.callback
            if (!reduceMotion) picture.drawable.start() else picture.drawable.stop()
            onDispose {
                picture.drawable.stop()
                picture.drawable.callback = null
                painter.dispose()
            }
        }
        painter
    }
}

private class AnimatedDrawablePainter(private val drawable: AnimatedImageDrawable) : Painter() {
    private val handler = Handler(Looper.getMainLooper())
    private var drawTick by mutableIntStateOf(0)

    val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            if (Looper.myLooper() == Looper.getMainLooper()) drawTick++
            else handler.post { drawTick++ }
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            handler.postAtTime(what, who, `when`)
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            handler.removeCallbacks(what, who)
        }
    }

    override val intrinsicSize: Size
        get() = Size(drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat())

    override fun DrawScope.onDraw() {
        drawTick
        val w = size.width.roundToInt().coerceAtLeast(1)
        val h = size.height.roundToInt().coerceAtLeast(1)
        drawIntoCanvas { canvas ->
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas.nativeCanvas)
        }
    }

    fun dispose() {
        handler.removeCallbacksAndMessages(drawable)
    }
}
