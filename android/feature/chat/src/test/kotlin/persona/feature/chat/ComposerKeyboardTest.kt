package persona.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerKeyboardTest {
    private fun input(
        key: ComposerKey = ComposerKey.Enter,
        press: ComposerKeyPress = ComposerKeyPress.Down,
        repeatCount: Int = 0,
        ctrl: Boolean = false,
        meta: Boolean = false,
        shift: Boolean = false,
        composing: Boolean = false,
        canSend: Boolean = true,
        hasContent: Boolean = true,
        blocked: Boolean = false,
        expanded: Boolean = false,
        alt: Boolean = false,
        returnKeySends: Boolean = false,
    ) = ComposerKeyInput(
        key = key,
        press = press,
        repeatCount = repeatCount,
        ctrlPressed = ctrl,
        metaPressed = meta,
        shiftPressed = shift,
        composing = composing,
        canSend = canSend,
        hasContent = hasContent,
        blocked = blocked,
        expandedEditor = expanded,
        altPressed = alt,
        returnKeySends = returnKeySends,
    )

    @Test fun ordinaryAndShiftReturnStayWithTheField() {
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input()))
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(shift = true)))
    }

    @Test fun returnKeySendsMakesPlainEnterSendWhileShiftAndAltEnterInsertLines() {
        assertEquals(ComposerKeyAction.Send, composerKeyAction(input(returnKeySends = true)))
        assertEquals(ComposerKeyAction.Consume, composerKeyAction(input(returnKeySends = true, repeatCount = 1)))
        assertEquals(ComposerKeyAction.Consume, composerKeyAction(input(returnKeySends = true, press = ComposerKeyPress.Up)))
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(returnKeySends = true, shift = true)))
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(returnKeySends = true, alt = true)))
        // Full-screen expanded editor always keeps plain Return as a new line; Ctrl/Meta+Return still send.
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(returnKeySends = true, expanded = true)))
        assertEquals(ComposerKeyAction.Send, composerKeyAction(input(returnKeySends = true, ctrl = true, expanded = true)))
        assertEquals(ComposerKeyAction.Send, composerKeyAction(input(returnKeySends = true, meta = true, expanded = true)))
    }

    @Test fun ctrlAndMetaReturnSendOnlyTheFirstKeyDown() {
        assertEquals(ComposerKeyAction.Send, composerKeyAction(input(ctrl = true)))
        assertEquals(ComposerKeyAction.Send, composerKeyAction(input(meta = true)))
        assertEquals(ComposerKeyAction.Consume, composerKeyAction(input(ctrl = true, repeatCount = 1)))
        assertEquals(ComposerKeyAction.Consume, composerKeyAction(input(ctrl = true, press = ComposerKeyPress.Up)))
    }

    @Test fun unavailableSendConsumesWithoutSending() {
        for (unavailable in listOf(
            input(ctrl = true, canSend = false),
            input(ctrl = true, hasContent = false),
            input(ctrl = true, blocked = true),
            input(returnKeySends = true, canSend = false),
            input(returnKeySends = true, hasContent = false),
            input(returnKeySends = true, blocked = true),
        )) assertEquals(ComposerKeyAction.Consume, composerKeyAction(unavailable))
    }

    @Test fun imeCompositionOwnsEveryKeyUntilCommitted() {
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(ctrl = true, composing = true)))
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(meta = true, composing = true)))
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(returnKeySends = true, composing = true)))
        assertEquals(ComposerKeyAction.PassThrough,
            composerKeyAction(input(key = ComposerKey.Escape, composing = true, expanded = true)))
    }

    @Test fun escapeCollapsesOnlyTheExpandedEditor() {
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(key = ComposerKey.Escape)))
        assertEquals(ComposerKeyAction.Collapse, composerKeyAction(input(key = ComposerKey.Escape, expanded = true)))
        assertEquals(ComposerKeyAction.Consume,
            composerKeyAction(input(key = ComposerKey.Escape, press = ComposerKeyPress.Up, expanded = true)))
        assertEquals(ComposerKeyAction.Consume,
            composerKeyAction(input(key = ComposerKey.Escape, repeatCount = 2, expanded = true)))
    }

    @Test fun unrelatedKeysAndShortcutHelpPassThrough() {
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(key = ComposerKey.Other, ctrl = true)))
        assertEquals(ComposerKeyAction.PassThrough, composerKeyAction(input(key = ComposerKey.Other, returnKeySends = true)))
    }

    @Test fun breakTypedRecognizesOnlyASingleInsertedNewline() {
        assertTrue(composerBreakTyped("", "\n"))
        assertTrue(composerBreakTyped("hello", "hello\n"))
        assertTrue(composerBreakTyped("hello world", "hello\n world"))
        assertTrue(composerBreakTyped("a\n", "a\n\n"))
        assertTrue(composerBreakTyped("a\nb", "a\n\nb"))

        assertFalse(composerBreakTyped("\n", "a\n"))
        assertFalse(composerBreakTyped("a\n", "ab\n"))
        assertFalse(composerBreakTyped("hello", "hello\nworld"))
        assertFalse(composerBreakTyped("hello", "hello\r\n"))
        assertFalse(composerBreakTyped("abc", "ab\n"))
        assertFalse(composerBreakTyped("hello", "hello"))
    }

    @Test fun insertedBreakFallbackSendsOrStripsOnlyWhenEligible() {
        fun breakAction(
            oldText: String = "hello",
            newText: String = "hello\n",
            returnKeySends: Boolean = true,
            ctrlOrMetaHeld: Boolean = false,
            shiftOrAltHeld: Boolean = false,
            lineBreakAllowed: Boolean = false,
            wasComposing: Boolean = false,
            isComposing: Boolean = false,
            canSend: Boolean = true,
            hasContent: Boolean = true,
            blocked: Boolean = false,
            expandedEditor: Boolean = false,
        ) = composerInsertedBreakAction(
            oldText = oldText,
            newText = newText,
            returnKeySends = returnKeySends,
            ctrlOrMetaHeld = ctrlOrMetaHeld,
            shiftOrAltHeld = shiftOrAltHeld,
            lineBreakAllowed = lineBreakAllowed,
            wasComposing = wasComposing,
            isComposing = isComposing,
            canSend = canSend,
            hasContent = hasContent,
            blocked = blocked,
            expandedEditor = expandedEditor,
        )

        // Default off without Ctrl/Meta held keeps ordinary newline edits.
        assertEquals(ComposerKeyAction.PassThrough, breakAction(returnKeySends = false))
        // Return Key Sends on with sendable content strips the newline and triggers Send.
        assertEquals(ComposerKeyAction.Send, breakAction(returnKeySends = true))
        // Empty, disabled or blocked draft strips the blank newline without sending.
        assertEquals(ComposerKeyAction.Consume, breakAction(oldText = "", newText = "\n", hasContent = false))
        assertEquals(ComposerKeyAction.Consume, breakAction(canSend = false))
        assertEquals(ComposerKeyAction.Consume, breakAction(blocked = true))
        // Shift/Alt+Enter, active IME composition, multi-character paste, and expanded editor keep the edit.
        assertEquals(ComposerKeyAction.PassThrough, breakAction(shiftOrAltHeld = true))
        assertEquals(ComposerKeyAction.PassThrough, breakAction(lineBreakAllowed = true))
        assertEquals(ComposerKeyAction.PassThrough, breakAction(wasComposing = true))
        assertEquals(ComposerKeyAction.PassThrough, breakAction(isComposing = true))
        assertEquals(ComposerKeyAction.PassThrough, breakAction(oldText = "hello", newText = "hello\nworld"))
        assertEquals(ComposerKeyAction.PassThrough, breakAction(expandedEditor = true))
        // When an IME intercepts hardware Ctrl/Meta+Enter and commits "\n", it sends even with Return Key Sends off.
        assertEquals(ComposerKeyAction.Send, breakAction(returnKeySends = false, ctrlOrMetaHeld = true))
        assertEquals(
            ComposerKeyAction.Consume,
            breakAction(oldText = "", newText = "\n", returnKeySends = false, ctrlOrMetaHeld = true, hasContent = false),
        )
        assertEquals(
            ComposerKeyAction.PassThrough,
            breakAction(returnKeySends = false, ctrlOrMetaHeld = true, wasComposing = true),
        )
    }
}
