package persona.feature.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.Interaction
import persona.core.contracts.Session
import persona.core.domain.sort.AgentPreferences

class NeedsYouSupervisorHeldTest {
    @Test
    fun `needsYou omits supervisor-held and display-mirror cards while keeping owner cards`() {
        val s1 = Session(machineId = "box", sessionId = "s1", title = "Worker", state = "needs_you", status = "blocked")
        val held = Interaction(id = "ix-held", machineId = "box", sessionId = "s1", kind = "permission", delegating = true)
        val mirror = Interaction(id = "ix-mirror", machineId = "box", sessionId = "s1", kind = "permission", mirrorOf = held.id)
        val owner = Interaction(id = "ix-owner", machineId = "box", sessionId = "s1", kind = "question", summary = "Which branch?")

        val onlyHeld = needsYou(listOf(held, mirror), listOf(s1), AgentPreferences(), emptyList())
        assertTrue(onlyHeld.isEmpty)

        val withOwner = needsYou(listOf(held, mirror, owner), listOf(s1), AgentPreferences(), emptyList())
        assertEquals(1, withOwner.total)
        val line = withOwner.lines.single() as NeedsYouLine.Agent
        assertEquals("ix-owner", line.requestId)
    }
}
