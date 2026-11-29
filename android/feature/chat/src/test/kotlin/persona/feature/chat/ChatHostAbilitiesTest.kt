package persona.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.Session
import persona.core.contracts.SessionCapabilities
import persona.core.domain.engines.canClosePaneWith
import persona.core.domain.sort.canClose

class ChatHostAbilitiesTest {
    @Test fun chatRenameNoteHidesTabSyncNoticeWhenHostCannotRenameTabs() {
        val herdrCore = Session("m1", "s1", paneId = "herdr-core:t1", spaceKind = "herdr-core")
        val orca = Session("m1", "s2", paneId = "orca:p1", spaceKind = "orca")
        assertNull(chatRenameNote(herdrCore))
        assertEquals(R.string.chat_chrome_rename_text, chatRenameNote(orca))
        assertNull(chatRenameNote(orca, canRenameTab = false))
        assertEquals(R.string.chat_chrome_rename_text, chatRenameNote(herdrCore, canRenameTab = true))
        assertEquals(R.string.chat_chrome_rename_text, chatRenameNote(null))
    }

    @Test fun sessionCloseRemainsAvailableAcrossTerminalHostsWhenPaneCloseFallbackIsFalse() {
        val herdrCore = Session("m1", "s1", paneId = "herdr-core:t1", spaceKind = "herdr-core")
        val tern = Session("m1", "s2", paneId = "tern:1", spaceKind = "tern")
        val rex = Session("m1", "s3", paneId = "rex:1", spaceKind = "rex")
        val botmux = Session("m1", "s4", paneId = "botmux:1", spaceKind = "botmux")
        val runtimeDenied = Session(
            "m1", "s5", sourceKind = "runtime",
            capabilities = SessionCapabilities(read = true, send = true, close = false),
        )
        for (session in listOf(herdrCore, tern, rex, botmux)) {
            assertTrue(session.canClose)
            assertFalse(session.canClosePaneWith())
        }
        assertFalse(runtimeDenied.canClose)
    }
}
