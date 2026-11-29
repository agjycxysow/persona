package persona.core.contracts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupervisorHeldContractTest {
    @Test
    fun `non-question delegating cards are supervisor-held while delegating questions are assistant-delegating`() {
        for (kind in listOf("permission", "plan", "screen", "elicitation")) {
            val held = Interaction(id = "ix-$kind", machineId = "m1", sessionId = "s1", kind = kind, delegating = true)
            assertTrue("expected $kind with delegating=true to be supervisor-held", held.isSupervisorHeld)
            assertFalse("expected $kind not to be isDelegating", held.isDelegating)
        }
        val delegatingQuestion = Interaction(id = "ix-q", machineId = "m1", sessionId = "s1", kind = "question", delegating = true)
        assertFalse(delegatingQuestion.isSupervisorHeld)
        assertTrue(delegatingQuestion.isDelegating)
    }

    @Test
    fun `older hub payloads omitting delegating decode safely as owner-actionable`() {
        val raw = """{"id":"ix-legacy","machine_id":"m1","session_id":"s1","kind":"permission"}"""
        val decoded = JsonCodec.decodeFromString<Interaction>(raw)
        assertFalse(decoded.delegating)
        assertFalse(decoded.isSupervisorHeld)
        assertFalse(decoded.isDisplayMirror)
    }

    @Test
    fun `escalated cards with delegating false are not supervisor-held`() {
        val escalated = Interaction(id = "ix-esc", machineId = "m1", sessionId = "s1", kind = "permission", delegating = false)
        assertFalse(escalated.isSupervisorHeld)
    }
}
