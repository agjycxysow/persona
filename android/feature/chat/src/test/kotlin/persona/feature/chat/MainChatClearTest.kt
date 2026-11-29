package persona.feature.chat

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import persona.core.contracts.SessionKey
import persona.core.designsystem.PersonaTheme

/**
 * The main conversation's `/clear` in its composer (#5100, guarded by #18013): offered in the "/" list and sent alone it
 * clears through [LocalMainChatClear] instead of going to Persona; a risky clear asks first and a failure puts `/clear`
 * back. Its + sheet offers no main clear. Without the local on an Assistant chat no command is offered.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h900dp-xhdpi")
class MainChatClearTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val state = ChatComposerState()
    private val clears = mutableListOf<() -> Unit>()
    private var sent = 0

    private fun mount(clear: MainChatClear? = MainChatClear { onFailed -> clears += onFailed }, working: Boolean = false, assistant: Boolean = true) {
        rule.setContent {
            PersonaTheme(reduceMotion = true) {
                CompositionLocalProvider(LocalMainChatClear provides clear) {
                    ChatComposer(SessionKey("mac", "main"), state, working = working, sending = false, canClear = false, service = null,
                        onSend = { sent++ }, onCommand = {}, onNotice = {}, assistantChat = assistant)
                }
            }
        }
    }

    private fun type(text: String) = rule.runOnIdle { state.value = TextFieldValue(text, TextRange(text.length)) }

    @Test fun clearSentAloneClearsWithoutAskingAndNeverGoesToPersona() {
        mount()
        type("/clear")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.runOnIdle {
            assertEquals(1, clears.size)
            assertEquals(0, sent)
            assertEquals("", state.value.text)
        }
        // The idle composer is the safe rung: no confirmation.
        rule.onAllNodesWithText("Clear context?").assertCountEquals(0)
    }

    @Test fun aFailedClearPutsTheCommandBack() {
        mount()
        type("/clear")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.runOnIdle { clears.single().invoke() }
        rule.runOnIdle { assertEquals("/clear", state.value.text) }
    }

    @Test fun theSlashListOffersItWhileTheConversationWorksToo() {
        var accepted: (() -> Unit)? = null
        mount(clear = MainChatClear(
            needsHostConfirmation = { true },
            askConfirmation = { accepted = it },
            clear = { onFailed -> clears += onFailed },
        ), working = true)
        type("/cl")
        rule.onNodeWithText("Clear the chat and start over").assertExists()
        rule.onNodeWithText("/clear").performClick()
        assertTrue(clears.isEmpty())
        assertEquals("/cl", state.value.text)
        rule.runOnIdle { accepted!!.invoke() }
        rule.runOnIdle {
            assertEquals(1, clears.size)
            assertEquals("", state.value.text)
        }
    }

    @Test fun thePlusSheetDoesNotOfferTheMainClear() {
        mount()
        rule.onNodeWithContentDescription("Add attachments and quick messages").performClick()
        for (title in listOf("Continue", "Compact context /compact", "View context /context", "Commit and push", "Report progress"))
            rule.onNodeWithText(title).assertDoesNotExist()
        rule.onNodeWithText("Clear context /clear").assertDoesNotExist()
    }

    @Test fun anAgentPlusSheetKeepsItsQuickMessages() {
        mount(clear = null, assistant = false)
        rule.onNodeWithContentDescription("Add attachments and quick messages").performClick()
        for (title in listOf("Continue", "Compact context /compact", "View context /context", "Commit and push", "Report progress"))
            rule.onNodeWithText(title).assertExists()
    }

    @Test fun moreThanTheWordIsAMessage() {
        mount()
        type("/clear the table please")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.runOnIdle {
            assertTrue(clears.isEmpty())
            assertEquals(1, sent)
        }
    }

    @Test fun withoutItTheMainConversationHasNoClear() {
        mount(clear = null)
        type("/")
        rule.onAllNodesWithText("/clear").assertCountEquals(0)
        rule.onAllNodesWithText("/compact").assertCountEquals(0)
        rule.onAllNodesWithText("/continue").assertCountEquals(0)
        type("/cl")
        rule.onAllNodesWithText("/clear").assertCountEquals(0)
        type("/clear")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.runOnIdle {
            assertTrue(clears.isEmpty())
            assertEquals(1, sent)
        }
    }

    @Test fun onlyTheWordAloneIsTheCommand() {
        assertTrue(isMainClearCommand(" /Clear ", attachments = 0, extraContent = false))
        assertFalse(isMainClearCommand("/clear", attachments = 1, extraContent = false))
        assertFalse(isMainClearCommand("/clear", attachments = 0, extraContent = true))
        assertFalse(isMainClearCommand("/clear now", attachments = 0, extraContent = false))
    }

    @Test fun onlyRunningOrStagedAttachmentsNeedTheQuestion() {
        assertFalse(mainClearNeedsConfirmation(hostRisk = false, stagedAttachments = false))
        assertTrue(mainClearNeedsConfirmation(hostRisk = true, stagedAttachments = false))
        assertTrue(mainClearNeedsConfirmation(hostRisk = false, stagedAttachments = true))
    }
}
