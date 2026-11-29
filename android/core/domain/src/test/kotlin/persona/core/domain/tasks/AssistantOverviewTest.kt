package persona.core.domain.tasks

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.GroupKeys
import persona.core.contracts.Interaction
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.Supervision
import persona.core.contracts.TaskProgress
import persona.core.contracts.Todo
import persona.core.contracts.TodoAgent
import persona.core.contracts.TodoPRStatus
import persona.core.contracts.generated.TodoWait
import persona.core.contracts.generated.TodoWaitKind

class AssistantOverviewTest {
    private val now = persona.core.contracts.parseTime("2026-11-29T07:05:00Z")!!.toEpochMilli()
    private val recent = "2026-11-29T07:00:00Z"
    private val earlier = "2026-11-29T06:00:00Z"

    @Test
    fun `Todo contract deserializes part_of, after, and kind losslessly and defaults when absent`() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(
            Todo.serializer(),
            """{"id":"t-child","title":"Step 2","kind":"concern","part_of":"t-root","after":["t-step-1","t-step-0"]}""",
        )
        assertEquals("t-root", decoded.partOf)
        assertEquals(listOf("t-step-1", "t-step-0"), decoded.after)
        assertEquals("concern", decoded.kind)

        val legacy = json.decodeFromString(Todo.serializer(), """{"id":"t-legacy","title":"Legacy"}""")
        assertEquals(null, legacy.partOf)
        assertEquals(emptyList<String>(), legacy.after)
        assertEquals("", legacy.kind)
    }

    @Test
    fun `rolls up multi-level partOf children including done siblings into top-level concern and computes progress`() {
        val concern = Todo(id = "c-release", title = "Release v2", kind = "concern", createdAt = earlier, updatedAt = earlier)
        val mid = Todo(id = "t-mid", title = "Android track", partOf = "c-release", createdAt = earlier, updatedAt = earlier)
        val doneChild = Todo(id = "t-done", title = "Prepare build", partOf = "t-mid", doneAt = recent, createdAt = earlier, updatedAt = recent)
        val cancelledChild = Todo(id = "t-cancel", title = "Dropped step", partOf = "c-release", doneAt = recent, cancelledAt = recent, createdAt = earlier)
        val activeAgent = TodoAgent(machineId = "box", sessionId = "ses_worker1234", title = "Release worker")
        val activeChild = Todo(
            id = "t-active",
            title = "Run UI verification",
            partOf = "t-mid",
            agents = listOf(activeAgent),
            supervision = Supervision(progress = TaskProgress(text = "Running Compose checks session_id=ses_worker1234")),
            createdAt = recent,
            updatedAt = recent,
        )
        val orphan = Todo(id = "t-orphan", title = "Triage crash log", createdAt = recent, updatedAt = recent)

        val session = Session(machineId = "box", sessionId = "ses_worker1234", title = "Release worker", state = "working", status = "working")
        val sessions = mapOf(session.key to session)

        val running = listOf(
            RunningEntry.Task(activeChild, TriageStatus.Working),
            RunningEntry.Task(orphan, TriageStatus.Working),
        )
        val overview = buildRunningOverview(
            running = running,
            allTodos = listOf(concern, mid, doneChild, cancelledChild, activeChild, orphan),
            lookup = { sessions[it] },
            now = now,
        )

        assertEquals(2, overview.activeItems.size)
        assertEquals(0, overview.externalItems.size)

        val releaseItem = overview.activeItems.first { it.id == "c-release" }
        assertEquals("Release v2", releaseItem.title)
        // Non-cancelled children under c-release: mid (open), doneChild (done), activeChild (open) -> 1 / 3
        assertEquals(1, releaseItem.doneCount)
        assertEquals(3, releaseItem.totalCount)
        assertEquals(1f / 3f, releaseItem.ratio, 0.001f)
        assertTrue(releaseItem.active)

        val summary = releaseItem.summary as OverviewSummary.ActiveChild
        assertEquals("Run UI verification", summary.childTitle)
        assertEquals("Running Compose checks", summary.text)

        val activeStep = releaseItem.steps.first { it.todo.id == "t-active" }
        assertEquals(SessionKey("box", "ses_worker1234"), activeStep.agentKey)
        assertEquals("Release worker", activeStep.agentTitle)

        val orphanItem = overview.activeItems.first { it.id == "t-orphan" }
        assertEquals("Triage crash log", orphanItem.title)
        assertEquals(1, orphanItem.steps.size)
    }

    @Test
    fun `protects against partOf cycles and self-references`() {
        val a = Todo(id = "a", title = "Cycle A", partOf = "b", createdAt = recent)
        val b = Todo(id = "b", title = "Cycle B", partOf = "a", createdAt = recent)
        val self = Todo(id = "self", title = "Self Loop", partOf = "self", createdAt = recent)

        val byId = listOf(a, b, self).associateBy { it.id }
        assertEquals("b", resolveTopLevelOpenRoot(a, byId).id)
        assertEquals("self", resolveTopLevelOpenRoot(self, byId).id)

        val overview = buildRunningOverview(
            running = listOf(
                RunningEntry.Task(a, TriageStatus.Working),
                RunningEntry.Task(self, TriageStatus.Working),
            ),
            allTodos = listOf(a, b, self),
            lookup = { null },
            now = now,
        )
        assertEquals(2, overview.activeItems.size)
    }

    @Test
    fun `prioritizes after prerequisite title over PR status and notes`() {
        val root = Todo(id = "r1", title = "Ship API", notes = "First note line\nSecond line", createdAt = earlier)
        val prereq = Todo(id = "p1", title = "Land schema migration", createdAt = earlier)
        val blockedChild = Todo(
            id = "c1",
            title = "Deploy service",
            partOf = "r1",
            after = listOf("p1"),
            prUrl = "https://github.com/org/repo/pull/1",
            prStatus = TodoPRStatus(url = "https://github.com/org/repo/pull/1", state = "open", conflicts = true, checkedAt = recent),
            createdAt = recent,
        )

        val overview = buildRunningOverview(
            running = listOf(RunningEntry.Task(blockedChild, TriageStatus.NotStarted)),
            allTodos = listOf(root, prereq, blockedChild),
            lookup = { null },
            now = now,
        )
        val item = (overview.activeItems + overview.externalItems).single()
        val summary = item.summary as OverviewSummary.WaitingAfter
        assertEquals(listOf("Land schema migration"), summary.titles)
    }

    @Test
    fun `routes passive external PR and parked items into externalItems while keeping standalone agents`() {
        val prTask = Todo(
            id = "t-pr",
            title = "Upstream refactor",
            prUrl = "https://github.com/org/repo/pull/99",
            prStatus = TodoPRStatus(url = "https://github.com/org/repo/pull/99", state = "open", review = "required", checkedAt = recent),
            createdAt = recent,
            updatedAt = recent,
        )
        val parkedTask = Todo(
            id = "t-parked",
            title = "Wait for partner reply",
            notes = "Follow up next week",
            supervision = Supervision(state = "parked"),
            wait = TodoWait(kind = TodoWaitKind.Parked, reason = "Waiting on partner sign-off"),
            createdAt = earlier,
            updatedAt = earlier,
        )
        val noteOnlyTask = Todo(
            id = "t-note",
            title = "Draft architecture doc",
            notes = "Outline caching strategy\nMore details",
            createdAt = recent,
            updatedAt = recent,
        )
        val standalone = Session(machineId = "box", sessionId = "manual-1", title = "Inspect logs", state = "working", status = "working")

        val overview = buildRunningOverview(
            running = listOf(
                RunningEntry.Task(prTask, TriageStatus.NotStarted),
                RunningEntry.Task(parkedTask, TriageStatus.NotStarted),
                RunningEntry.Task(noteOnlyTask, TriageStatus.NotStarted),
                RunningEntry.Agent(standalone),
            ),
            allTodos = listOf(prTask, parkedTask, noteOnlyTask),
            lookup = { null },
            now = now,
        )

        assertEquals(1, overview.activeItems.size)
        assertEquals("t-note", overview.activeItems.single().id)
        assertEquals(OverviewSummary.NoteLine("Outline caching strategy"), overview.activeItems.single().summary)

        assertEquals(2, overview.externalItems.size)
        val prItem = overview.externalItems.first { it.id == "t-pr" }
        assertTrue(prItem.passiveExternal)
        assertFalse(prItem.active)
        assertEquals(OverviewSummary.ExternalPr(TodoRestStatus.PrInReview), prItem.summary)

        val parkedItem = overview.externalItems.first { it.id == "t-parked" }
        assertTrue(parkedItem.passiveExternal)
        assertEquals(OverviewSummary.ExternalWait("Waiting on partner sign-off"), parkedItem.summary)

        assertEquals(1, overview.standaloneAgents.size)
        assertEquals("manual-1", overview.standaloneAgents.single().session.sessionId)
        assertEquals(2, overview.activeCount)
        assertEquals(2, overview.externalCount)
    }

    @Test
    fun `indexPendingCards ignores display mirrors and normalizes group-suffixed keys for overview classification`() {
        val groupedMachine = GroupKeys.machine("box", "g12345678")
        val prSession = Session(machineId = "box", sessionId = "pr-agent", title = "PR worker", state = "idle", status = "done")
        val prTask = Todo(
            id = "t-pr-mirror",
            title = "Wait on upstream merge",
            prUrl = "https://github.com/org/repo/pull/101",
            prStatus = TodoPRStatus(url = "https://github.com/org/repo/pull/101", state = "open", review = "required", checkedAt = recent),
            agents = listOf(TodoAgent(machineId = "box", sessionId = "pr-agent", title = "PR worker", linkedAt = recent)),
            createdAt = recent,
            updatedAt = recent,
        )
        val mirrorCard = Interaction(
            id = "ix-mirror",
            machineId = groupedMachine,
            sessionId = "pr-agent",
            kind = "permission",
            delegating = false,
            mirrorOf = "ix-origin",
            createdAt = recent,
        )
        val supervisorHeldGrouped = Interaction(
            id = "ix-held",
            machineId = groupedMachine,
            sessionId = "sup-agent",
            kind = "permission",
            delegating = true,
            createdAt = recent,
        )
        val heldSession = Session(machineId = "box", sessionId = "sup-agent", title = "Held worker", state = "needs_you", status = "blocked")
        val heldTask = Todo(
            id = "t-held-grouped",
            title = "Supervisor held grouped task",
            agents = listOf(TodoAgent(machineId = "box", sessionId = "sup-agent", title = "Held worker", linkedAt = recent)),
            createdAt = recent,
            updatedAt = recent,
        )

        val pending = indexPendingCards(listOf(mirrorCard, supervisorHeldGrouped))
        val sessions = mapOf(prSession.key to prSession, heldSession.key to heldSession)

        val overview = buildRunningOverview(
            running = listOf(
                RunningEntry.Task(prTask, TriageStatus.FollowUp),
                RunningEntry.Task(heldTask, TriageStatus.Working, supervisorHandling = true),
            ),
            allTodos = listOf(prTask, heldTask),
            lookup = { sessions[GroupKeys.rawKey(it)] },
            now = now,
            pendingCards = pending,
        )

        // Display mirror must not taint prTask into NeedsYou or eject it from externalItems
        assertEquals(1, overview.externalItems.size)
        assertEquals("t-pr-mirror", overview.externalItems.single().id)
        assertEquals(OverviewSummary.ExternalPr(TodoRestStatus.PrInReview), overview.externalItems.single().summary)

        // Group-suffixed supervisor-held card must normalize via GroupKeys.rawKey and keep heldTask active
        assertEquals(1, overview.activeItems.size)
        assertEquals("t-held-grouped", overview.activeItems.single().id)
        assertTrue(overview.activeItems.single().active)
    }
}
