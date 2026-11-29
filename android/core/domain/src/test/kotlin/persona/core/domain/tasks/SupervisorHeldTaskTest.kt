package persona.core.domain.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.AgentState
import persona.core.contracts.Interaction
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.Supervision
import persona.core.contracts.Todo
import persona.core.contracts.TodoAgent
import persona.core.contracts.TodoState
import persona.core.contracts.generated.TodoWait
import persona.core.contracts.generated.TodoWaitKind
import java.time.Instant

class SupervisorHeldTaskTest {
    private val at = "2026-11-28T10:00:00Z"
    private val now = Instant.parse("2026-11-28T10:05:00Z").toEpochMilli()

    private fun session(mid: String, sid: String, state: String, status: String = if (state == "needs_you") "blocked" else "active") =
        Session(machineId = mid, sessionId = sid, title = sid, cwd = "/demo", state = state, status = status, updatedAt = at)

    private fun todo(id: String, agents: List<Session>, wait: TodoWait? = null, supervision: Supervision? = null) = Todo(
        id = id,
        title = "Check the release",
        origin = "main",
        createdAt = at,
        updatedAt = at,
        wait = wait,
        supervision = supervision,
        agents = agents.map { TodoAgent(machineId = it.machineId, sessionId = it.sessionId, linkedAt = at) },
    )

    @Test
    fun `supervisor-held cards stay in Working and show supervisor handling, while any owner card takes priority`() {
        val s1 = session("mac-1", "s1", "needs_you")
        val s2 = session("mac-1", "s2", "working")
        val sessions = listOf(s1, s2)
        val lookup = { key: SessionKey -> sessions.firstOrNull { it.key == key } }
        val task = todo("t1", sessions)

        val held = Interaction(
            id = "ix-held",
            machineId = "mac-2",
            sessionId = "child",
            foldedUnder = "s1",
            foldedUnderMachineId = "mac-1",
            kind = "screen",
            delegating = true,
            createdAt = at,
        )
        val owner = Interaction(
            id = "ix-owner",
            machineId = "mac-1",
            sessionId = "s2",
            kind = "question",
            createdAt = at,
        )

        // Held card + display mirror: Working + Supervisor handling, NOT Needs you
        val heldOnly = indexPendingCards(listOf(held, owner.copy(mirrorOf = held.id)))
        assertEquals(TriageStatus.Working, task.triageStatus(lookup, now, heldOnly))
        assertEquals(TriageSection.Working, task.triage(lookup, now, pendingCards = heldOnly).section)
        assertEquals(TodoState.Working, task.shownState(lookup, now, heldOnly))
        assertTrue(task.isSupervisorHandling(TriageStatus.Working, heldOnly))

        // Mixed (held + real owner card): owner takes priority -> Needs you
        val mixed = indexPendingCards(listOf(held, owner))
        assertEquals(TriageStatus.NeedsYou, task.triageStatus(lookup, now, mixed))
        assertEquals(TriageSection.Waiting, task.triage(lookup, now, pendingCards = mixed).section)
        assertEquals(TodoState.NeedsYou, task.shownState(lookup, now, mixed))
        assertFalse(task.isSupervisorHandling(TriageStatus.NeedsYou, mixed))

        // Escalated card (delegating = false): Needs you
        val escalated = indexPendingCards(listOf(held.copy(delegating = false)))
        assertEquals(TriageStatus.NeedsYou, task.triageStatus(lookup, now, escalated))
        assertFalse(task.isSupervisorHandling(TriageStatus.NeedsYou, escalated))

        // Held card + delegating question: assistant triage, NOT supervisor-handling label
        val heldPlusDelegatingQuestion = indexPendingCards(listOf(held, owner.copy(delegating = true)))
        assertFalse(task.isSupervisorHandling(TriageStatus.Working, heldPlusDelegatingQuestion))

        // Legacy hub / no pending cards supplied: falls back safely to session state (NeedsYou)
        assertEquals(TriageStatus.NeedsYou, task.triageStatus(lookup, now))
        assertFalse(task.isSupervisorHandling(TriageStatus.Working, emptyMap()))
    }

    @Test
    fun `assistantEntries places supervisor-held-only task in running with supervisorHandling and keeps owner cards in needsYou`() {
        val worker = session("box", "worker", "needs_you")
        val task = todo("tray-task", listOf(worker))
        val held = Interaction(
            id = "ix-held",
            machineId = "box",
            sessionId = "worker",
            kind = "permission",
            delegating = true,
            createdAt = at,
        )

        val heldEntries = assistantEntries(
            conversation = "main",
            main = "main",
            todos = listOf(task),
            sessions = listOf(worker),
            interactions = listOf(held),
            plans = emptyList(),
            feed = emptyList(),
            now = now,
        )
        assertTrue(heldEntries.needsYou.isEmpty())
        assertEquals(1, heldEntries.running.size)
        val running = heldEntries.running.single() as RunningEntry.Task
        assertEquals("tray-task", running.todo.id)
        assertEquals(TriageStatus.Working, running.status)
        assertTrue(running.supervisorHandling)

        // Adding an owner question promotes the task to needsYou with only the owner ask
        val ownerAsk = Interaction(
            id = "ix-owner",
            machineId = "box",
            sessionId = "worker",
            kind = "question",
            createdAt = at,
        )
        val mixedEntries = assistantEntries(
            conversation = "main",
            main = "main",
            todos = listOf(task),
            sessions = listOf(worker),
            interactions = listOf(held, ownerAsk),
            plans = emptyList(),
            feed = emptyList(),
            now = now,
        )
        assertEquals(1, mixedEntries.needsYou.size)
        assertTrue(mixedEntries.running.isEmpty())
        val needs = mixedEntries.needsYou.single() as NeedsYouEntry.Task
        assertEquals(listOf("ix-owner"), needs.asks.map { it.id })

        // Escalating the held card (delegating = false) also moves it to needsYou
        val escalatedEntries = assistantEntries(
            conversation = "main",
            main = "main",
            todos = listOf(task),
            sessions = listOf(worker),
            interactions = listOf(held.copy(delegating = false)),
            plans = emptyList(),
            feed = emptyList(),
            now = now,
        )
        assertEquals(1, escalatedEntries.needsYou.size)
        assertTrue(escalatedEntries.running.isEmpty())
    }

    @Test
    fun `wait or user check suppresses supervisorHandling label`() {
        val worker = session("box", "worker", "needs_you")
        val held = Interaction(id = "ix-held", machineId = "box", sessionId = "worker", kind = "permission", delegating = true)
        val pendingCards = indexPendingCards(listOf(held))

        val parked = todo("t-wait", listOf(worker), wait = TodoWait(kind = TodoWaitKind.Date, reason = "Tomorrow"))
        assertFalse(parked.isSupervisorHandling(TriageStatus.Working, pendingCards))

        val userCheck = todo("t-check", listOf(worker), supervision = Supervision(state = "user_check"))
        assertFalse(userCheck.isSupervisorHandling(TriageStatus.Working, pendingCards))
    }

    @Test
    fun `todoAgentState maps supervisor-held to Working and owner card to NeedsYou`() {
        val worker = session("box", "worker", "needs_you")
        val held = Interaction(id = "ix-held", machineId = "box", sessionId = "worker", kind = "plan", delegating = true)
        val owner = Interaction(id = "ix-owner", machineId = "box", sessionId = "worker", kind = "question", delegating = false)

        assertEquals(AgentState.Working, todoAgentState(worker.key, worker, indexPendingCards(listOf(held))))
        assertEquals(AgentState.NeedsYou, todoAgentState(worker.key, worker, indexPendingCards(listOf(held, owner))))
        assertEquals(AgentState.NeedsYou, todoAgentState(worker.key, worker, emptyMap()))
    }
}
