package persona.feature.chat

import android.Manifest
import android.app.Application
import android.os.Bundle
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.onNodeWithContentDescription
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSpeechRecognizer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import android.content.Context
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.performImeAction
import org.junit.After
import org.junit.Before
import persona.core.contracts.SessionKey
import persona.core.designsystem.AppStyleStore
import persona.core.designsystem.Haptic
import persona.core.designsystem.HardwareShortcutHost
import persona.core.designsystem.LocalAppStyleStore
import persona.core.designsystem.LocalLargeWindowInput
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.feedbackType

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w640dp-h800dp-xhdpi")
class LargeWindowComposerTest {
    @get:Rule val rule = createComposeRule()

    private fun appContext() = ApplicationProvider.getApplicationContext<Application>()

    @Before
    @After
    fun clearAppearancePrefs() {
        appContext().getSharedPreferences("persona-appearance", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun show(
        state: ChatComposerState,
        large: Boolean = true,
        sending: Boolean = false,
        enabled: Boolean = true,
        extraContent: Boolean = false,
        blockedLabel: String? = null,
        styleStore: AppStyleStore? = null,
        haptics: HapticFeedback? = null,
        onPermissions: (() -> Unit)? = null,
        onSend: () -> Unit,
    ) {
        rule.setContent {
            CompositionLocalProvider(
                LocalLargeWindowInput provides large,
                LocalAppStyleStore provides styleStore,
            ) {
                val content: @Composable () -> Unit = {
                    PersonaTheme(darkTheme = false, reduceMotion = true) {
                        LargeWindowComposer(SessionKey("box", "s1"), state, working = false, sending = sending,
                            canClear = false, service = null, onSend = onSend, onCommand = {}, onNotice = {},
                            enabled = enabled, extraContent = extraContent, blockedLabel = blockedLabel,
                            onPermissions = onPermissions)
                    }
                }
                if (haptics != null) {
                    CompositionLocalProvider(LocalHapticFeedback provides haptics) { content() }
                } else {
                    content()
                }
            }
        }
        if (enabled) {
            rule.onNode(hasSetTextAction()).performClick()
            rule.waitForIdle()
        }
    }

    @Test fun returnAndShiftReturnInsertLinesWithoutSending() {
        val state = ChatComposerState().apply { value = TextFieldValue("hello", TextRange(5)) }
        var sent = 0
        show(state) { sent++ }
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            pressKey(Key.Enter)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) }
        }
        assertEquals(0, sent)
        assertEquals("hello\n\n", state.value.text)
    }

    @Test fun ctrlAndMetaReturnEachSendOnceAndExtraContentUsesTheSameGate() {
        val state = ChatComposerState().apply { value = TextFieldValue("hello", TextRange(5)) }
        var sent = 0
        show(state, extraContent = true) { sent++ }
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(1, sent)
        sent = 0
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) }
        }
        assertEquals(1, sent)
        state.value = TextFieldValue()
        rule.waitForIdle()
        sent = 0
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals("extra content alone remains sendable", 1, sent)
    }

    @Test fun hardwareSendWaitsForFinalOnlyDictationAndThenUsesTheCompletedDraft() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val state = ChatComposerState().apply { value = TextFieldValue("Original", TextRange(8)) }
        val sent = mutableListOf<String>()
        show(state) { sent += state.value.text }
        rule.onNodeWithContentDescription("Dictate").performClick()
        val recognition = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        fun shortcut(key: Key) = rule.onNode(hasSetTextAction() and isFocused()).performKeyInput { withKeyDown(key) { pressKey(Key.Enter) } }
        shortcut(Key.CtrlLeft)
        rule.onNodeWithContentDescription("Stop dictation").performClick()
        shortcut(Key.MetaLeft)
        assertTrue("Neither listening nor finishing may send", sent.isEmpty())
        val words = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("final words")) }
        rule.runOnIdle { recognition.triggerOnResults(words) }
        shortcut(Key.CtrlLeft)
        assertEquals(listOf("Original final words"), sent)
    }

    @Test fun emptySendingAndBlockedDraftsDoNotSend() {
        val state = ChatComposerState()
        var sent = 0
        show(state, sending = true, blockedLabel = "Connect a model first") { sent++ }
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(0, sent)
    }

    @Test fun pendingAttachmentsUseTheOrdinarySendReadinessGate() {
        val state = ChatComposerState().apply {
            attachments = listOf(ComposerAttachment("pending", "photo.jpg", "", image = true))
        }
        var sent = 0
        show(state) { sent++ }
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(0, sent)
    }

    @Test fun readOnlyComposerDoesNotSend() {
        var sent = 0
        show(ChatComposerState(), enabled = false) { sent++ }
        rule.onRoot().performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(0, sent)
    }

    @Test fun composingTextIsNotSentUntilTheCompositionCommits() {
        val state = ChatComposerState().apply {
            value = TextFieldValue("中文", TextRange(2), TextRange(0, 2))
        }
        var sent = 0
        show(state) { sent++ }
        // Clicking to focus commits the composition; restore it before the shortcut under test.
        state.value = TextFieldValue("中文", TextRange(2), TextRange(0, 2))
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(0, sent)
        state.value = TextFieldValue("中文", TextRange(2))
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(1, sent)
        assertEquals(TextRange(2), state.value.selection)
    }

    @Test fun smallComposerHelpLeavesTextCtrlChordsAndCompositionAlone() {
        val state = ChatComposerState()
        rule.setContent {
            CompositionLocalProvider(LocalLargeWindowInput provides true) {
                PersonaTheme(darkTheme = false, reduceMotion = true) {
                    HardwareShortcutHost(Modifier.fillMaxSize()) {
                        LargeWindowComposer(SessionKey("box", "s1"), state, working = false, sending = false,
                            canClear = false, service = null, onSend = {}, onCommand = {}, onNotice = {})
                    }
                }
            }
        }
        val field = rule.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInput("a")
        assertEquals("a", state.value.text)
        field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        rule.onNodeWithTag("keyboard-shortcuts").assertDoesNotExist()
        state.value = TextFieldValue("中文", TextRange(2), TextRange(0, 2))
        rule.waitForIdle()
        field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Slash) } }
        rule.onNodeWithTag("keyboard-shortcuts").assertDoesNotExist()
        assertEquals("中文/", state.value.text)
        state.value = TextFieldValue("中文", TextRange(2))
        rule.waitForIdle()
        field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Slash) } }
        rule.onNodeWithTag("keyboard-shortcuts").assertExists()
    }

    @Test fun openingTheFullEditorStopsCaptureAndSendsOnlyAfterTheRecognizerFinal() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val text = (1..9).joinToString("\n") { "Typed line $it" }
        val state = ChatComposerState().apply { value = TextFieldValue(text) }
        val sent = mutableListOf<String>()
        show(state) { sent += state.value.text }
        rule.onNodeWithContentDescription("Dictate").performClick()
        val recognition = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        rule.onNodeWithTag("composer-expand").performClick()
        fun send() = rule.onNodeWithTag("composer-expanded-input").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        send()
        assertTrue(sent.isEmpty())
        val words = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("finished")) }
        rule.runOnIdle { recognition.triggerOnResults(words) }
        send()
        assertEquals(listOf("$text finished"), sent)
    }

    @Test fun expandedEditorSendsOnceAndEscapeOnlyCollapses() {
        val long = (1..9).joinToString("\n") { "line $it with enough words to wrap in the editor" }
        val state = ChatComposerState().apply { value = TextFieldValue(long, TextRange(12)) }
        var sent = 0
        show(state) { sent++ }
        state.value = state.value.copy(selection = TextRange(12))
        rule.waitForIdle()
        val focusBeforeSend = state.focusRequest
        rule.onNodeWithTag("composer-expand").performClick()
        rule.onNodeWithTag("composer-expanded").assertIsDisplayed()
        rule.onNodeWithTag("composer-expanded-input").performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        rule.onNodeWithTag("composer-expanded").assertDoesNotExist()
        assertEquals(1, sent)
        assertEquals(long, state.value.text)
        assertEquals(TextRange(12), state.value.selection)
        assertEquals("hardware send must not request small-field focus", focusBeforeSend, state.focusRequest)
        assertFalse(state.focused)

        val focusBeforeEscape = state.focusRequest
        rule.onNodeWithTag("composer-expand").performClick()
        rule.onNodeWithTag("composer-expanded-input").performKeyInput { pressKey(Key.Escape) }
        rule.onNodeWithTag("composer-expanded").assertDoesNotExist()
        assertEquals(1, sent)
        assertEquals(long, state.value.text)
        assertEquals(TextRange(12), state.value.selection)
        assertEquals("Escape restores small-field focus", focusBeforeEscape + 1, state.focusRequest)
        assertTrue(state.focused)
    }

    @Test fun compactKeepsHardwareSendShortcutsWithoutInstallingDropTarget() {
        val state = ChatComposerState().apply { value = TextFieldValue("hello", TextRange(5)) }
        var sent = 0
        show(state, large = false) { sent++ }
        rule.onNodeWithTag("composer-drop-target").assertDoesNotExist()
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(1, sent)
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.MetaLeft) { pressKey(Key.NumPadEnter) }
        }
        assertEquals(2, sent)
    }

    @Test fun returnKeySendsTogglesLiveAndSupportsHardwareEnterShiftEnterAndExpandedEditor() {
        val store = AppStyleStore(appContext())
        val long = (1..9).joinToString("\n") { "line $it with enough words to wrap in the editor" }
        val state = ChatComposerState().apply { value = TextFieldValue("hello", TextRange(5)) }
        var sent = 0
        show(state, large = false, styleStore = store) { sent++ }

        // 1. Default off: plain Return inserts a newline and does not send.
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            pressKey(Key.Enter)
        }
        assertEquals(0, sent)
        assertEquals("hello\n", state.value.text)

        // 2. Toggle Return Key Sends on live: plain Enter and NumPadEnter send without inserting newlines.
        rule.runOnIdle { store.setReturnKeySends(true) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            pressKey(Key.Enter)
        }
        assertEquals(1, sent)
        assertEquals("hello\n", state.value.text)

        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            pressKey(Key.NumPadEnter)
        }
        assertEquals(2, sent)

        // 3. Shift+Enter and Alt/Option+Enter still insert newlines without sending.
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) }
        }
        assertEquals(2, sent)
        assertEquals("hello\n\n", state.value.text)

        // 4. Empty draft with Return Key Sends on neither sends nor adds a blank newline.
        state.value = TextFieldValue()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            pressKey(Key.Enter)
        }
        assertEquals(2, sent)
        assertEquals("", state.value.text)

        // 5. Active IME composition never sends on Return even when Return Key Sends is on.
        state.value = TextFieldValue("中文", TextRange(2), TextRange(0, 2))
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            pressKey(Key.Enter)
        }
        assertEquals(2, sent)

        // 6. Full-screen ExpandedComposer keeps plain Return as a newline while Ctrl/Meta+Return send.
        state.value = TextFieldValue(long, TextRange(long.length))
        rule.waitForIdle()
        rule.onNodeWithTag("composer-expand").performClick()
        rule.onNodeWithTag("composer-expanded").assertIsDisplayed()
        rule.onNodeWithTag("composer-expanded-input").performKeyInput {
            pressKey(Key.Enter)
        }
        assertEquals(2, sent)
        assertTrue(state.value.text.endsWith("\n"))
        rule.onNodeWithTag("composer-expanded-input").performKeyInput {
            withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) }
        }
        rule.onNodeWithTag("composer-expanded").assertDoesNotExist()
        assertEquals(3, sent)
    }

    @Test fun returnKeySendsConfiguresImeActionSendAndInterceptsImeCommittedNewlineWithSingleTapHaptic() {
        val store = AppStyleStore(appContext()).apply { setReturnKeySends(true) }
        val played = mutableListOf<HapticFeedbackType>()
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                played += hapticFeedbackType
            }
        }
        val state = ChatComposerState().apply { value = TextFieldValue("hello", TextRange(5)) }
        val sentTexts = mutableListOf<String>()
        show(state, large = false, styleStore = store, haptics = haptics) {
            sentTexts += state.value.text
        }

        // 1. Software keyboard ImeAction.Send triggers send once with a single Haptic.Tap.
        rule.onNode(hasSetTextAction() and isFocused()).performImeAction()
        rule.waitForIdle()
        assertEquals(listOf("hello"), sentTexts)
        assertEquals(listOf(Haptic.Tap.feedbackType()), played)

        // 2. While IME is composing, ImeAction.Send does not misfire.
        played.clear()
        state.value = TextFieldValue("中文", TextRange(2), TextRange(0, 2))
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performImeAction()
        rule.waitForIdle()
        assertEquals(1, sentTexts.size)
        assertTrue(played.isEmpty())

        // 3. Real-device IME fallback: when Chinese/Samsung/Gboard IME intercepts Bluetooth Enter and commits "\n"
        // via InputConnection.commitText("\n", 1), the newline is stripped, send fires once with a single Haptic.Tap,
        // and subsequent typing appends cleanly without a residual newline in EditProcessor.
        state.value = TextFieldValue("hello", TextRange(5))
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performTextInput("\n")
        rule.waitForIdle()
        assertEquals(listOf("hello", "hello"), sentTexts)
        assertEquals("newline must be stripped before send", "hello", state.value.text)
        assertEquals(listOf(Haptic.Tap.feedbackType()), played)
        rule.onNode(hasSetTextAction() and isFocused()).performTextInput("!")
        rule.waitForIdle()
        assertEquals("hello!", state.value.text)

        // 4. Empty draft receiving an IME-committed "\n" strips the blank newline and does not send.
        played.clear()
        state.value = TextFieldValue()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).performTextInput("\n")
        rule.waitForIdle()
        assertEquals(2, sentTexts.size)
        assertEquals("", state.value.text)
        assertTrue(played.isEmpty())

        // 5. Pasting multi-line text keeps the newlines and does not auto-send.
        rule.onNode(hasSetTextAction() and isFocused()).performTextInput("line1\nline2")
        rule.waitForIdle()
        assertEquals(2, sentTexts.size)
        assertEquals("line1\nline2", state.value.text)
    }

    @Test fun imeCommittedNewlineWhileCtrlOrMetaHeldSendsEvenWhenReturnKeySendsIsOff() {
        val store = AppStyleStore(appContext())
        val played = mutableListOf<HapticFeedbackType>()
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                played += hapticFeedbackType
            }
        }
        val state = ChatComposerState().apply { value = TextFieldValue("你好", TextRange(2)) }
        val sentTexts = mutableListOf<String>()
        show(state, large = true, styleStore = store, haptics = haptics) {
            sentTexts += state.value.text
        }
        val field = rule.onNode(hasSetTextAction() and isFocused())
        // Simulate macOS Bluetooth keyboard holding Command (MetaLeft) while a Chinese/Samsung IME consumes
        // KEYCODE_ENTER in InputMethodService.onKeyDown and commits "\n" over InputConnection.
        field.performKeyInput { keyDown(Key.MetaLeft) }
        field.performTextInput("\n")
        field.performKeyInput { keyUp(Key.MetaLeft) }
        rule.waitForIdle()
        assertEquals(listOf("你好"), sentTexts)
        assertEquals("你好", state.value.text)
        assertEquals(listOf(Haptic.Tap.feedbackType()), played)
    }

    @Test fun hardwareSendInterceptsBarePermissionsInsteadOfSending() {
        val state = ChatComposerState().apply { value = TextFieldValue(" /permissions ", TextRange(14)) }
        var sent = 0
        var opened = 0
        show(state, onPermissions = { opened++ }) { sent++ }
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(1, opened)
        assertEquals(0, sent)
        assertEquals("", state.value.text)
    }

    @Test fun hardwareSendWithExtraContentKeepsPermissionsAsMessage() {
        val state = ChatComposerState().apply { value = TextFieldValue("/permissions", TextRange(12)) }
        var sent = 0
        var opened = 0
        show(state, extraContent = true, onPermissions = { opened++ }) { sent++ }
        rule.onNode(hasSetTextAction() and isFocused()).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
        }
        assertEquals(0, opened)
        assertEquals(1, sent)
    }
}
