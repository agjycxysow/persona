package persona.core.domain.tasks

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import persona.core.contracts.Interaction
import persona.core.contracts.JsonCodec
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.TODO_VIEW_FEATURE
import persona.core.contracts.Todo
import persona.core.contracts.generated.TodoListSection
import persona.core.contracts.generated.TodoPhase
import persona.core.contracts.generated.TodoSummary
import persona.core.contracts.parseTime
import persona.core.domain.FixtureReader

/**
 * Replays every case in `spec/fixtures/todo-view/todo_view.json` through Android's server-authoritative
 * [projectTodos] engine, verifying section placement, rank, closed/open, can_wait, inactive, seen, asks,
 * steps, next_change_at, counts, and #17453 supervisor-handling classification.
 */
@RunWith(Parameterized::class)
class TodoViewProjectionFixtureTest(
    private val caseName: String,
    private val fixture: FixtureReader.Case,
) {
    companion object {
        private val SUPERVISOR_HANDLING_CASES = setOf(
            "failed_start_supervised",
            "agent_asks_held_by_supervisor",
        )

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = FixtureReader.read("todo-view").map { case ->
            val name = case.value.getValue("name").jsonPrimitive.content
            arrayOf(name, case)
        }
    }

    @Test
    fun projectsAuthoritativeServerViewAccurately() {
        val input = fixture.value.getValue("input").jsonObject
        val expectedView = JsonCodec.decodeFromJsonElement<TodoSummary>(
            fixture.value.getValue("expected").jsonObject.getValue("view")
        )
        val now = Instant.parse(input.getValue("now").jsonPrimitive.content).toEpochMilli()
        val zone = input["loc"]?.jsonPrimitive?.content?.let(ZoneId::of) ?: ZoneOffset.UTC
        val restoredAt = input["restored_at"]?.jsonPrimitive?.content
        val somedayUntil = input["someday_until"]?.jsonPrimitive?.content
        val superseded = input["superseded"]?.jsonPrimitive?.boolean ?: false
        val rawTodo = JsonCodec.decodeFromJsonElement<Todo>(input.getValue("todo"))
        val todo = rawTodo.copy(
            restoredAt = restoredAt ?: rawTodo.restoredAt,
            somedayUntil = somedayUntil ?: rawTodo.somedayUntil,
            view = expectedView,
        )
        val sessions = input["sessions"]?.jsonArray?.map { JsonCodec.decodeFromJsonElement<Session>(it) }.orEmpty()
        val interactions = input["interactions"]?.jsonArray?.map { JsonCodec.decodeFromJsonElement<Interaction>(it) }.orEmpty()
        val byKey = sessions.associateBy { it.key }
        val lookup: (SessionKey) -> Session? = { byKey[it] }
        val pendingCards = indexPendingCards(interactions)

        val projection = projectTodos(
            todos = listOf(todo),
            lookup = lookup,
            now = now,
            zone = zone,
            known = if (superseded) setOf(todo.id) else emptySet(),
            pendingCards = pendingCards,
            features = setOf(TODO_VIEW_FEATURE),
        )

        assertTrue("$caseName should use authoritative todo_view", projection.useView)
        assertTrue("$caseName view must be known", isKnownTodoView(expectedView))
        assertFalse("$caseName view must not be expired at input.now", projection.hasExpiredView)

        val expectedNextMs = parseTime(expectedView.nextChangeAt)?.toEpochMilli()
        assertEquals("$caseName next_change_at", expectedNextMs, projection.nextChangeAtMs)

        val sectionRows = projection.rows(expectedView.section)
        assertEquals("$caseName row placed in ${expectedView.section}", 1, sectionRows.size)
        for (other in TodoListSection.ALL) {
            if (other != expectedView.section) {
                assertTrue("$caseName must not appear in $other", projection.rows(other).isEmpty())
            }
        }

        val row = sectionRows.single()
        assertTrue("$caseName byView", row.byView)
        assertEquals("$caseName section", expectedView.section, row.section)
        assertEquals("$caseName rank", expectedView.rank, row.rank)
        assertEquals("$caseName closed", expectedView.phase == TodoPhase.Done, row.closed)
        assertEquals("$caseName inactive", !expectedView.inactive.isNullOrEmpty(), row.inactive)
        assertEquals(
            "$caseName canWait",
            expectedView.canWait == true || expectedView.section == TodoListSection.CanWait,
            row.canWait,
        )
        assertEquals("$caseName seen", expectedView.seen == true, row.seen)
        assertEquals("$caseName asks", expectedView.asks.orEmpty(), row.asks)
        assertEquals("$caseName steps", expectedView.steps?.takeIf { it.total > 0 }, row.steps)

        val expectedOpen = if (expectedView.phase != TodoPhase.Done && expectedView.section != TodoListSection.Someday) 1 else 0
        assertEquals("$caseName openCount", expectedOpen, projection.openCount)
        val expectedNeedsYou = if (expectedView.section == TodoListSection.NeedsYou && !todo.quiet) 1 else 0
        assertEquals("$caseName needsYouCount (CanWait excluded)", expectedNeedsYou, projection.needsYouCount)
        val expectedInProgress = if (expectedView.section == TodoListSection.Working || expectedView.section == TodoListSection.Waiting) 1 else 0
        assertEquals("$caseName inProgressCount", expectedInProgress, projection.inProgressCount)

        if (caseName in SUPERVISOR_HANDLING_CASES) {
            assertTrue("$caseName must report #17453 supervisorHandling", row.supervisorHandling)
        } else if (caseName == "persona_working" || caseName == "supervisor_held_vs_real_owner_ask") {
            assertFalse("$caseName must not report supervisorHandling", row.supervisorHandling)
        }
    }
}
