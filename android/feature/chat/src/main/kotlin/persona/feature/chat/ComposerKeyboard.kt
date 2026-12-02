package persona.feature.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import persona.core.designsystem.AdaptiveProbe
import persona.core.designsystem.ComposerExpandInset
import persona.core.designsystem.Haptic
import persona.core.designsystem.InterfaceContent
import persona.core.designsystem.LocalAppStyleStore
import persona.core.designsystem.LocalComposerHardware
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.hardwareShortcutTextInput
import persona.core.designsystem.rememberHaptics

/** The small set of hardware keys the chat composer handles; everything else belongs to the field or shell. */
internal enum class ComposerKey { Enter, Escape, Paste, Other }

internal enum class ComposerKeyPress { Down, Up }

internal data class ComposerKeyInput(
    val key: ComposerKey,
    val press: ComposerKeyPress,
    val repeatCount: Int,
    val ctrlPressed: Boolean,
    val metaPressed: Boolean,
    val shiftPressed: Boolean,
    val composing: Boolean,
    val canSend: Boolean,
    val hasContent: Boolean,
    val blocked: Boolean,
    val expandedEditor: Boolean = false,
    val altPressed: Boolean = false,
    val returnKeySends: Boolean = false,
    val canPasteImage: Boolean = false,
    val clipboardHasImage: Boolean = false,
)

internal enum class ComposerKeyAction { PassThrough, Consume, Send, Collapse, PasteImage }

/**
 * Hardware-key policy for the composer across all window sizes.
 * - `Ctrl+Enter` and `Cmd/Meta+Enter` always trigger a send attempt (including in [ComposerKeyInput.expandedEditor]).
 * - When [ComposerKeyInput.returnKeySends] is on (#8178) and not in [ComposerKeyInput.expandedEditor], plain `Enter`
 *   (without `Shift` or `Alt/Option`) also triggers a send attempt, while `Shift+Enter` and `Alt/Option+Enter` insert a newline.
 * - A send combination is consumed even when Send is disabled or empty, so it cannot turn into a blank newline; only its
 *   first key-down sends.
 * - `Ctrl+V` and `Cmd/Meta+V` (without `Alt/Option`) on key-down paste the current clipboard picture when
 *   [ComposerKeyInput.canPasteImage] and [ComposerKeyInput.clipboardHasImage] are true; non-image clips pass through to text paste.
 * - IME composition (#2203) always gets first refusal, including Escape cancelling the current composition.
 */
internal fun composerKeyAction(input: ComposerKeyInput): ComposerKeyAction {
    if (input.composing) return ComposerKeyAction.PassThrough
    if (input.key == ComposerKey.Escape && input.expandedEditor) {
        return if (input.press == ComposerKeyPress.Down && input.repeatCount == 0) ComposerKeyAction.Collapse
        else ComposerKeyAction.Consume
    }
    if (input.key == ComposerKey.Paste) {
        val chordPaste = (input.ctrlPressed || input.metaPressed) && !input.altPressed
        if (input.press != ComposerKeyPress.Down || !chordPaste || !input.canPasteImage || !input.clipboardHasImage) {
            return ComposerKeyAction.PassThrough
        }
        return if (input.repeatCount == 0) ComposerKeyAction.PasteImage else ComposerKeyAction.Consume
    }
    if (input.key != ComposerKey.Enter) return ComposerKeyAction.PassThrough
    val chordSend = input.ctrlPressed || input.metaPressed
    val plainReturnSend = input.returnKeySends && !input.expandedEditor && !input.shiftPressed && !input.altPressed
    if (!chordSend && !plainReturnSend) return ComposerKeyAction.PassThrough
    if (input.press == ComposerKeyPress.Up || input.repeatCount > 0) return ComposerKeyAction.Consume
    if (!input.canSend || !input.hasContent || input.blocked) return ComposerKeyAction.Consume
    return ComposerKeyAction.Send
}

/**
 * True when [newText] is [oldText] with a single `'\n'` inserted at the caret and nothing else changed
 * (one Return key edit through `InputConnection.commitText("\n", 1)`, not a multi-character paste or replacement).
 */
internal fun composerBreakTyped(oldText: String, newText: String): Boolean {
    if (newText.length != oldText.length + 1) return false
    var i = 0
    while (i < oldText.length && oldText[i] == newText[i]) {
        i++
    }
    if (newText[i] != '\n') return false
    return newText.regionMatches(i + 1, oldText, i, oldText.length - i)
}

/**
 * Fallback policy for Android IMEs (Chinese Pinyin, Samsung Keyboard, Gboard) that intercept physical Bluetooth/macOS
 * `KEYCODE_ENTER` in `InputMethodService.onKeyDown` and commit `"\n"` directly via `InputConnection.commitText("\n", 1)`,
 * bypassing `onPreviewKeyEvent` and `ImeAction.Send`:
 * - In the full-screen [expandedEditor], an inserted newline always stays a newline.
 * - When [returnKeySends] is on (without Shift/Alt held) or [ctrlOrMetaHeld] is active from an ongoing hardware chord,
 *   and neither [wasComposing] nor [isComposing] is true (#2203), a single inserted `'\n'` is stripped:
 *   returns [ComposerKeyAction.Send] when sendable, or [ComposerKeyAction.Consume] to drop the blank line when empty/blocked.
 */
internal fun composerInsertedBreakAction(
    oldText: String,
    newText: String,
    returnKeySends: Boolean,
    ctrlOrMetaHeld: Boolean = false,
    shiftOrAltHeld: Boolean = false,
    lineBreakAllowed: Boolean = false,
    wasComposing: Boolean,
    isComposing: Boolean,
    canSend: Boolean,
    hasContent: Boolean,
    blocked: Boolean,
    expandedEditor: Boolean = false,
): ComposerKeyAction {
    if (expandedEditor) return ComposerKeyAction.PassThrough
    if (!returnKeySends && !ctrlOrMetaHeld) return ComposerKeyAction.PassThrough
    if (wasComposing || isComposing) return ComposerKeyAction.PassThrough
    if (!ctrlOrMetaHeld && (shiftOrAltHeld || lineBreakAllowed)) return ComposerKeyAction.PassThrough
    if (!composerBreakTyped(oldText, newText)) return ComposerKeyAction.PassThrough
    if (!canSend || !hasContent || blocked) return ComposerKeyAction.Consume
    return ComposerKeyAction.Send
}

internal fun KeyEvent.composerKey(): ComposerKey {
    val nativeCode = nativeKeyEvent.keyCode
    return when {
        key == Key.Enter || key == Key.NumPadEnter ||
            nativeCode == android.view.KeyEvent.KEYCODE_ENTER ||
            nativeCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> ComposerKey.Enter
        key == Key.Escape || nativeCode == android.view.KeyEvent.KEYCODE_ESCAPE -> ComposerKey.Escape
        key == Key.V || nativeCode == android.view.KeyEvent.KEYCODE_V -> ComposerKey.Paste
        else -> ComposerKey.Other
    }
}

internal fun KeyEvent.hasCtrlModifier(): Boolean =
    isCtrlPressed || nativeKeyEvent.isCtrlPressed ||
        (nativeKeyEvent.metaState and android.view.KeyEvent.META_CTRL_MASK) != 0

internal fun KeyEvent.hasMetaModifier(): Boolean =
    isMetaPressed || nativeKeyEvent.isMetaPressed ||
        (nativeKeyEvent.metaState and android.view.KeyEvent.META_META_MASK) != 0

internal fun KeyEvent.hasShiftModifier(): Boolean =
    isShiftPressed || nativeKeyEvent.isShiftPressed ||
        (nativeKeyEvent.metaState and android.view.KeyEvent.META_SHIFT_MASK) != 0

internal fun KeyEvent.hasAltModifier(): Boolean =
    isAltPressed || nativeKeyEvent.isAltPressed ||
        (nativeKeyEvent.metaState and android.view.KeyEvent.META_ALT_MASK) != 0

/**
 * Tracks live hardware modifier key downs/ups on the focused text field.
 *
 * On Android with Chinese / Samsung / Gboard IMEs and a Bluetooth/macOS keyboard, bare modifier presses (`Ctrl`, `Cmd/Meta`,
 * `Shift`, `Alt/Option`) pass through `InputMethodService.onKeyDown` to `onPreviewKeyEvent`, whereas the subsequent
 * `KEYCODE_ENTER` press is often consumed by the IME and turned into `InputConnection.commitText("\n", 1)` or a synthetic
 * `KeyEvent` with `metaState = 0`. Tracking the held modifiers lets both `onPreviewKeyEvent` and the `onValueChange`
 * single-newline fallback distinguish `Ctrl/Cmd+Enter`, `Shift/Alt+Enter`, and plain `Enter`.
 */
internal class ComposerModifierTracker {
    var ctrlHeld: Boolean = false
        private set
    var metaHeld: Boolean = false
        private set
    var shiftHeld: Boolean = false
        private set
    var altHeld: Boolean = false
        private set
    var lineBreakAllowed: Boolean = false

    fun reset() {
        ctrlHeld = false
        metaHeld = false
        shiftHeld = false
        altHeld = false
        lineBreakAllowed = false
    }

    fun onKeyEvent(event: KeyEvent) {
        val down = event.type == KeyEventType.KeyDown
        val nativeCode = event.nativeKeyEvent.keyCode
        when {
            event.key == Key.CtrlLeft || event.key == Key.CtrlRight ||
                nativeCode == android.view.KeyEvent.KEYCODE_CTRL_LEFT ||
                nativeCode == android.view.KeyEvent.KEYCODE_CTRL_RIGHT -> {
                ctrlHeld = down
            }
            event.key == Key.MetaLeft || event.key == Key.MetaRight ||
                nativeCode == android.view.KeyEvent.KEYCODE_META_LEFT ||
                nativeCode == android.view.KeyEvent.KEYCODE_META_RIGHT -> {
                metaHeld = down
            }
            event.key == Key.ShiftLeft || event.key == Key.ShiftRight ||
                nativeCode == android.view.KeyEvent.KEYCODE_SHIFT_LEFT ||
                nativeCode == android.view.KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                shiftHeld = down
            }
            event.key == Key.AltLeft || event.key == Key.AltRight ||
                nativeCode == android.view.KeyEvent.KEYCODE_ALT_LEFT ||
                nativeCode == android.view.KeyEvent.KEYCODE_ALT_RIGHT -> {
                altHeld = down
            }
            event.composerKey() != ComposerKey.Enter -> {
                ctrlHeld = event.hasCtrlModifier()
                metaHeld = event.hasMetaModifier()
                shiftHeld = event.hasShiftModifier()
                altHeld = event.hasAltModifier()
            }
        }
    }

    fun effectiveCtrl(event: KeyEvent): Boolean = event.hasCtrlModifier() || ctrlHeld
    fun effectiveMeta(event: KeyEvent): Boolean = event.hasMetaModifier() || metaHeld
    fun effectiveShift(event: KeyEvent): Boolean = event.hasShiftModifier() || shiftHeld
    fun effectiveAlt(event: KeyEvent): Boolean = event.hasAltModifier() || altHeld
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ComposerTextField(
    state: ChatComposerState,
    enabled: Boolean,
    canSend: Boolean,
    hasContent: Boolean,
    blocked: Boolean,
    offersExpand: Boolean,
    growLines: Int,
    placeholder: String,
    placeholderMaxLines: Int,
    adaptiveProbePage: String,
    focusRequester: FocusRequester,
    canPasteImage: Boolean = false,
    clipboardImages: ClipboardImages? = null,
    onLineCount: (Int) -> Unit,
    onSend: () -> Unit,
    onPasteImages: () -> Unit = {},
) {
    val sendFlight = LocalChatSendFlight.current
    val hardware = LocalComposerHardware.current
    val returnKeySends = LocalAppStyleStore.current?.returnKeySends?.collectAsState()?.value ?: false
    val haptics = rememberHaptics()
    val tracker = remember { ComposerModifierTracker() }
    var rejectedEditTick by remember { mutableIntStateOf(0) }
    val effectiveCanSend = if (hardware != null) hardware.send != null else canSend
    val triggerSend: () -> Unit = {
        if (hardware != null) {
            hardware.send?.invoke()
        } else if (canSend && hasContent && !blocked) {
            haptics(Haptic.Tap)
            onSend()
        }
    }
    val tick = rejectedEditTick
    BasicTextField(
        value = state.value,
        onValueChange = { newValue ->
            if (tick < 0) return@BasicTextField
            val oldValue = state.value
            val allowBreak = tracker.lineBreakAllowed
            tracker.lineBreakAllowed = false
            when (
                composerInsertedBreakAction(
                    oldText = oldValue.text,
                    newText = newValue.text,
                    returnKeySends = returnKeySends,
                    ctrlOrMetaHeld = tracker.ctrlHeld || tracker.metaHeld,
                    shiftOrAltHeld = tracker.shiftHeld || tracker.altHeld,
                    lineBreakAllowed = allowBreak,
                    wasComposing = oldValue.composition != null,
                    isComposing = newValue.composition != null,
                    canSend = effectiveCanSend,
                    hasContent = hasContent,
                    blocked = blocked,
                )
            ) {
                ComposerKeyAction.Send -> {
                    rejectedEditTick++
                    state.value = oldValue
                    triggerSend()
                }
                ComposerKeyAction.Consume -> {
                    rejectedEditTick++
                    state.value = oldValue
                }
                ComposerKeyAction.PassThrough,
                ComposerKeyAction.Collapse,
                ComposerKeyAction.PasteImage -> {
                    state.beginEdit()
                    state.value = newValue
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (AdaptiveProbe.enabled) {
                    Modifier.semantics { testTagsAsResourceId = true }.testTag("chat-composer-field")
                } else {
                    Modifier
                },
            )
            .then(if (offersExpand) Modifier.padding(end = ComposerExpandInset) else Modifier)
            .then(
                if (sendFlight != null) {
                    Modifier.onGloballyPositioned { coords ->
                        if (coords.isAttached) sendFlight.reportSourceBounds(coords.boundsInRoot())
                    }
                } else {
                    Modifier
                },
            )
            .focusRequester(focusRequester)
            .onFocusChanged {
                if (!it.isFocused) tracker.reset()
                state.focused = it.isFocused
                if (AdaptiveProbe.enabled) AdaptiveProbe.publishComposerFocus(adaptiveProbePage, it.isFocused)
            }
            .onPreviewKeyEvent { event ->
                tracker.onKeyEvent(event)
                val key = event.composerKey()
                val ctrl = tracker.effectiveCtrl(event)
                val meta = tracker.effectiveMeta(event)
                val shift = tracker.effectiveShift(event)
                val alt = tracker.effectiveAlt(event)
                val composing = state.value.composition != null
                val press = if (event.type == KeyEventType.KeyDown) ComposerKeyPress.Down else ComposerKeyPress.Up
                val clipboardHasImage = key == ComposerKey.Paste && press == ComposerKeyPress.Down &&
                    (ctrl || meta) && !alt && !composing && canPasteImage && clipboardImages?.hasImage == true
                val action = composerKeyAction(
                    ComposerKeyInput(
                        key = key,
                        press = press,
                        repeatCount = event.nativeKeyEvent.repeatCount,
                        ctrlPressed = ctrl,
                        metaPressed = meta,
                        shiftPressed = shift,
                        composing = composing,
                        canSend = effectiveCanSend,
                        hasContent = hasContent,
                        blocked = blocked,
                        altPressed = alt,
                        returnKeySends = returnKeySends,
                        canPasteImage = canPasteImage,
                        clipboardHasImage = clipboardHasImage,
                    ),
                )
                if (key == ComposerKey.Enter && event.type == KeyEventType.KeyDown && !composing && !ctrl && !meta && (shift || alt)) {
                    tracker.lineBreakAllowed = true
                }
                when (action) {
                    ComposerKeyAction.Send -> {
                        triggerSend()
                        true
                    }
                    ComposerKeyAction.PasteImage -> {
                        onPasteImages()
                        true
                    }
                    ComposerKeyAction.Consume -> true
                    ComposerKeyAction.Collapse,
                    ComposerKeyAction.PassThrough -> false
                }
            }
            .hardwareShortcutTextInput { state.value.composition == null },
        maxLines = growLines,
        onTextLayout = {
            onLineCount(it.lineCount)
            sendFlight?.reportComposerLineCount(it.lineCount)
        },
        enabled = enabled,
        textStyle = PersonaTheme.type.body.copy(color = PersonaTheme.palette.ink),
        cursorBrush = SolidColor(PersonaTheme.palette.ink),
        keyboardOptions = if (returnKeySends) KeyboardOptions(imeAction = ImeAction.Send) else KeyboardOptions.Default,
        keyboardActions = KeyboardActions(
            onSend = {
                if ((returnKeySends || tracker.ctrlHeld || tracker.metaHeld) && state.value.composition == null) {
                    triggerSend()
                }
            },
            onDone = {
                if ((returnKeySends || tracker.ctrlHeld || tracker.metaHeld) && state.value.composition == null) {
                    triggerSend()
                }
            },
        ),
        decorationBox = { field ->
            Box {
                if (state.value.text.isEmpty()) InterfaceContent {
                    Text(
                        placeholder,
                        style = PersonaTheme.type.body,
                        color = PersonaTheme.palette.ink3,
                        maxLines = placeholderMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                field()
            }
        },
    )
}
