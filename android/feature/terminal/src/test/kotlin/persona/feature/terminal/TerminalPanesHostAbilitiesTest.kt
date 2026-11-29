package persona.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.api.PaneAbilities
import persona.core.contracts.api.PaneHost
import persona.core.contracts.api.PaneItem
import persona.core.contracts.api.PaneSpace
import persona.core.contracts.api.PaneTab
import persona.core.contracts.api.PanesResponse
import persona.core.domain.engines.HostAbilities

class TerminalPanesHostAbilitiesTest {
    private fun singleHostResponse(
        kind: String,
        abilities: PaneAbilities? = null,
        worktree: Boolean = false,
        panes: List<PaneItem> = listOf(
            PaneItem(pane = "p1", terminal = "pane:p1", tabId = "t1", workspaceId = "w1", foreground = "zsh"),
            PaneItem(pane = "p2", terminal = "pane:p2", tabId = "t1", workspaceId = "w1", agent = "claude", sessionId = "s1"),
        ),
    ) = PanesResponse(
        listOf(
            PaneHost(
                kind = kind,
                newTab = true,
                workspaces = listOf(PaneSpace("w1", "app")),
                tabs = listOf(PaneTab("t1", "w1", "main")),
                panes = panes,
                worktree = worktree,
                abilities = abilities,
            ),
        ),
    )

    @Test fun terminalTreeUsesReportedAbilitiesAndLegacyFallback() {
        // Older node Orca (abilities == null): rename, closePane, git true; split, closeTab, runHere false.
        val legacyOrca = terminalTree("m1", singleHostResponse("orca", abilities = null, worktree = true)).single()
        assertEquals(HostAbilities.fallback("orca"), legacyOrca.abilities)
        assertTrue(legacyOrca.canWorktree && legacyOrca.canRename && legacyOrca.canGit)
        val legacyTab = legacyOrca.tabs.single()
        assertTrue(legacyTab.canRename)
        assertFalse(legacyTab.canClose)
        val legacyPlain = legacyTab.panes.first { it.pane == "p1" }
        val legacyAgent = legacyTab.panes.first { it.pane == "p2" }
        assertTrue(legacyPlain.canClose)
        assertFalse("agent panes stay non-closable via plain-pane close", legacyAgent.canClose)
        assertFalse(legacyPlain.canSplit || legacyPlain.canRunHere)
        assertTrue(legacyPlain.canGit)

        // Newer Orca reporting split and closeTab: tree picks them up without client changes.
        val modernOrca = terminalTree(
            "m1",
            singleHostResponse("orca", abilities = PaneAbilities(rename = true, closePane = true, split = true, closeTab = true, git = true)),
        ).single()
        assertTrue(modernOrca.tabs.single().canClose)
        assertTrue(modernOrca.tabs.single().panes.first { it.pane == "p1" }.canSplit)
        assertFalse(modernOrca.tabs.single().panes.first { it.pane == "p1" }.canRunHere)

        // Herdr reporting all abilities false overrides the herdr fallback.
        val restrictedHerdr = terminalTree("m1", singleHostResponse("herdr", abilities = PaneAbilities())).single()
        assertFalse(restrictedHerdr.canRename || restrictedHerdr.canGit)
        assertFalse(restrictedHerdr.tabs.single().canRename || restrictedHerdr.tabs.single().canClose)
        assertFalse(restrictedHerdr.tabs.single().panes.any { it.canClose || it.canSplit || it.canGit || it.canRunHere })

        // Non-closing legacy hosts (herdr-core, tern, rex, botmux) do not offer pane close.
        for (kind in listOf("herdr-core", "tern", "rex", "botmux")) {
            val space = terminalTree("m1", singleHostResponse(kind, abilities = null)).single()
            assertFalse("$kind must not offer canClose", space.tabs.single().panes.first { it.pane == "p1" }.canClose)
        }

        // Unknown future host reporting abilities gets gated purely by what it reports.
        val future = terminalTree(
            "m1",
            singleHostResponse("future", abilities = PaneAbilities(closePane = true, split = true, closeTab = true)),
        ).single()
        assertTrue(future.tabs.single().panes.first { it.pane == "p1" }.canClose)
        assertTrue(future.tabs.single().panes.first { it.pane == "p1" }.canSplit)
        assertTrue(future.tabs.single().canClose)
        assertFalse(future.canRename || future.canGit)
    }

    @Test fun hasFinishedRespectsHostClosePaneAbility() {
        val finishedItem = PaneItem(pane = "p1", terminal = "pane:p1", tabId = "t1", workspaceId = "w1", agentSession = "s1")
        assertTrue(hasFinished(singleHostResponse("herdr", abilities = null, panes = listOf(finishedItem))))
        assertTrue(hasFinished(singleHostResponse("orca", abilities = null, panes = listOf(finishedItem))))
        assertFalse(hasFinished(singleHostResponse("herdr-core", abilities = null, panes = listOf(finishedItem))))
        assertFalse(hasFinished(singleHostResponse("herdr", abilities = PaneAbilities(closePane = false), panes = listOf(finishedItem))))
        assertTrue(hasFinished(singleHostResponse("future", abilities = PaneAbilities(closePane = true), panes = listOf(finishedItem))))
    }
}
