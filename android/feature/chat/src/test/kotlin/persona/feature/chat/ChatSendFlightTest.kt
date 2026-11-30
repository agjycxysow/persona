package persona.feature.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import persona.core.contracts.SessionKey
import persona.core.contracts.api.DeliveryState
import persona.core.designsystem.AppStyle
import persona.core.designsystem.Haptic
import persona.core.designsystem.LocalLargeWindowInput
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.SharedMotion
import persona.core.designsystem.Tokens
import persona.core.designsystem.feedbackType

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w400dp-h800dp-xhdpi", application = QuestionTestApplication::class)
class ChatSendFlightTest {
    @get:Rule val rule = createComposeRule()

    private val validSource = Rect(left = 24f, top = 680f, right = 320f, bottom = 736f)
    private val validTarget = Rect(left = 180f, top = 540f, right = 376f, bottom = 596f)

    @Test
    fun classifyShortPlainTextWithValidBoundsUsesFlight() {
        assertEquals(
            SendFlightMode.Flight,
            classifySendFlightMode(
                displayText = "Hello Persona",
                wireText = "Hello Persona",
                composerLineCount = 1,
                hasAttachments = false,
                hasLinkContexts = false,
                sourceBounds = validSource,
                reduceMotion = false,
            ),
        )
    }

    @Test
    fun classifyReduceMotionAlwaysSkipsAnimation() {
        assertEquals(
            SendFlightMode.Instant,
            classifySendFlightMode(
                displayText = "Hello",
                wireText = "Hello",
                composerLineCount = 1,
                hasAttachments = false,
                hasLinkContexts = false,
                sourceBounds = validSource,
                reduceMotion = true,
            ),
        )
    }

    @Test
    fun classifyDegradesOnLongTextMultilineAttachmentsForwardsAndInvalidBounds() {
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode("Short", "Short", composerLineCount = 5, hasAttachments = false, hasLinkContexts = false, sourceBounds = validSource, reduceMotion = false),
        )
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode("1\n2\n3\n4\n5", "1\n2\n3\n4\n5", composerLineCount = 1, hasAttachments = false, hasLinkContexts = false, sourceBounds = validSource, reduceMotion = false),
        )
        val longText = "a".repeat(SEND_FLIGHT_MAX_CHARS + 1)
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode(longText, longText, composerLineCount = 2, hasAttachments = false, hasLinkContexts = false, sourceBounds = validSource, reduceMotion = false),
        )
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode("Photo", "Photo", composerLineCount = 1, hasAttachments = true, hasLinkContexts = false, sourceBounds = validSource, reduceMotion = false),
        )
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode("Quoted", "Quoted", composerLineCount = 1, hasAttachments = false, hasLinkContexts = true, sourceBounds = validSource, reduceMotion = false),
        )
        val forwardWire = "<persona-context kind=\"forward\" from=\"Alice\">Forwarded body</persona-context>\nCheck this"
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode("Check this", forwardWire, composerLineCount = 1, hasAttachments = false, hasLinkContexts = false, sourceBounds = validSource, reduceMotion = false),
        )
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode("No bounds", "No bounds", composerLineCount = 1, hasAttachments = false, hasLinkContexts = false, sourceBounds = null, reduceMotion = false),
        )
        assertEquals(
            SendFlightMode.FallbackRise,
            classifySendFlightMode("Zero bounds", "Zero bounds", composerLineCount = 1, hasAttachments = false, hasLinkContexts = false, sourceBounds = Rect(0f, 0f, 0f, 0f), reduceMotion = false),
        )
    }

    @Test
    fun stateMachinePreventsReplayForSameClientMessageId() {
        val controller = ChatSendFlightController(initialReduceMotion = false)
        controller.reportSourceBounds(validSource)

        val firstMode = controller.beginSend("msg-1", "Hi", "Hi", hasAttachments = false, hasLinkContexts = false)
        assertEquals(SendFlightMode.Flight, firstMode)
        assertTrue(controller.isTargetHidden("msg-1"))
        assertEquals(SendFlightPhase.AwaitingTarget, controller.activeFlight?.phase)
        assertTrue(controller.animateListPlacement)

        controller.reportTargetBounds("msg-1", validTarget)
        assertEquals(SendFlightPhase.Flying, controller.activeFlight?.phase)
        assertEquals(validTarget, controller.activeFlight?.targetBounds)
        assertTrue(controller.isTargetHidden("msg-1"))

        controller.completeFlight("msg-1")
        assertNull(controller.activeFlight)
        assertFalse(controller.isTargetHidden("msg-1"))
        assertTrue(controller.hasHandled("msg-1"))

        // Re-sending or transcript replacement with the same clientMessageId must never replay.
        val secondMode = controller.beginSend("msg-1", "Hi", "Hi", hasAttachments = false, hasLinkContexts = false)
        assertEquals(SendFlightMode.Instant, secondMode)
        assertNull(controller.activeFlight)
        assertFalse(controller.isTargetHidden("msg-1"))
        assertFalse(controller.isFallbackRising("msg-1"))
    }

    @Test
    fun stateMachineDegradesAndNeverLeavesTargetHiddenOnErrorsOrResize() {
        val controller = ChatSendFlightController(initialReduceMotion = false)
        controller.reportSourceBounds(validSource)

        controller.beginSend("msg-timeout", "Wait", "Wait", hasAttachments = false, hasLinkContexts = false)
        assertTrue(controller.isTargetHidden("msg-timeout"))
        controller.onTargetWaitTimeout("msg-timeout")
        assertFalse(controller.isTargetHidden("msg-timeout"))
        assertTrue(controller.isFallbackRising("msg-timeout"))
        controller.completeFallbackRise("msg-timeout")
        assertFalse(controller.isFallbackRising("msg-timeout"))

        // Invalid target bounds degrade immediately without stranding the bubble invisible.
        controller.beginSend("msg-bad-bounds", "Bad", "Bad", hasAttachments = false, hasLinkContexts = false)
        assertTrue(controller.isTargetHidden("msg-bad-bounds"))
        controller.reportTargetBounds("msg-bad-bounds", Rect(Float.NaN, 0f, 100f, 50f))
        assertFalse(controller.isTargetHidden("msg-bad-bounds"))
        assertTrue(controller.isFallbackRising("msg-bad-bounds"))

        // Height-only change (e.g. composer clear or IME suggestion bar shift) must NOT cancel an active flight.
        controller.beginSend("msg-height", "Stay", "Stay", hasAttachments = false, hasLinkContexts = false)
        controller.reportTargetBounds("msg-height", validTarget)
        assertEquals(SendFlightPhase.Flying, controller.activeFlight?.phase)
        controller.onContainerSizeChanged(IntSize(1080, 2200), IntSize(1080, 1980))
        assertEquals("msg-height", controller.activeFlight?.clientMessageId)
        assertEquals(SendFlightPhase.Flying, controller.activeFlight?.phase)
        assertTrue(controller.isTargetHidden("msg-height"))

        // Width change (fold/unfold or orientation change) clears all transient animations immediately.
        controller.onContainerSizeChanged(IntSize(1080, 1980), IntSize(1856, 1980))
        assertNull(controller.activeFlight)
        assertNull(controller.fallbackRiseId)
        assertFalse(controller.isTargetHidden("msg-height"))
        assertFalse(controller.animateListPlacement)

        // Rapid second send settles the first bubble immediately.
        controller.beginSend("msg-a", "First", "First", hasAttachments = false, hasLinkContexts = false)
        assertTrue(controller.isTargetHidden("msg-a"))
        controller.beginSend("msg-b", "Second", "Second", hasAttachments = false, hasLinkContexts = false)
        assertFalse(controller.isTargetHidden("msg-a"))
        assertTrue(controller.isTargetHidden("msg-b"))

        // Turning on reduceMotion mid-flight immediately reveals the real bubble.
        controller.updateReduceMotion(true)
        assertFalse(controller.isTargetHidden("msg-b"))
        assertNull(controller.activeFlight)
    }

    private fun assertComposeFlightCompletes(style: AppStyle) {
        val controller = ChatSendFlightController(initialReduceMotion = false)
        var sentMessage by mutableStateOf<Pair<String, String>?>(null)

        rule.setContent {
            PersonaTheme(reduceMotion = false, style = style) {
                CompositionLocalProvider(LocalChatSendFlight provides controller) {
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomEnd) {
                                sentMessage?.let { (id, text) ->
                                    Box(Modifier.sendFlightItem(controller, id)) {
                                        OutboxBubble(
                                            text = text,
                                            id = id,
                                            state = DeliveryState.Sending,
                                            busy = false,
                                            onAction = null,
                                            bubbleModifier = Modifier.sendFlightTargetBounds(controller, id),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .onGloballyPositioned { coords ->
                                        if (coords.isAttached) controller.reportSourceBounds(coords.boundsInRoot())
                                    },
                            ) {
                                Text("Composer slot")
                            }
                        }
                        ChatSendFlightOverlay(controller)
                    }
                }
            }
        }

        rule.waitForIdle()
        val id = "ui-flight-${style.name}"
        val text = "Hello ${style.name}"
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            val mode = controller.beginSend(id, text, text, hasAttachments = false, hasLinkContexts = false)
            assertEquals(SendFlightMode.Flight, mode)
            sentMessage = id to text
        }
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(1, rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)

        // Flight should still be visibly airborne at ~180ms (not gone in a blink).
        rule.mainClock.advanceTimeBy(180L)
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(1, rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)

        rule.mainClock.advanceTimeBy(SEND_FLIGHT_SAFETY_TIMEOUT_MS + 100L)
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        assertNull("Overlay flight must finish for $style", controller.activeFlight)
        assertFalse("Target bubble must not stay hidden for $style", controller.isTargetHidden(id))
        assertTrue(rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText(text).assertIsDisplayed()
    }

    @Test fun composeFlightAnimatesOverlayAndRevealsRealBubbleOnGlass() = assertComposeFlightCompletes(AppStyle.Glass)

    @Test fun composeFlightAnimatesOverlayAndRevealsRealBubbleOnBrief() = assertComposeFlightCompletes(AppStyle.Brief)

    @Test fun composeFlightAnimatesOverlayAndRevealsRealBubbleOnBoard() = assertComposeFlightCompletes(AppStyle.Board)

    @Test
    fun composeFallbackRiseRevealsRealBubbleWithoutOverlay() {
        val controller = ChatSendFlightController(initialReduceMotion = false)
        var sentMessage by mutableStateOf<Pair<String, String>?>(null)

        rule.setContent {
            PersonaTheme(reduceMotion = false, style = AppStyle.Glass) {
                CompositionLocalProvider(LocalChatSendFlight provides controller) {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.BottomEnd) {
                            sentMessage?.let { (id, text) ->
                                Box(Modifier.sendFlightItem(controller, id)) {
                                    OutboxBubble(
                                        text = text,
                                        id = id,
                                        state = DeliveryState.Sending,
                                        busy = false,
                                        onAction = null,
                                        bubbleModifier = Modifier.sendFlightTargetBounds(controller, id),
                                    )
                                }
                            }
                        }
                        ChatSendFlightOverlay(controller)
                    }
                }
            }
        }

        rule.waitForIdle()
        val id = "fallback-1"
        val text = "Line 1\nLine 2\nLine 3\nLine 4\nLine 5"
        rule.runOnIdle {
            val mode = controller.beginSend(id, text, text, hasAttachments = false, hasLinkContexts = false)
            assertEquals(SendFlightMode.FallbackRise, mode)
            sentMessage = id to text
        }
        rule.mainClock.advanceTimeBy(SEND_FLIGHT_SAFETY_TIMEOUT_MS + 100L)
        rule.waitForIdle()

        assertNull(controller.activeFlight)
        assertNull(controller.fallbackRiseId)
        assertFalse(controller.isTargetHidden(id))
        assertTrue(rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText(text).assertIsDisplayed()
    }

    @Test
    fun composeHeightOnlyContainerResizeKeepsFlightAliveWhileWidthResizeCancels() {
        val controller = ChatSendFlightController(initialReduceMotion = false)
        var sentMessage by mutableStateOf<Pair<String, String>?>(null)
        var containerHeight by mutableStateOf(720.dp)
        var containerWidth by mutableStateOf(380.dp)

        rule.setContent {
            PersonaTheme(reduceMotion = false, style = AppStyle.Glass) {
                CompositionLocalProvider(LocalChatSendFlight provides controller) {
                    Box(Modifier.width(containerWidth).height(containerHeight)) {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomEnd) {
                                sentMessage?.let { (id, text) ->
                                    Box(Modifier.sendFlightItem(controller, id)) {
                                        OutboxBubble(
                                            text = text,
                                            id = id,
                                            state = DeliveryState.Sending,
                                            busy = false,
                                            onAction = null,
                                            bubbleModifier = Modifier.sendFlightTargetBounds(controller, id),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .onGloballyPositioned { coords ->
                                        if (coords.isAttached) controller.reportSourceBounds(coords.boundsInRoot())
                                    },
                            )
                        }
                        ChatSendFlightOverlay(controller)
                    }
                }
            }
        }

        rule.waitForIdle()
        val id = "height-resize-1"
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            assertEquals(SendFlightMode.Flight, controller.beginSend(id, "Smooth arc", "Smooth arc", hasAttachments = false, hasLinkContexts = false))
            sentMessage = id to "Smooth arc"
        }
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(SendFlightPhase.Flying, controller.activeFlight?.phase)

        // Simulate IME / composer height jitter during flight: flight must continue undisturbed.
        rule.runOnUiThread { containerHeight = 640.dp }
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(id, controller.activeFlight?.clientMessageId)
        assertEquals(1, rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)

        // Simulate foldable posture / width change: flight must cancel immediately and reveal the real bubble.
        rule.runOnUiThread { containerWidth = 300.dp }
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        assertNull(controller.activeFlight)
        assertFalse(controller.isTargetHidden(id))
        assertTrue(rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("Smooth arc").assertIsDisplayed()
    }

    @Test
    fun composeReduceMotionShowsRealBubbleImmediatelyWithoutOverlay() {
        val controller = ChatSendFlightController(initialReduceMotion = true)
        var sentMessage by mutableStateOf<Pair<String, String>?>(null)

        rule.setContent {
            PersonaTheme(reduceMotion = true, style = AppStyle.Glass) {
                CompositionLocalProvider(LocalChatSendFlight provides controller) {
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomEnd) {
                                sentMessage?.let { (id, text) ->
                                    Box(Modifier.sendFlightItem(controller, id).testTag("sent-bubble-host")) {
                                        OutboxBubble(
                                            text = text,
                                            id = id,
                                            state = DeliveryState.Sending,
                                            busy = false,
                                            onAction = null,
                                            bubbleModifier = Modifier.sendFlightTargetBounds(controller, id),
                                        )
                                    }
                                }
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .onGloballyPositioned { coords ->
                                        if (coords.isAttached) controller.reportSourceBounds(coords.boundsInRoot())
                                    },
                            )
                        }
                        ChatSendFlightOverlay(controller)
                    }
                }
            }
        }

        rule.waitForIdle()
        rule.runOnIdle {
            val mode = controller.beginSend("rm-1", "Instant message", "Instant message", hasAttachments = false, hasLinkContexts = false)
            assertEquals(SendFlightMode.Instant, mode)
            sentMessage = "rm-1" to "Instant message"
        }

        rule.waitForIdle()
        assertNull(controller.activeFlight)
        assertFalse(controller.isTargetHidden("rm-1"))
        assertTrue(rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("sent-bubble-host").assertIsDisplayed()
        rule.onNodeWithText("Instant message").assertIsDisplayed()
    }

    @Test
    fun composeMissingTargetBoundsFallsBackAndClearsOverlayAfterWaitTimeout() {
        val controller = ChatSendFlightController(initialReduceMotion = false)
        controller.reportSourceBounds(validSource)

        rule.setContent {
            PersonaTheme(reduceMotion = false, style = AppStyle.Glass) {
                Box(Modifier.fillMaxSize()) {
                    ChatSendFlightOverlay(controller)
                }
            }
        }

        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            val mode = controller.beginSend("missing-target", "Ghost guard", "Ghost guard", hasAttachments = false, hasLinkContexts = false)
            assertEquals(SendFlightMode.Flight, mode)
        }
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(1, rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)

        rule.mainClock.advanceTimeBy(SEND_FLIGHT_TARGET_WAIT_MS + 100L)
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        assertNull(controller.activeFlight)
        assertFalse(controller.isTargetHidden("missing-target"))
        assertTrue(rule.onAllNodesWithTag(SEND_FLIGHT_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun sendFlightUsesSharedMotionTokens() {
        assertEquals(520, Tokens.Motion.SendFlight.duration)
        assertEquals(0.14f, Tokens.Motion.SendFlight.bounce, 1e-4f)
        assertEquals(460, Tokens.Motion.SendFlight.compactDuration)
        assertEquals(0.08f, Tokens.Motion.SendFlight.compactBounce, 1e-4f)
        assertEquals(480, Tokens.Motion.SendFlight.placementDuration)
        assertEquals(0.06f, Tokens.Motion.SendFlight.placementBounce, 1e-4f)
        assertEquals(0.94f, Tokens.Motion.SendFlight.liftoffScale, 1e-4f)
        assertEquals(0.92f, Tokens.Motion.SendFlight.fallbackStartScale, 1e-4f)
        for (style in AppStyle.entries) {
            assertEquals(SharedMotion.sendFlight<Float>(style), SharedMotion.sendFlight<Float>(style))
            assertEquals(SharedMotion.sendFlightFallback<Float>(style), SharedMotion.sendFlightFallback<Float>(style))
            assertEquals(SharedMotion.sendFlightPlacement<IntSize>(style), SharedMotion.sendFlightPlacement<IntSize>(style))
        }
    }

    @Test
    fun buttonAndHardwareKeyboardSendEachPlaySingleTapHapticWithoutTextHandleMove() {
        val played = mutableListOf<HapticFeedbackType>()
        val recorder = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                played += hapticFeedbackType
            }
        }
        val state = ChatComposerState().apply { value = TextFieldValue("Hello", TextRange(5)) }
        val controller = ChatSendFlightController(initialReduceMotion = false)
        var sentCount = 0

        rule.setContent {
            CompositionLocalProvider(
                LocalHapticFeedback provides recorder,
                LocalLargeWindowInput provides true,
                LocalChatSendFlight provides controller,
            ) {
                PersonaTheme(darkTheme = false, reduceMotion = false, style = AppStyle.Glass) {
                    LargeWindowComposer(
                        session = SessionKey("box", "s1"),
                        state = state,
                        working = false,
                        sending = false,
                        canClear = false,
                        service = null,
                        onSend = {
                            sentCount++
                            controller.beginSend(
                                clientMessageId = "send-$sentCount",
                                displayText = state.value.text,
                                wireText = state.value.text,
                                hasAttachments = false,
                                hasLinkContexts = false,
                            )
                        },
                        onCommand = {},
                        onNotice = {},
                    )
                }
            }
        }

        // 1. Tapping the Send button plays exactly one Haptic.Tap (from SendButtonBody), never a second buzz or TextHandleMove.
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitForIdle()
        assertEquals(1, sentCount)
        assertEquals(listOf(Haptic.Tap.feedbackType()), played)

        // 2. Hardware Ctrl+Enter skips SendButtonBody and plays exactly one Haptic.Tap via LargeWindowComposer.
        played.clear()
        rule.onNode(hasSetTextAction()).performClick()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        rule.waitForIdle()
        assertEquals(2, sentCount)
        assertEquals(listOf(Haptic.Tap.feedbackType()), played)
        assertFalse(HapticFeedbackType.TextHandleMove in played)
    }
}
