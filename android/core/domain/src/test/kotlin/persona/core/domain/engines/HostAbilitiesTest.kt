package persona.core.domain.engines

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.Session
import persona.core.contracts.SessionCapabilities
import persona.core.contracts.api.PaneAbilities
import persona.core.contracts.api.PaneHost
import persona.core.contracts.api.PanesResponse
import persona.core.domain.sort.SessionRename
import persona.core.domain.sort.canClose

class HostAbilitiesTest {
    private fun host(kind: String, abilities: PaneAbilities? = null) =
        PaneHost(kind = kind, newTab = true, abilities = abilities)

    @Test fun fallbackTableMatchesLegacyNodeBehavior() {
        assertEquals(HostAbilities.ALL, HostAbilities.fallback(null))
        assertEquals(HostAbilities.ALL, HostAbilities.fallback(""))
        assertEquals(HostAbilities.ALL, HostAbilities.fallback("herdr"))
        assertEquals(
            HostAbilities(rename = true, closePane = true, split = false, closeTab = false, git = true, runHere = false),
            HostAbilities.fallback("orca"),
        )
        assertEquals(HostAbilities(rename = true), HostAbilities.fallback("tern"))
        assertEquals(HostAbilities(rename = true), HostAbilities.fallback("rex"))
        for (kind in listOf("herdr-core", "botmux", "paseo", "future")) {
            assertEquals("fallback for $kind", HostAbilities.NONE, HostAbilities.fallback(kind))
        }
        assertEquals(HostAbilities.fallback("orca"), HostAbilities.of(host("orca")))
    }

    @Test fun reportedAbilitiesWinOverFallbackIncludingPartialAndAllFalse() {
        val partialOrca = host("orca", PaneAbilities(rename = true, split = true, closeTab = true))
        assertEquals(
            HostAbilities(rename = true, closePane = false, split = true, closeTab = true, git = false, runHere = false),
            HostAbilities.of(partialOrca),
        )

        val emptyHerdr = host("herdr", PaneAbilities())
        assertEquals(HostAbilities.NONE, HostAbilities.of(emptyHerdr))

        val futureHost = host("future-term", PaneAbilities(rename = true, closePane = true, split = true, closeTab = true, git = true, runHere = true))
        assertEquals(HostAbilities.ALL, HostAbilities.of(futureHost))
    }

    @Test fun snapshotRemembersPerMachineAndRevertsWhenHostUnlisted() {
        val reportedOrca = host("orca", PaneAbilities(rename = true, closePane = true, split = true, closeTab = true, git = true))
        val first = HostAbilitiesSnapshot.EMPTY.remember("m1", PanesResponse(listOf(reportedOrca)))
        assertTrue(first.forHost("m1", "orca").split)
        assertTrue(first.forHost("m1", "orca").closeTab)
        assertFalse(first.forHost("m1", "orca").runHere)
        assertFalse("other machine keeps fallback", first.forHost("m2", "orca").split)

        // Identical report returns the same snapshot instance (no unnecessary recompositions).
        val unchanged = first.remember("m1", PanesResponse(listOf(reportedOrca)))
        assertSame(first, unchanged)

        // When a machine stops listing a host, that host reverts to its fallback table.
        val cleared = first.remember("m1", PanesResponse(emptyList()))
        assertEquals(HostAbilities.fallback("orca"), cleared.forHost("m1", "orca"))

        // Clear removes only the target machine.
        val multi = first.remember("m2", PanesResponse(listOf(host("herdr-core", PaneAbilities(rename = true)))))
        val dropM1 = multi.clear("m1")
        assertEquals(HostAbilities.fallback("orca"), dropM1.forHost("m1", "orca"))
        assertTrue(dropM1.forHost("m2", "herdr-core").rename)
    }

    @Test fun orcaNativeChatSpaceRenameFollowsReportedOrcaAbility() {
        val chat = Session(
            machineId = "m1",
            sessionId = "c1",
            spaceId = "repo::/work/app",
            spaceKind = "orca",
            sourceKind = "runtime",
            sourceInstanceId = "orca",
        )
        assertTrue(chat.orcaChatRenamesSpace())
        assertTrue(chat.canRenameSpace())

        val noRename = HostAbilitiesSnapshot.EMPTY.remember("m1", PanesResponse(listOf(host("orca", PaneAbilities(git = true)))))
        assertFalse(chat.orcaChatRenamesSpace(noRename))
        assertFalse(chat.canRenameSpace(noRename))

        assertFalse(chat.copy(spaceKind = "paseo").orcaChatRenamesSpace())
        assertFalse(chat.copy(spaceId = null).orcaChatRenamesSpace())
        assertFalse(chat.copy(sourceKind = null).orcaChatRenamesSpace())
    }

    @Test fun sessionActionsFollowReportedHostAbilitiesAndFallback() {
        val herdr = Session("m1", "s1", paneId = "w1:p1", workspaceId = "w1", spaceId = "w1", slotId = "t1", spaceKind = "herdr")
        val orca = Session("m1", "s2", paneId = "orca:p1", workspaceId = "o1", spaceId = "o1", slotId = "t2", spaceKind = "orca")
        val herdrCore = Session("m1", "s3", paneId = "herdr-core:t1", workspaceId = "hc1", spaceId = "hc1", slotId = "t3", spaceKind = "herdr-core")
        val tern = Session("m1", "s4", paneId = "tern:1", workspaceId = "tr1", spaceId = "tr1", slotId = "t4", spaceKind = "tern")
        val rex = Session("m1", "s4b", paneId = "rex:1", workspaceId = "rx1", spaceId = "rx1", slotId = "t4b", spaceKind = "rex")
        val botmux = Session("m1", "s5", paneId = "botmux:1", workspaceId = "b1", spaceId = "b1", slotId = "t5", spaceKind = "botmux")
        val futureHost = Session("m1", "s5b", paneId = "future-mux:1", workspaceId = "fm1", spaceId = "fm1", slotId = "t5b", spaceKind = "future-mux")
        val paseo = Session(
            "m1", "s6",
            sourceKind = "runtime",
            spaceKind = "paseo",
            spaceId = "p1",
            capabilities = SessionCapabilities(read = true, send = true, close = true, rename = true),
        )
        val nonClosableRuntime = Session(
            "m1", "s7",
            sourceKind = "runtime",
            spaceKind = "custom",
            capabilities = SessionCapabilities(read = true, send = true, close = false),
        )

        // Session-level close (`POST sessions/{id}/close`) follows capabilities.close ?: canTerminal across all hosts
        // (matching Web `sessionCan(..., "close")` and iOS `canClose`), even on older nodes omitting `abilities`.
        assertTrue(herdr.canClose && orca.canClose && tern.canClose && rex.canClose && herdrCore.canClose && botmux.canClose && futureHost.canClose)
        assertTrue(paseo.canClose)
        assertFalse(nonClosableRuntime.canClose)

        // Legacy fallback without a panes report for host-gated pane/tab/space actions
        assertTrue(herdr.canRenameTab() && herdr.canRenameSpace() && herdr.canClosePaneWith() && herdr.canSplitWith() && herdr.canCloseTabWith() && herdr.canGitWith() && herdr.canRunHereWith())
        assertTrue(orca.canRenameTab() && orca.canRenameSpace() && orca.canClosePaneWith() && orca.canGitWith())
        assertFalse(orca.canSplitWith() || orca.canCloseTabWith() || orca.canRunHereWith())
        assertTrue(tern.canRenameTab() && tern.canRenameSpace())
        assertFalse(tern.canClosePaneWith() || tern.canSplitWith() || tern.canCloseTabWith() || tern.canGitWith() || tern.canRunHereWith())
        assertTrue(rex.canRenameTab() && rex.canRenameSpace())
        assertFalse(rex.canClosePaneWith() || rex.canSplitWith() || rex.canCloseTabWith() || rex.canGitWith() || rex.canRunHereWith())
        assertFalse(herdrCore.canRenameTab() || herdrCore.canRenameSpace() || herdrCore.canClosePaneWith() || herdrCore.canGitWith())
        assertFalse(botmux.canRenameTab() || botmux.canRenameSpace() || botmux.canClosePaneWith() || botmux.canGitWith())
        assertFalse(futureHost.canRenameTab() || futureHost.canRenameSpace() || futureHost.canClosePaneWith() || futureHost.canGitWith())
        assertTrue(paseo.canRenameSpace())
        assertFalse(paseo.canRenameTab() || paseo.canClosePaneWith())

        // SessionRename drops tabName when host cannot rename tabs
        assertEquals(SessionRename(title = "New"), SessionRename.changes(herdrCore, "New", "Tab"))
        assertEquals(SessionRename(title = "New", tabName = "Tab"), SessionRename.changes(orca, "New", "Tab"))

        // Reported abilities override fallback in both directions for host/pane actions
        val reported = HostAbilitiesSnapshot.EMPTY.remember(
            "m1",
            PanesResponse(
                listOf(
                    host("herdr", PaneAbilities(rename = false, closePane = false, split = false, closeTab = false, git = false, runHere = false)),
                    host("orca", PaneAbilities(rename = true, closePane = true, split = true, closeTab = true, git = true, runHere = true)),
                    host("herdr-core", PaneAbilities(rename = true, closePane = true, split = true, closeTab = true, git = true, runHere = false)),
                ),
            ),
        )
        assertFalse(herdr.canRenameTab(reported) || herdr.canRenameSpace(reported) || herdr.canClosePaneWith(reported) || herdr.canSplitWith(reported) || herdr.canCloseTabWith(reported) || herdr.canGitWith(reported) || herdr.canRunHereWith(reported))
        assertTrue(orca.canSplitWith(reported) && orca.canCloseTabWith(reported) && orca.canRunHereWith(reported))
        assertTrue(herdrCore.canRenameTab(reported) && herdrCore.canRenameSpace(reported) && herdrCore.canClosePaneWith(reported) && herdrCore.canSplitWith(reported) && herdrCore.canCloseTabWith(reported) && herdrCore.canGitWith(reported))
        assertFalse(herdrCore.canRunHereWith(reported))
    }
}
