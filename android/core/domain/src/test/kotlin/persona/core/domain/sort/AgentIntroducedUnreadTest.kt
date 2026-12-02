package persona.core.domain.sort

import org.junit.Assert.assertEquals
import org.junit.Test
import persona.core.contracts.Machine
import persona.core.contracts.Session
import persona.core.contracts.api.SessionListCounts
import persona.core.contracts.api.AgentsDisplaySettings

class AgentIntroducedUnreadTest {
    private fun sess(id: String, state: String, intro: Boolean = false) = Session(
        machineId = "m1", sessionId = id, title = id, cwd = "/repo", status = if (state == "unread") "done" else state,
        state = state, updatedAt = "2026-12-01T10:00:00Z", agentIntroduced = intro,
    )

    @Test fun quietFilterHidesAgentIntroducedUnreadOnlyWhenEnabledAndSupportsReveal() {
        val machines = listOf(Machine(id = "m1", name = "Studio", online = true))
        val rows = listOf(sess("u1", "unread"), sess("a1", "unread", true), sess("n1", "needs_you", true)).map(::AgentSession)
        val off = buildFlatAgentList(rows, machines, settings = AgentListSettings(quick = AgentQuickFilter.Unread))
        assertEquals(1, off.agentIntroducedUnreadCount); assertEquals(0, off.hiddenAgentIntroducedUnreadCount); assertEquals(2, off.counts[AgentQuickFilter.Unread])
        val on = buildFlatAgentList(rows, machines, settings = AgentListSettings(quick = AgentQuickFilter.Unread, hideAgentIntroducedUnread = true))
        assertEquals(1, on.counts[AgentQuickFilter.Unread]); assertEquals(1, on.counts[AgentQuickFilter.NeedsYou]); assertEquals(1, on.hiddenAgentIntroducedUnreadCount); assertEquals(listOf("m1/u1"), on.unreadShown)
        val rev = buildFlatAgentList(rows, machines, settings = AgentListSettings(quick = AgentQuickFilter.Unread, hideAgentIntroducedUnread = true, revealAgentIntroducedUnread = true))
        assertEquals(2, rev.unreadShown.size); assertEquals(1, rev.hiddenAgentIntroducedUnreadCount)
        assertEquals(true, AgentsDisplaySettings(showBotmux = true, configured = false, hideAgentIntroducedUnread = true).hideAgentIntroducedUnread)
        assertEquals(1, SessionListCounts(total = 2, agentIntroducedUnread = 1).agentIntroducedUnread)
    }
}
