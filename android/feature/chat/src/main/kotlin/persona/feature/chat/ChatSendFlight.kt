package persona.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import persona.core.designsystem.AppStyle
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.ReadingContent
import persona.core.designsystem.SharedMotion
import persona.core.designsystem.Tokens
import persona.core.designsystem.bubbleCorner
import persona.core.domain.hasContextTag
import persona.core.domain.parseAttachedFiles
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Maximum visual/explicit lines eligible for full composer-to-bubble flight before falling back to in-place rise. */
internal const val SEND_FLIGHT_MAX_LINES = 4

/** Character ceiling for full flight in case text layout has not measured line wrapping before send. */
internal const val SEND_FLIGHT_MAX_CHARS = 180

/** Grace window waiting for the inserted outbox bubble to report its laid-out root bounds. */
internal const val SEND_FLIGHT_TARGET_WAIT_MS = 220L

/** Hard ceiling for a single bubble flight so the real bubble can never stay hidden. */
internal const val SEND_FLIGHT_SAFETY_TIMEOUT_MS = 1_200L

/** Window during which LazyColumn items animate upward displacement after a user send. */
internal const val SEND_FLIGHT_PLACEMENT_WINDOW_MS = 750L

/** Test tag on the transient top-level send flight overlay bubble. */
internal const val SEND_FLIGHT_OVERLAY_TAG = "chat-send-flight-overlay"

enum class SendFlightMode {
    Instant,
    Flight,
    FallbackRise,
}

enum class SendFlightPhase {
    AwaitingTarget,
    Flying,
}

data class ActiveSendFlight(
    val clientMessageId: String,
    val displayText: String,
    val sourceBounds: Rect,
    val targetBounds: Rect? = null,
    val phase: SendFlightPhase = SendFlightPhase.AwaitingTarget,
)

internal fun Rect.isValidFlightBounds(): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        width > 1f && height > 1f

internal fun hasSendFlightDisqualifyingMarkup(wireText: String): Boolean =
    carriesForward(wireText) ||
        hasContextTag(wireText) ||
        parseAttachedFiles(wireText).first.isNotEmpty() ||
        composerPhotoCount(wireText) > 0

internal fun classifySendFlightMode(
    displayText: String,
    wireText: String,
    composerLineCount: Int,
    hasAttachments: Boolean,
    hasLinkContexts: Boolean,
    sourceBounds: Rect?,
    reduceMotion: Boolean,
): SendFlightMode {
    if (reduceMotion) return SendFlightMode.Instant
    val trimmed = displayText.trim()
    if (trimmed.isEmpty()) return SendFlightMode.FallbackRise
    val explicitLines = trimmed.count { it == '\n' } + 1
    if (composerLineCount > SEND_FLIGHT_MAX_LINES ||
        explicitLines > SEND_FLIGHT_MAX_LINES ||
        trimmed.length > SEND_FLIGHT_MAX_CHARS
    ) {
        return SendFlightMode.FallbackRise
    }
    if (hasAttachments || hasLinkContexts || hasSendFlightDisqualifyingMarkup(wireText)) {
        return SendFlightMode.FallbackRise
    }
    if (sourceBounds == null || !sourceBounds.isValidFlightBounds()) {
        return SendFlightMode.FallbackRise
    }
    return SendFlightMode.Flight
}

/**
 * Tracks one conversation's send-bubble flight lifecycle.
 *
 * Guarantees:
 * - Each `clientMessageId` animates at most once; transcript replacement (`outbox-<id>` -> `line.contentKey`),
 *   history paging, session switching, and scrolling reuse never replay animations.
 * - Any missing/invalid bounds, resize/fold transition, timeout, or disposal clears [activeFlight] so the real
 *   bubble always returns to `alpha = 1f`.
 */
@Stable
class ChatSendFlightController(
    initialReduceMotion: Boolean = false,
) {
    private val handledIds = LinkedHashSet<String>()

    var reduceMotion by mutableStateOf(initialReduceMotion)
        private set

    var sourceBounds: Rect? = null
        private set

    var composerLineCount: Int = 1
        private set

    var activeFlight by mutableStateOf<ActiveSendFlight?>(null)
        private set

    var fallbackRiseId by mutableStateOf<String?>(null)
        private set

    var animateListPlacement by mutableStateOf(false)
        private set

    internal var placementToken by mutableIntStateOf(0)
        private set

    fun updateReduceMotion(reduced: Boolean) {
        reduceMotion = reduced
        if (reduced) clearTransientAnimations()
    }

    fun reportSourceBounds(bounds: Rect) {
        if (bounds.isValidFlightBounds()) {
            sourceBounds = bounds
        }
    }

    fun reportComposerLineCount(lines: Int) {
        composerLineCount = lines.coerceAtLeast(1)
    }

    fun beginSend(
        clientMessageId: String,
        displayText: String,
        wireText: String,
        hasAttachments: Boolean,
        hasLinkContexts: Boolean,
    ): SendFlightMode {
        if (clientMessageId.isBlank() || !handledIds.add(clientMessageId)) {
            return SendFlightMode.Instant
        }
        // Settle any previous in-flight bubble immediately so rapid back-to-back sends never leave a stale hidden row.
        if (activeFlight != null) {
            activeFlight = null
        }
        val mode = classifySendFlightMode(
            displayText = displayText,
            wireText = wireText,
            composerLineCount = composerLineCount,
            hasAttachments = hasAttachments,
            hasLinkContexts = hasLinkContexts,
            sourceBounds = sourceBounds,
            reduceMotion = reduceMotion,
        )
        when (mode) {
            SendFlightMode.Instant -> {
                fallbackRiseId = null
            }
            SendFlightMode.Flight -> {
                fallbackRiseId = null
                activeFlight = ActiveSendFlight(
                    clientMessageId = clientMessageId,
                    displayText = displayText.trim(),
                    sourceBounds = requireNotNull(sourceBounds),
                    phase = SendFlightPhase.AwaitingTarget,
                )
                armListPlacement()
            }
            SendFlightMode.FallbackRise -> {
                fallbackRiseId = clientMessageId
                armListPlacement()
            }
        }
        return mode
    }

    fun reportTargetBounds(clientMessageId: String, bounds: Rect) {
        val current = activeFlight ?: return
        if (current.clientMessageId != clientMessageId) return
        if (!bounds.isValidFlightBounds()) {
            degradeToFallback(clientMessageId)
            return
        }
        activeFlight = current.copy(
            targetBounds = bounds,
            phase = SendFlightPhase.Flying,
        )
    }

    fun onTargetWaitTimeout(clientMessageId: String) {
        val current = activeFlight ?: return
        if (current.clientMessageId != clientMessageId) return
        if (current.phase == SendFlightPhase.AwaitingTarget) {
            degradeToFallback(clientMessageId)
        }
    }

    /**
     * Cancels transient flights only when container width changes (orientation or foldable posture change).
     * Height-only changes (composer clearing, IME suggestion bar or inset shifts) keep flying smoothly
     * toward the latest reported target bounds.
     */
    fun onContainerSizeChanged(previousSize: IntSize, newSize: IntSize) {
        if (previousSize.width <= 0 || newSize.width <= 0) return
        if (newSize.width != previousSize.width && (activeFlight != null || fallbackRiseId != null)) {
            clearTransientAnimations()
        }
    }

    fun completeFlight(clientMessageId: String) {
        if (activeFlight?.clientMessageId == clientMessageId) {
            activeFlight = null
        }
    }

    fun completeFallbackRise(clientMessageId: String) {
        if (fallbackRiseId == clientMessageId) {
            fallbackRiseId = null
        }
    }

    fun cancelSend(clientMessageId: String) {
        if (activeFlight?.clientMessageId == clientMessageId) {
            activeFlight = null
        }
        if (fallbackRiseId == clientMessageId) {
            fallbackRiseId = null
        }
    }

    fun clearTransientAnimations() {
        activeFlight = null
        fallbackRiseId = null
        animateListPlacement = false
    }

    fun isTargetHidden(clientMessageId: String?): Boolean {
        if (clientMessageId.isNullOrBlank() || reduceMotion) return false
        return activeFlight?.clientMessageId == clientMessageId
    }

    fun isFallbackRising(clientMessageId: String?): Boolean {
        if (clientMessageId.isNullOrBlank() || reduceMotion) return false
        return fallbackRiseId == clientMessageId
    }

    internal fun hasHandled(clientMessageId: String): Boolean = clientMessageId in handledIds

    internal fun clearListPlacementIfSettled(token: Int) {
        if (token == placementToken && activeFlight == null) {
            animateListPlacement = false
        }
    }

    private fun degradeToFallback(clientMessageId: String) {
        if (activeFlight?.clientMessageId == clientMessageId) {
            activeFlight = null
            if (!reduceMotion) {
                fallbackRiseId = clientMessageId
            }
        }
    }

    private fun armListPlacement() {
        if (reduceMotion) return
        placementToken++
        animateListPlacement = true
    }
}

val LocalChatSendFlight = compositionLocalOf<ChatSendFlightController?> { null }

@Composable
fun rememberChatSendFlightController(sessionScopeKey: Any): ChatSendFlightController {
    val reduceMotion = PersonaTheme.reduceMotion
    val controller = remember(sessionScopeKey) { ChatSendFlightController(initialReduceMotion = reduceMotion) }
    LaunchedEffect(controller, reduceMotion) {
        controller.updateReduceMotion(reduceMotion)
    }
    LaunchedEffect(controller, controller.placementToken, controller.activeFlight != null) {
        if (controller.animateListPlacement && controller.activeFlight == null) {
            val token = controller.placementToken
            delay(SEND_FLIGHT_PLACEMENT_WINDOW_MS)
            controller.clearListPlacementIfSettled(token)
        }
    }
    DisposableEffect(controller) {
        onDispose { controller.clearTransientAnimations() }
    }
    return controller
}

/** Placement spec for LazyColumn items while a newly sent bubble is entering, or null when idle. */
@Composable
internal fun sendFlightListPlacementSpec(controller: ChatSendFlightController?): FiniteAnimationSpec<IntOffset>? {
    if (controller == null || PersonaTheme.reduceMotion || !controller.animateListPlacement) return null
    return SharedMotion.sendFlightPlacement(PersonaTheme.style)
}

/** Captures the actual bubble pill's root bounds so the flying bubble lands pixel-precisely on it. */
fun Modifier.sendFlightTargetBounds(
    controller: ChatSendFlightController?,
    clientMessageId: String?,
): Modifier {
    if (controller == null || clientMessageId.isNullOrBlank()) return this
    return onGloballyPositioned { coords ->
        if (coords.isAttached && controller.activeFlight?.clientMessageId == clientMessageId) {
            controller.reportTargetBounds(clientMessageId, coords.boundsInRoot())
        }
    }
}

/**
 * Coordinates the real bubble's visibility during flight (hidden placeholder at `alpha = 0f`) and
 * drives the degraded bottom-right spring rise (`TransformOrigin(1f, 1f)`) when flight falls back.
 */
fun Modifier.sendFlightItem(
    controller: ChatSendFlightController?,
    clientMessageId: String?,
    allowFallbackRise: Boolean = true,
): Modifier {
    if (controller == null || clientMessageId.isNullOrBlank()) return this
    return composed {
        val hidden = controller.isTargetHidden(clientMessageId)
        val rising = allowFallbackRise && controller.isFallbackRising(clientMessageId)
        val reduceMotion = PersonaTheme.reduceMotion
        val enterSpec: FiniteAnimationSpec<Float> = SharedMotion.sendFlightFallback(PersonaTheme.style)
        val riseDistancePx = with(LocalDensity.current) { Tokens.Space.l.toPx() }
        val progress = remember(clientMessageId, rising) {
            Animatable(if (rising && !reduceMotion) 0f else 1f)
        }
        LaunchedEffect(clientMessageId, rising, reduceMotion) {
            if (!rising) return@LaunchedEffect
            if (reduceMotion) {
                progress.snapTo(1f)
                controller.completeFallbackRise(clientMessageId)
                return@LaunchedEffect
            }
            try {
                withTimeoutOrNull(SEND_FLIGHT_SAFETY_TIMEOUT_MS) {
                    progress.animateTo(1f, animationSpec = enterSpec)
                }
            } finally {
                progress.snapTo(1f)
                controller.completeFallbackRise(clientMessageId)
            }
        }
        graphicsLayer {
            when {
                hidden -> {
                    alpha = 0f
                }
                rising && !reduceMotion -> {
                    val t = progress.value
                    val clamped = t.coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(1f, 1f)
                    val scale = lerp(Tokens.Motion.SendFlight.fallbackStartScale, 1f, t)
                    scaleX = scale
                    scaleY = scale
                    translationY = lerp(riseDistancePx, 0f, t)
                    alpha = clamped
                }
                else -> {
                    alpha = 1f
                }
            }
        }
    }
}

/**
 * Top-level, touch-transparent overlay rendering the flying bubble from the composer field to the target
 * user bubble using design-system spring tokens, then handing off seamlessly to the real bubble.
 */
@Composable
fun ChatSendFlightOverlay(
    controller: ChatSendFlightController,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = PersonaTheme.reduceMotion
    var overlayOrigin by remember { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val flight = controller.activeFlight

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (!coords.isAttached) return@onGloballyPositioned
                overlayOrigin = coords.positionInRoot()
                val newSize = coords.size
                controller.onContainerSizeChanged(containerSize, newSize)
                containerSize = newSize
            },
    ) {
        if (flight == null) return@Box
        if (reduceMotion) {
            LaunchedEffect(flight.clientMessageId) {
                controller.completeFlight(flight.clientMessageId)
            }
            return@Box
        }

        val density = LocalDensity.current
        val padH = with(density) { Tokens.Space.l.toPx() }
        val padV = with(density) { Tokens.Space.m.toPx() }
        val maxLiftElevationPx = with(density) { Tokens.Space.s.toPx() }
        val flightSpec: FiniteAnimationSpec<Float> = SharedMotion.sendFlight(PersonaTheme.style)
        val progress = remember(flight.clientMessageId) { Animatable(0f) }

        LaunchedEffect(flight.clientMessageId, flight.phase) {
            when (flight.phase) {
                SendFlightPhase.AwaitingTarget -> {
                    delay(SEND_FLIGHT_TARGET_WAIT_MS)
                    controller.onTargetWaitTimeout(flight.clientMessageId)
                }
                SendFlightPhase.Flying -> {
                    try {
                        withTimeoutOrNull(SEND_FLIGHT_SAFETY_TIMEOUT_MS) {
                            progress.animateTo(1f, animationSpec = flightSpec)
                        }
                    } finally {
                        controller.completeFlight(flight.clientMessageId)
                    }
                }
            }
        }

        val startRect = remember(flight.sourceBounds, overlayOrigin, containerSize, padH, padV) {
            val local = flight.sourceBounds.translate(-overlayOrigin.x, -overlayOrigin.y)
            val maxW = containerSize.width.takeIf { it > 0 }?.toFloat() ?: Float.POSITIVE_INFINITY
            val maxH = containerSize.height.takeIf { it > 0 }?.toFloat() ?: Float.POSITIVE_INFINITY
            Rect(
                left = (local.left - padH).coerceAtLeast(0f),
                top = (local.top - padV).coerceAtLeast(0f),
                right = (local.right + padH).coerceAtMost(maxW),
                bottom = (local.bottom + padV).coerceAtMost(maxH),
            )
        }
        val endRect = flight.targetBounds?.translate(-overlayOrigin.x, -overlayOrigin.y) ?: startRect

        val t = if (flight.phase == SendFlightPhase.Flying) progress.value else 0f
        val clampedT = t.coerceIn(0f, 1f)
        // Clamp horizontal travel so spring overshoot never bumps the screen edge, while keeping vertical spring feel.
        val currentLeft = lerp(startRect.left, endRect.left, clampedT)
        val currentTop = lerp(startRect.top, endRect.top, t)
        val currentWidthPx = lerp(startRect.width, endRect.width, clampedT).coerceAtLeast(1f)
        val currentHeightPx = lerp(startRect.height, endRect.height, clampedT).coerceAtLeast(1f)
        val liftScale = lerp(Tokens.Motion.SendFlight.liftoffScale, 1f, clampedT)
        val liftShadowPx = maxLiftElevationPx * sin(clampedT * PI).toFloat().coerceIn(0f, 1f)

        val visuals = rememberSendFlightVisuals(clampedT)
        val widthDp = with(density) { currentWidthPx.toDp() }
        val heightDp = with(density) { currentHeightPx.toDp() }

        Box(
            Modifier
                .offset { IntOffset(currentLeft.roundToInt(), currentTop.roundToInt()) }
                .width(widthDp)
                .height(heightDp)
                .graphicsLayer {
                    scaleX = liftScale
                    scaleY = liftScale
                    shadowElevation = liftShadowPx
                    shape = visuals.shape
                    clip = true
                }
                .clip(visuals.shape)
                .background(visuals.fill)
                .then(
                    if (visuals.borderWidth > Tokens.Space.flush) {
                        Modifier.border(visuals.borderWidth, visuals.borderColor, visuals.shape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = Tokens.Space.l, vertical = Tokens.Space.m)
                .clearAndSetSemantics {
                    testTag = SEND_FLIGHT_OVERLAY_TAG
                    hideFromAccessibility()
                },
        ) {
            ReadingContent {
                Text(
                    text = flight.displayText,
                    style = PersonaTheme.type.body,
                    color = visuals.textColor,
                    maxLines = SEND_FLIGHT_MAX_LINES + 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private data class SendFlightVisuals(
    val shape: RoundedCornerShape,
    val fill: Color,
    val borderWidth: Dp,
    val borderColor: Color,
    val textColor: Color,
)

@Composable
private fun rememberSendFlightVisuals(progress: Float): SendFlightVisuals {
    val palette = PersonaTheme.palette
    val style = PersonaTheme.style
    val clamped = progress.coerceIn(0f, 1f)
    return when (style) {
        AppStyle.Glass -> {
            val corner = lerp(Tokens.Radius.panel.bubbleCorner, Tokens.Radius.Standard.bubble.bubbleCorner, clamped)
            val fill = lerp(palette.surfaceOpaque, palette.userBubble, clamped)
            val textColor = lerp(palette.ink, palette.userBubbleText ?: palette.ink, clamped)
            SendFlightVisuals(
                shape = RoundedCornerShape(corner),
                fill = fill,
                borderWidth = Tokens.Size.hairline,
                borderColor = palette.line,
                textColor = textColor,
            )
        }
        AppStyle.Brief -> {
            val baseCorner = lerp(Tokens.Radius.bubble, Tokens.Radius.panel.bubbleCorner, clamped)
            val tailCorner = lerp(Tokens.Radius.bubble, Tokens.Radius.badge.bubbleCorner, clamped)
            val fill = lerp(palette.surface, palette.statusSurface, clamped)
            SendFlightVisuals(
                shape = RoundedCornerShape(
                    topStart = baseCorner,
                    topEnd = baseCorner,
                    bottomEnd = tailCorner,
                    bottomStart = baseCorner,
                ),
                fill = fill,
                borderWidth = Tokens.Space.flush,
                borderColor = palette.line,
                textColor = palette.ink,
            )
        }
        AppStyle.Board -> {
            val corner = lerp(Tokens.Radius.control, Tokens.Radius.control.bubbleCorner, clamped)
            val fill = lerp(palette.surface, palette.statusSurface, clamped)
            SendFlightVisuals(
                shape = RoundedCornerShape(corner),
                fill = fill,
                borderWidth = Tokens.Size.line,
                borderColor = palette.line,
                textColor = palette.ink,
            )
        }
    }
}
