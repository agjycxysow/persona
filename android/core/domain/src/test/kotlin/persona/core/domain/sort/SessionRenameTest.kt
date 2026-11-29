package persona.core.domain.sort

import persona.core.domain.zhAny

import persona.core.contracts.Session
import persona.core.contracts.api.PaneAbilities
import persona.core.contracts.api.PaneHost
import persona.core.contracts.api.PanesResponse
import persona.core.domain.engines.HostAbilitiesSnapshot
import persona.core.domain.engines.canRenameTab
import org.junit.Assert.*
import org.junit.Test

class SessionRenameTest {
    private val session = Session("machine", "session", title = "旧会话", paneId = "pane", slotName = "旧标签")

    @Test fun onlyChangedTrimmedNonemptyFieldsAreSent() {
        assertFalse(SessionRename.changes(session, " 旧会话 ", " 旧标签 ").changed)
        assertFalse(SessionRename.changes(session, "  \n", "").changed)
        assertFalse(SessionRename.changes(session, null, null).changed)
        assertEquals(SessionRename(title = "新会话"), SessionRename.changes(session, " 新会话\n", "旧标签"))
        assertEquals(SessionRename(tabName = "新标签"), SessionRename.changes(session, "", " 新标签 "))
        assertFalse(SessionRename.changes(session.copy(paneId = null, tabId = "tab"), "", "新标签").changed)
        assertFalse(SessionRename.changes(session.copy(paneId = " "), "", "新标签").changed)
        val edit = SessionRename.changes(session, " 新会话 ", " 新标签 ")
        assertEquals("新会话", (edit.apply(session).displayTitle).zhAny())
        assertEquals("新标签", (edit.apply(session).slotName).zhAny())
        assertTrue(edit.matches(edit.apply(session)))
        assertFalse(edit.matches(session))
    }

    @Test fun reportedRenameAbilityAllowsTabRenameForHostsOutsideLegacyFallback() {
        val herdrCore = Session(
            "machine", "hc-1", title = "CLI", paneId = "herdr-core:t1",
            spaceKind = "herdr-core", slotId = "t1", slotName = "Old tab",
        )
        val futureHost = Session(
            "machine", "fm-1", title = "CLI", paneId = "future-mux:1",
            spaceKind = "future-mux", slotId = "t2", slotName = "Old tab",
        )
        val reported = HostAbilitiesSnapshot.EMPTY.remember(
            "machine",
            PanesResponse(
                listOf(
                    PaneHost("herdr-core", abilities = PaneAbilities(rename = true)),
                    PaneHost("future-mux", abilities = PaneAbilities(rename = true)),
                    PaneHost("herdr", abilities = PaneAbilities(rename = false)),
                ),
            ),
        )

        // Hosts outside the legacy fallback table gain tab rename when reported rename = true.
        assertTrue(herdrCore.canRenameTab(reported))
        assertTrue(futureHost.canRenameTab(reported))
        assertEquals(
            SessionRename(title = null, tabName = "New tab"),
            SessionRename.changes(herdrCore, null, "New tab", canRenameTab = herdrCore.canRenameTab(reported)),
        )
        assertEquals(
            SessionRename(title = "New CLI", tabName = "New tab"),
            SessionRename.changes(herdrCore, "New CLI", "New tab", canRenameTab = herdrCore.canRenameTab(reported)),
        )
        assertEquals(
            SessionRename(title = null, tabName = "Future tab"),
            SessionRename.changes(futureHost, "", "Future tab", canRenameTab = futureHost.canRenameTab(reported)),
        )
        assertEquals(
            SessionRename(title = "Future CLI", tabName = "Future tab"),
            SessionRename.changes(futureHost, "Future CLI", "Future tab", canRenameTab = futureHost.canRenameTab(reported)),
        )
        assertEquals(
            SessionRename(title = "Unified", tabName = "Unified"),
            SessionRename.unifiedChanges(herdrCore, "Unified", canRenameTab = herdrCore.canRenameTab(reported)),
        )

        // Legacy fallback or explicit rename = false still rejects tab rename.
        val blocked = HostAbilitiesSnapshot.EMPTY.remember(
            "machine",
            PanesResponse(
                listOf(
                    PaneHost("herdr-core", abilities = PaneAbilities(rename = false)),
                    PaneHost("future-mux", abilities = PaneAbilities(rename = false)),
                ),
            ),
        )
        assertFalse(herdrCore.canRenameTab(blocked))
        assertFalse(SessionRename.changes(herdrCore, null, "New tab", canRenameTab = herdrCore.canRenameTab(blocked)).changed)
        assertEquals(
            SessionRename(title = "New CLI", tabName = null),
            SessionRename.changes(herdrCore, "New CLI", "New tab", canRenameTab = herdrCore.canRenameTab(blocked)),
        )
        assertFalse(SessionRename.unifiedChanges(herdrCore, "Unified", canRenameTab = herdrCore.canRenameTab(blocked)).changed)
        assertFalse(SessionRename.changes(session, null, "Blocked tab", canRenameTab = session.canRenameTab(reported)).changed)
        assertEquals(
            SessionRename(title = "New CLI", tabName = null),
            SessionRename.changes(session, "New CLI", "Blocked tab", canRenameTab = session.canRenameTab(reported)),
        )

        // Sessions without a pane cannot rename tabs even if canRenameTab = true is passed directly.
        assertFalse(SessionRename.changes(herdrCore.copy(paneId = null), null, "New tab", canRenameTab = true).changed)
    }
}
