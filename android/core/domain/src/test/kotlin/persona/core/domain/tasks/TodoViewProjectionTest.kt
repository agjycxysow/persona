package persona.core.domain.tasks

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.Interaction
import persona.core.contracts.PlanTask
import persona.core.contracts.Session
import persona.core.contracts.TODO_VIEW_FEATURE
import persona.core.contracts.TaskPlan
import persona.core.contracts.Todo
import persona.core.contracts.TodoAgent
import persona.core.contracts.generated.TodoLine
import persona.core.contracts.generated.TodoLineArg
import persona.core.contracts.generated.TodoLineKey
import persona.core.contracts.generated.TodoListSection
import persona.core.contracts.generated.TodoPhase
import persona.core.contracts.generated.TodoReason
import persona.core.contracts.generated.TodoSummary

class TodoViewProjectionTest {
    private val now = Instant.parse("2026-11-10T12:00:00Z").toEpochMilli()

    private fun todo(
        id: String,
        title: String = "Task $id",
        manager: String? = null,
        updatedAt: String = "2026-11-10T10:00:00Z",
        view: TodoSummary? = null,
        restoredAt: String? = null,
        doneAt: String? = null,
        startError: String? = null,
        planId: String? = null,
        agents: List<TodoAgent> = emptyList(),
    ) = Todo(
        id = id,
        title = title,
        manager = manager,
        createdAt = "2026-11-10T08:00:00Z",
        updatedAt = updatedAt,
        doneAt = doneAt,
        startError = startError,
        planId = planId,
        agents = agents,
        restoredAt = restoredAt,
        view = view,
    )

    @Test
    fun respectsServerRankThenManagerThenIdAndPlacesFallbackAfterViewed() {
        val rank2 = todo(
            id = "t_rank2",
            updatedAt = "2026-11-10T11:59:00Z", // newer locally, lower server rank
            view = TodoSummary(TodoPhase.NeedsYou, TodoListSection.NeedsYou, TodoReason.OwnerDecides, rank = 2),
        )
        val rank0B = todo(
            id = "t_b",
            manager = "mgr_b",
            view = TodoSummary(TodoPhase.NeedsYou, TodoListSection.NeedsYou, TodoReason.OwnerDecides, rank = 0),
        )
        val rank0A = todo(
            id = "t_a",
            manager = "mgr_a",
            view = TodoSummary(TodoPhase.NeedsYou, TodoListSection.NeedsYou, TodoReason.OwnerDecides, rank = 0),
        )
        val legacyNeeds = todo(
            id = "t_legacy",
            updatedAt = "2026-11-10T11:58:00Z",
            doneAt = "2026-11-10T11:58:00Z",
            startError = "Offline",
            view = null,
        )

        val projection = projectTodos(
            todos = listOf(rank2, legacyNeeds, rank0B, rank0A),
            lookup = { null },
            now = now,
            zone = ZoneOffset.UTC,
            features = setOf(TODO_VIEW_FEATURE),
        )

        assertTrue(projection.useView)
        assertEquals(
            listOf("t_a", "t_b", "t_rank2", "t_legacy"),
            projection.rows(TodoListSection.NeedsYou).map { it.todo.id },
        )
        assertTrue(projection.rows(TodoListSection.NeedsYou)[0].byView)
        assertFalse(projection.rows(TodoListSection.NeedsYou).last().byView)
    }

    @Test
    fun unknownPhaseSectionOrReasonFallsBackLosslesslyToClientTriage() {
        val knownRow = todo(
            id = "known",
            view = TodoSummary(TodoPhase.Working, TodoListSection.Working, TodoReason.AgentRunning, rank = 0),
        )
        val unknownPhase = todo(
            id = "u_phase",
            view = TodoSummary(TodoPhase.Unknown("future_phase"), TodoListSection.NeedsYou, TodoReason.OwnerDecides, rank = 0),
        )
        val unknownSection = todo(
            id = "u_section",
            view = TodoSummary(TodoPhase.NeedsYou, TodoListSection.Unknown("future_section"), TodoReason.OwnerDecides, rank = 0),
        )
        val unknownReason = todo(
            id = "u_reason",
            view = TodoSummary(TodoPhase.NeedsYou, TodoListSection.NeedsYou, TodoReason.Unknown("future_reason"), rank = 0),
        )
        val nullView = todo(id = "null_view", view = null)

        val projection = projectTodos(
            todos = listOf(knownRow, unknownPhase, unknownSection, unknownReason, nullView),
            lookup = { null },
            now = now,
            zone = ZoneOffset.UTC,
            features = setOf(TODO_VIEW_FEATURE),
        )

        assertTrue(projection.useView)
        assertEquals(listOf("known"), projection.rows(TodoListSection.Working).map { it.todo.id })
        assertTrue(projection.rows(TodoListSection.NeedsYou).isEmpty())
        val fallbackIds = projection.rows(TodoListSection.Todo).map { it.todo.id }.toSet()
        assertEquals(setOf("u_phase", "u_section", "u_reason", "null_view"), fallbackIds)
        assertTrue(projection.rows(TodoListSection.Todo).none { it.byView })
    }

    @Test
    fun hubWithoutTodoViewFeatureDisablesServerProjection() {
        val viewed = todo(
            id = "t1",
            view = TodoSummary(TodoPhase.Working, TodoListSection.Working, TodoReason.AgentRunning, rank = 0),
        )
        val projection = projectTodos(
            todos = listOf(viewed),
            lookup = { null },
            now = now,
            zone = ZoneOffset.UTC,
            features = setOf("todo_seen"),
        )
        assertFalse(projection.useView)
        assertNull(projection.nextChangeAtMs)
        assertEquals(listOf("t1"), projection.legacy.rows(TriageSection.Other).map { it.lead.id })
    }

    @Test
    fun nextChangeAtTransitionsAtHalfOpenBoundaries() {
        val boundaryIso = "2026-11-10T12:00:00Z"
        val failedStart = todo(
            id = "failed",
            doneAt = "2026-11-08T12:00:00Z",
            startError = "Offline",
            view = TodoSummary(
                phase = TodoPhase.NeedsYou,
                section = TodoListSection.NeedsYou,
                reason = TodoReason.FailedStart,
                since = "2026-11-08T12:00:00Z",
                nextChangeAt = boundaryIso,
                rank = 0,
            ),
        )
        val closedUnseen = todo(
            id = "closed",
            doneAt = "2026-11-09T12:00:00Z",
            view = TodoSummary(
                phase = TodoPhase.Done,
                section = TodoListSection.JustFinished,
                reason = TodoReason.ClosedUnseen,
                since = "2026-11-09T12:00:00Z",
                nextChangeAt = boundaryIso,
                rank = 0,
            ),
        )
        val finishedRecent = todo(
            id = "recent",
            view = TodoSummary(
                phase = TodoPhase.Ready,
                section = TodoListSection.JustFinished,
                reason = TodoReason.FinishedRecent,
                since = "2026-11-09T10:00:00Z",
                nextChangeAt = boundaryIso,
                rank = 1,
                seen = true,
            ),
        )
        val someday = todo(
            id = "someday",
            view = TodoSummary(
                phase = TodoPhase.Someday,
                section = TodoListSection.Someday,
                reason = TodoReason.Deferred,
                nextChangeAt = boundaryIso,
                rank = 0,
            ),
        )
        val usageLimit = todo(
            id = "limit",
            view = TodoSummary(
                phase = TodoPhase.Waiting,
                section = TodoListSection.Waiting,
                reason = TodoReason.UsageLimit,
                line = TodoLine(TodoLineKey.UsageLimit.raw, mapOf(TodoLineArg.RUN to "Worker")),
                nextChangeAt = boundaryIso,
                rank = 0,
            ),
        )
        val all = listOf(failedStart, closedUnseen, finishedRecent, someday, usageLimit)

        // 1 ms before boundary: original views hold, nextChangeAtMs points to boundary.
        val before = projectTodos(all, { null }, now - 1L, zone = ZoneOffset.UTC, features = setOf(TODO_VIEW_FEATURE))
        assertFalse(before.hasExpiredView)
        assertEquals(now, before.nextChangeAtMs)
        assertEquals(listOf("failed"), before.rows(TodoListSection.NeedsYou).map { it.todo.id })
        assertEquals(listOf("closed", "recent"), before.rows(TodoListSection.JustFinished).map { it.todo.id })
        assertEquals(listOf("someday"), before.rows(TodoListSection.Someday).map { it.todo.id })
        assertEquals(listOf("limit"), before.rows(TodoListSection.Waiting).map { it.todo.id })

        // Exactly at boundary (half-open window): all five transition deterministically.
        val at = projectTodos(all, { null }, now, zone = ZoneOffset.UTC, features = setOf(TODO_VIEW_FEATURE))
        assertTrue(at.hasExpiredView)
        assertEquals(listOf("limit"), at.rows(TodoListSection.NeedsYou).map { it.todo.id })
        assertEquals(TodoReason.Interrupted, at.rows(TodoListSection.NeedsYou).single().view?.reason)
        assertEquals(listOf("closed"), at.rows(TodoListSection.Done).map { it.todo.id })
        val todoIds = at.rows(TodoListSection.Todo).map { it.todo.id }.toSet()
        assertEquals(setOf("failed", "recent", "someday"), todoIds)
        assertTrue(at.rows(TodoListSection.Todo).first { it.todo.id == "failed" }.inactive)
        assertEquals(
            TodoLineKey.FinishedSeen.raw,
            at.rows(TodoListSection.Todo).first { it.todo.id == "recent" }.view?.line?.key,
        )
    }

    @Test
    fun localRestoreOverridesServerInactiveWhenNewerAndWithin48Hours() {
        val stale = todo(
            id = "stale",
            restoredAt = "2026-11-08T08:00:00Z",
            view = TodoSummary(
                phase = TodoPhase.Todo,
                section = TodoListSection.Todo,
                reason = TodoReason.Rest,
                inactive = "2026-11-08T09:00:00Z",
                rank = 0,
            ),
        )
        val withoutRestore = projectTodos(listOf(stale), { null }, now, features = setOf(TODO_VIEW_FEATURE))
        assertTrue(withoutRestore.rows(TodoListSection.Todo).single().inactive)

        val recentLocalRestore = Instant.parse("2026-11-10T11:00:00Z").toEpochMilli()
        val withRestore = projectTodos(
            listOf(stale),
            { null },
            now,
            restored = mapOf("stale" to recentLocalRestore),
            features = setOf(TODO_VIEW_FEATURE),
        )
        assertFalse(withRestore.rows(TodoListSection.Todo).single().inactive)
    }

    @Test
    fun crossConversationOpenTaskPlanAndSupervisorHeldCardsAreDetected() {
        val openPlan = TaskPlan(
            id = "plan_other",
            conversation = "conv_other",
            state = "open",
            tasks = listOf(PlanTask(title = "Run benchmark", todoId = "t_planned")),
        )
        val planned = todo(
            id = "t_planned",
            view = TodoSummary(TodoPhase.Todo, TodoListSection.Todo, TodoReason.Rest, rank = 0),
        )
        val heldWorker = Session(
            machineId = "box",
            sessionId = "s_held",
            title = "Worker",
            state = "needs_you",
            status = "blocked",
            pendingInteractions = 1,
        )
        val heldCard = Interaction(
            id = "ix_held",
            machineId = "box",
            sessionId = "s_held",
            kind = "permission",
            delegating = true,
        )
        val supervised = todo(
            id = "t_held",
            agents = listOf(TodoAgent("box", "s_held")),
            view = TodoSummary(TodoPhase.Working, TodoListSection.Working, TodoReason.PersonaWorking, rank = 0),
        )
        val projection = projectTodos(
            todos = listOf(planned, supervised),
            lookup = { key -> if (key == heldWorker.key) heldWorker else null },
            now = now,
            pendingCards = indexPendingCards(listOf(heldCard)),
            features = setOf(TODO_VIEW_FEATURE),
            plans = listOf(openPlan),
        )

        assertTrue(projection.rows(TodoListSection.Todo).single().needsStartPlan)
        assertTrue(projection.rows(TodoListSection.Working).single().supervisorHandling)
        assertEquals(0, projection.needsYouCount)
    }

    @Test
    fun hiddenNeedsYouExcludesCanWaitAndSupervisorHeldRows() {
        val urgent = todo(
            id = "urgent",
            view = TodoSummary(TodoPhase.NeedsYou, TodoListSection.NeedsYou, TodoReason.OwnerDecides, rank = 0),
        )
        val canWait = todo(
            id = "later",
            view = TodoSummary(TodoPhase.NeedsYou, TodoListSection.CanWait, TodoReason.CanWait, canWait = true, rank = 0),
        )
        val supervised = todo(
            id = "held",
            view = TodoSummary(TodoPhase.Working, TodoListSection.Working, TodoReason.PersonaWorking, rank = 0),
        )
        val count = hiddenNeedsYou(
            todos = listOf(urgent, canWait, supervised),
            shown = emptyList(),
            lookup = { null },
            now = now,
            features = setOf(TODO_VIEW_FEATURE),
        )
        assertEquals(1, count)
    }

    @Test
    fun withoutOmitsDirectionPlacedRowsAndRecalculatesCounts() {
        val first = todo(
            id = "t1",
            view = TodoSummary(TodoPhase.Working, TodoListSection.Working, TodoReason.AgentRunning, rank = 0),
        )
        val second = todo(
            id = "t2",
            view = TodoSummary(TodoPhase.Working, TodoListSection.Working, TodoReason.AgentRunning, rank = 1),
        )
        val projection = projectTodos(listOf(first, second), { null }, now, features = setOf(TODO_VIEW_FEATURE))
        val remaining = projection.without(setOf("t1"))
        assertEquals(1, remaining.listed(TodoListSection.Working))
        assertEquals(listOf("t2"), remaining.rows(TodoListSection.Working).map { it.todo.id })
    }
}
