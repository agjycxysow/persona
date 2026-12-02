package persona.feature.chat

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent as AndroidKeyEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import persona.core.contracts.SessionKey
import persona.core.contracts.api.ChatComposerService
import persona.core.contracts.api.ComposerDelivery
import persona.core.contracts.api.DraftUploadState
import persona.core.designsystem.AppStyle
import persona.core.designsystem.PersonaTheme

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w400dp-h900dp-xhdpi")
class ComposerPasteUiTest {
    @get:Rule val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)
    private val session = SessionKey("box", "s1")
    private val service = object : ChatComposerService {
        override val deliveries = MutableStateFlow(emptyMap<String, ComposerDelivery>())
        override suspend fun upload(session: SessionKey, name: String, file: File) = "/remote/$name"
        override suspend fun interrupt(session: SessionKey) {}
        override suspend fun retryRefused(clientMessageId: String, clearDraft: Boolean): ComposerDelivery = error("unused")
    }

    @Before fun setUp() {
        useChatFileProvider(context)
        clipboard.clearPrimaryClip()
    }

    @After fun cleanUp() {
        clipboard.clearPrimaryClip()
        File(context.cacheDir, "chat-captures").deleteRecursively()
    }

    private fun imageUri(name: String): Uri {
        val dir = File(context.cacheDir, "chat-captures").apply { mkdirs() }
        val file = File(dir, name)
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return FileProvider.getUriForFile(context, "${context.packageName}.chat.files", file)
    }

    private fun copyImage(name: String, fallbackText: String? = null) {
        val uri = imageUri(name)
        val clip = if (fallbackText == null) {
            ClipData(ClipDescription(name, arrayOf("image/png")), ClipData.Item(uri))
        } else {
            ClipData(ClipDescription(name, arrayOf("image/png", "text/plain")), ClipData.Item(fallbackText, null, uri))
        }
        clipboard.setPrimaryClip(clip)
    }

    /**
     * Dispatches a hardware `V` key-down/up chord whose `getUnicodeChar` returns 0 when Ctrl/Meta is held,
     * matching Android's native `KeyCharacterMap` (Robolectric's `ShadowKeyCharacterMap` otherwise reports `'v'`
     * even under `META_CTRL_ON`, causing `BasicTextField` to treat `Ctrl+V` as a typed `'v'` character).
     */
    private fun dispatchChordV(view: View, modifiers: Int): Boolean {
        fun keyEvent(action: Int) = object : AndroidKeyEvent(0L, 0L, action, KEYCODE_V, 0, modifiers) {
            override fun getUnicodeChar(): Int = 0
            override fun getUnicodeChar(metaState: Int): Int = 0
        }
        var consumedDown = false
        rule.runOnUiThread {
            consumedDown = view.dispatchKeyEvent(keyEvent(AndroidKeyEvent.ACTION_DOWN))
            view.dispatchKeyEvent(keyEvent(AndroidKeyEvent.ACTION_UP))
        }
        rule.waitForIdle()
        return consumedDown
    }

    private fun awaitAttachmentCount(state: ChatComposerState, expected: Int) {
        rule.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            state.attachments.size == expected &&
                state.attachments.all { it.uploadState == DraftUploadState.Uploaded }
        }
        rule.waitForIdle()
    }

    @Test fun pasteImageChipWorksAcrossBriefBoardAndGlassForDismissAndPaste() {
        var style by mutableStateOf(AppStyle.Brief)
        val state = ChatComposerState()
        val notices = mutableListOf<String>()
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true, style = style) {
                LargeWindowComposer(
                    session = session,
                    state = state,
                    working = false,
                    sending = false,
                    canClear = false,
                    service = service,
                    upload = { _, _, attachment, _ -> "/remote/${attachment.name}" },
                    onSend = {},
                    onCommand = {},
                    onNotice = { notices += it },
                )
            }
        }

        for ((index, currentStyle) in listOf(AppStyle.Brief, AppStyle.Board, AppStyle.Glass).withIndex()) {
            rule.runOnIdle {
                style = currentStyle
                state.attachments = emptyList()
            }
            rule.waitForIdle()
            // Each style renders its own ComposerFrame branch; focus the active style's field.
            rule.onNode(hasSetTextAction()).performClick()
            rule.waitForIdle()

            // 1. Copy an image -> PasteImageChip appears in this style; tapping Don't paste dismisses it.
            rule.runOnIdle { copyImage("dismiss-$index.png") }
            rule.waitForIdle()
            rule.onNodeWithTag("composer-paste-image").assertIsDisplayed()
            rule.onNodeWithContentDescription(context.getString(R.string.chat_paste_dont)).performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("composer-paste-image").assertDoesNotExist()
            assertTrue("dismissing chip in $currentStyle must not attach image", state.attachments.isEmpty())

            // 2. Copy a fresh image -> PasteImageChip appears again; tapping Paste attaches the image.
            rule.runOnIdle { copyImage("paste-$index.png") }
            rule.waitForIdle()
            rule.onNodeWithTag("composer-paste-image").assertIsDisplayed()
            rule.onNodeWithText(context.getString(R.string.chat_paste_image)).performClick()
            awaitAttachmentCount(state, 1)
            rule.onNodeWithTag("composer-paste-image").assertDoesNotExist()
            assertTrue("pasted attachment in $currentStyle must be an image", state.attachments.single().image)
        }
        assertTrue(notices.isEmpty())
    }

    @Test fun ctrlVAndMetaVPasteClipboardImageAndConsumeKeyEventEvenAfterChipDismissed() {
        val state = ChatComposerState().apply { value = TextFieldValue("draft ", TextRange(6)) }
        var unconsumedVKeyDowns = 0
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true, style = AppStyle.Brief) {
                Box(
                    Modifier.onKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.V) unconsumedVKeyDowns++
                        false
                    },
                ) {
                    LargeWindowComposer(
                        session = session,
                        state = state,
                        working = false,
                        sending = false,
                        canClear = false,
                        service = service,
                        upload = { _, _, attachment, _ -> "/remote/${attachment.name}" },
                        onSend = {},
                        onCommand = {},
                        onNotice = {},
                    )
                }
            }
        }
        val field = rule.onNode(hasSetTextAction())
        field.performClick()
        rule.waitForIdle()

        // Copy an image with fallback text, then dismiss the chip via ✕.
        rule.runOnIdle { copyImage("ctrl-v.png", fallbackText = "should-not-paste-as-text") }
        rule.waitForIdle()
        rule.onNodeWithTag("composer-paste-image").assertIsDisplayed()
        rule.onNodeWithContentDescription(context.getString(R.string.chat_paste_dont)).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("composer-paste-image").assertDoesNotExist()

        // Explicit Ctrl+V still pastes the dismissed clipboard image and consumes the event before text paste.
        field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.V) } }
        awaitAttachmentCount(state, 1)
        assertEquals("draft ", state.value.text)
        assertEquals(0, unconsumedVKeyDowns)

        // Meta+V pastes a newly copied clipboard image, dismisses the chip, and consumes the event.
        rule.runOnIdle { copyImage("meta-v.png", fallbackText = "also-not-text") }
        rule.waitForIdle()
        rule.onNodeWithTag("composer-paste-image").assertIsDisplayed()
        field.performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.V) } }
        awaitAttachmentCount(state, 2)
        rule.onNodeWithTag("composer-paste-image").assertDoesNotExist()
        assertEquals("draft ", state.value.text)
        assertEquals(0, unconsumedVKeyDowns)
    }

    @Test fun plainTextEmptyAltDisabledSendingAndNullServiceAreNotIntercepted() {
        var sending by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        var activeService by mutableStateOf<ChatComposerService?>(service)
        val state = ChatComposerState().apply { value = TextFieldValue("hi ", TextRange(3)) }
        val notices = mutableListOf<String>()
        var unconsumedVKeyDowns = 0
        lateinit var composeView: View

        rule.setContent {
            composeView = LocalView.current
            PersonaTheme(darkTheme = false, reduceMotion = true, style = AppStyle.Board) {
                Box(
                    Modifier.onKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.V) unconsumedVKeyDowns++
                        false
                    },
                ) {
                    LargeWindowComposer(
                        session = session,
                        state = state,
                        working = false,
                        sending = sending,
                        canClear = false,
                        service = activeService,
                        enabled = enabled,
                        upload = { _, _, attachment, _ -> "/remote/${attachment.name}" },
                        onSend = {},
                        onCommand = {},
                        onNotice = { notices += it },
                    )
                }
            }
        }
        rule.onNode(hasSetTextAction()).performClick()
        rule.waitForIdle()

        // 1. Plain-text clipboard: Ctrl+V passes through to BasicTextField's native text paste.
        rule.runOnIdle { clipboard.setPrimaryClip(ClipData.newPlainText("words", "there")) }
        rule.waitForIdle()
        assertTrue(dispatchChordV(composeView, AndroidKeyEvent.META_CTRL_ON))
        assertEquals("hi there", state.value.text)
        assertTrue(state.attachments.isEmpty())

        // 2. Empty clipboard: Ctrl+V passes through without pasting an attachment or emitting a notice.
        rule.runOnIdle { clipboard.clearPrimaryClip() }
        rule.waitForIdle()
        dispatchChordV(composeView, AndroidKeyEvent.META_CTRL_ON)
        assertEquals("hi there", state.value.text)
        assertTrue(state.attachments.isEmpty())
        assertTrue(notices.isEmpty())

        // 3. Alt+Ctrl+V with an image on the clipboard: not intercepted (returns false and reaches parent onKeyEvent).
        rule.runOnIdle { copyImage("alt-ctrl-v.png") }
        rule.waitForIdle()
        unconsumedVKeyDowns = 0
        assertFalse(dispatchChordV(composeView, AndroidKeyEvent.META_CTRL_ON or AndroidKeyEvent.META_ALT_ON))
        assertEquals(1, unconsumedVKeyDowns)
        assertTrue(state.attachments.isEmpty())

        // 4. sending = true: Ctrl+V is not intercepted for image paste; fallback text passes through to the field.
        rule.runOnIdle {
            sending = true
            copyImage("sending.png", fallbackText = "!")
        }
        rule.waitForIdle()
        dispatchChordV(composeView, AndroidKeyEvent.META_CTRL_ON)
        assertEquals("hi there!", state.value.text)
        assertTrue(state.attachments.isEmpty())

        // 5. service = null: Meta+V is not intercepted for image paste.
        rule.runOnIdle {
            sending = false
            activeService = null
            copyImage("no-service.png")
        }
        rule.waitForIdle()
        dispatchChordV(composeView, AndroidKeyEvent.META_META_ON)
        assertTrue(state.attachments.isEmpty())

        // 6. enabled = false: Ctrl+V is not intercepted (returns false) and attaches nothing.
        rule.runOnIdle {
            activeService = service
            enabled = false
            copyImage("disabled.png")
        }
        rule.waitForIdle()
        assertFalse(dispatchChordV(composeView, AndroidKeyEvent.META_CTRL_ON))
        assertTrue(state.attachments.isEmpty())
        assertTrue(notices.isEmpty())
    }
}
