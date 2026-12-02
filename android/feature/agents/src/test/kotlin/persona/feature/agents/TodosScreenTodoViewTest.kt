package persona.feature.agents

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlinx.serialization.json.JsonObject
import persona.core.contracts.FeedItem
import persona.core.contracts.FeedResponse
import persona.core.contracts.Interaction
import persona.core.contracts.PlanTask
import persona.core.contracts.ServerEvent
import persona.core.contracts.Session
import persona.core.contracts.TODO_VIEW_FEATURE
import persona.core.contracts.TaskPlan
import persona.core.contracts.Todo
import persona.core.contracts.TodoAgent
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.TasksApi
import persona.core.contracts.generated.OwnerAsk
import persona.core.contracts.generated.OwnerAskHome
import persona.core.contracts.generated.OwnerAskKind
import persona.core.contracts.generated.TodoLine
import persona.core.contracts.generated.TodoLineArg
import persona.core.contracts.generated.TodoLineKey
import persona.core.contracts.generated.TodoListSection
import persona.core.contracts.generated.TodoPhase
import persona.core.contracts.generated.TodoReason
import persona.core.contracts.generated.TodoStepCount
import persona.core.contracts.generated.TodoSummary
import persona.core.designsystem.PersonaTheme
import persona.core.domain.tasks.TasksStore

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h2400dp")
class TodosScreenTodoViewTest {
    @get:Rule val rule = createComposeRule()

    private val now = Instant.parse("2026-11-10T12:00:00Z")

    private class FakeConnection : HubConnection {
        override val state = MutableStateFlow(ConnectionState.WaitingForNetwork)
        override val events = MutableSharedFlow<ServerEvent>()
        override fun reconnect() = Unit
        override fun send(message: JsonObject) = true
    }

    private class FakeTasksApi(
        private val initialTodos: List<Todo>,
        featureSet: Set<String>,
    ) : TasksApi {
        var todosReads = 0
        override val features = MutableStateFlow(featureSet)
        override suspend fun todos(): List<Todo> {
            todosReads++
            return initialTodos
        }
        override suspend fun feed(conversation: String, since: String?): FeedResponse = FeedResponse()
        override suspend fun startPlan(id: String, remember: Boolean): TaskPlan = error("unused")
        override suspend fun dismissPlan(id: String): TaskPlan = error("unused")
        override suspend fun setTodoSeen(id: String, seen: Boolean): Todo =
            initialTodos.first { it.id == id }.copy(seenAt = if (seen) "2026-11-10T12:01:00Z" else null)
        override suspend fun retryTask(todoId: String): Todo = error("unused")
        override suspend fun removeTask(todoId: String) = Unit
        override suspend fun route(conversation: String, todoId: String, text: String): FeedItem = error("unused")
        override suspend fun today(conversation: String): FeedItem = error("unused")
        override suspend fun mainConversation(): String? = null
        override suspend fun inboxReply(itemId: String, text: String, card: String?) = Unit
    }

    @Test
    fun rendersAuthoritativeSectionsCanWaitWaitingStepsSupervisorHandlingAndInactiveRestore() {
        val workerSession = Session(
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
        val needsSecond = Todo(
            id = "needs_2",
            title = "Second ranked decision",
            updatedAt = "2026-11-10T11:59:00Z",
            view = TodoSummary(
                phase = TodoPhase.NeedsYou,
                section = TodoListSection.NeedsYou,
                reason = TodoReason.OwnerDecides,
                line = TodoLine(TodoLineKey.Decision.raw, mapOf(TodoLineArg.TEXT to "Approve rollout?")),
                rank = 2,
                asks = listOf(
                    OwnerAsk(id = "a1", kind = OwnerAskKind.DECISION, home = OwnerAskHome.TODO),
                    OwnerAsk(id = "a2", kind = OwnerAskKind.QUESTION, home = OwnerAskHome.RUN),
                ),
            ),
        )
        val needsFirst = Todo(
            id = "needs_1",
            title = "First ranked decision",
            updatedAt = "2026-11-10T09:00:00Z",
            view = TodoSummary(
                phase = TodoPhase.NeedsYou,
                section = TodoListSection.NeedsYou,
                reason = TodoReason.OwnerDecides,
                line = TodoLine(TodoLineKey.Decision.raw, mapOf(TodoLineArg.TEXT to "Choose hotel", TodoLineArg.RECOMMEND to "Hanami")),
                rank = 0,
            ),
        )
        val canWait = Todo(
            id = "can_wait_1",
            title = "Picnic spot for weekend",
            view = TodoSummary(
                phase = TodoPhase.NeedsYou,
                section = TodoListSection.CanWait,
                reason = TodoReason.CanWait,
                line = TodoLine(
                    TodoLineKey.DecisionDefault.raw,
                    mapOf(TodoLineArg.TEXT to "Which park?", TodoLineArg.RECOMMEND to "Maruyama"),
                ),
                rank = 0,
                canWait = true,
            ),
        )
        val supervised = Todo(
            id = "held_1",
            title = "Supervisor held task",
            agents = listOf(TodoAgent("box", "s_held")),
            view = TodoSummary(
                phase = TodoPhase.Working,
                section = TodoListSection.Working,
                reason = TodoReason.PersonaWorking,
                line = TodoLine(TodoLineKey.PersonaWorking.raw, mapOf(TodoLineArg.TEXT to "Reviewing permission")),
                rank = 0,
                steps = TodoStepCount(done = 1, total = 3),
            ),
        )
        val waitingExternal = Todo(
            id = "wait_1",
            title = "PR waiting for merge",
            view = TodoSummary(
                phase = TodoPhase.Waiting,
                section = TodoListSection.Waiting,
                reason = TodoReason.PrOpen,
                line = TodoLine(TodoLineKey.PrOpen.raw),
                rank = 0,
            ),
        )
        val inactiveTodo = Todo(
            id = "inactive_1",
            title = "Stale errand",
            view = TodoSummary(
                phase = TodoPhase.Todo,
                section = TodoListSection.Todo,
                reason = TodoReason.Rest,
                inactive = "2026-11-07T09:00:00Z",
                rank = 0,
            ),
        )
        val somedayTodo = Todo(
            id = "someday_1",
            title = "Learn pottery",
            view = TodoSummary(
                phase = TodoPhase.Someday,
                section = TodoListSection.Someday,
                reason = TodoReason.Deferred,
                line = TodoLine(TodoLineKey.Someday.raw),
                rank = 0,
            ),
        )
        val unknownFallback = Todo(
            id = "fallback_1",
            title = "Future enum fallback task",
            view = TodoSummary(
                phase = TodoPhase.NeedsYou,
                section = TodoListSection.Unknown("future_bucket"),
                reason = TodoReason.Unknown("future_reason"),
                rank = 0,
            ),
        )

        var openedId: String? = null
        rule.setContent {
            PersonaTheme(reduceMotion = true) {
                TodosScreen(
                    todos = listOf(needsSecond, needsFirst, canWait, supervised, waitingExternal, inactiveTodo, somedayTodo, unknownFallback),
                    sessions = listOf(workerSession),
                    tasks = null,
                    onBack = {},
                    onOpenTodo = { openedId = it },
                    now = now,
                    pending = listOf(heldCard),
                )
            }
        }
        rule.waitForIdle()

        // Authoritative section headers present
        rule.onNodeWithTag("todos-section-needs-you", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("todos-section-can-wait", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("todos-section-working", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("todos-section-waiting", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("todos-section-todo", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("todos-section-someday", useUnmergedTree = true).assertIsDisplayed()

        // Rank ordering: rank 0 row appears above rank 2 row
        val yFirst = rule.onNodeWithTag("todo-view-row-needs_1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val ySecond = rule.onNodeWithTag("todo-view-row-needs_2", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("Expected rank 0 above rank 2 ($yFirst < $ySecond)", yFirst < ySecond)

        // Multi-ask suffix, #17453 supervisor handling, steps progress, waiting subtitle, fallback row
        rule.onNodeWithText("2 asks", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("todo-supervisor-handling-held_1", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Supervisor handling", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("todo-steps-held_1", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Steps 1/3", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Waiting for a merge", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Future enum fallback task", useUnmergedTree = true).assertExists()

        // Can wait starts folded and unfolds on click
        assertTrue(rule.onAllNodesWithText("Picnic spot for weekend", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("todos-section-can-wait", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Picnic spot for weekend", useUnmergedTree = true).assertExists()

        // Someday starts folded and unfolds on click
        assertTrue(rule.onAllNodesWithText("Learn pottery", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("todos-section-someday", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Learn pottery", useUnmergedTree = true).assertExists()

        // Inactive badge clears immediately on Restore
        rule.onNodeWithTag("todo-inactive-inactive_1", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Restore", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Inactive", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // Click opens detail
        rule.onNodeWithText("First ranked decision", useUnmergedTree = true).performClick()
        assertEquals("needs_1", openedId)
    }

    @Test
    fun hubWithoutTodoViewFallsBackToLegacySectionsAndExpiredNextChangeTriggersReload() {
        val expiredTodo = Todo(
            id = "expired_1",
            title = "Finished yesterday",
            view = TodoSummary(
                phase = TodoPhase.Ready,
                section = TodoListSection.JustFinished,
                reason = TodoReason.FinishedRecent,
                since = "2026-11-09T10:00:00Z",
                nextChangeAt = "2026-11-10T11:59:00Z", // strictly before `now`
                rank = 0,
                seen = true,
            ),
        )

        // 1. Hub WITHOUT todo_view: ignores todo.view, uses legacy triageTodos ("Other open").
        val legacyScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val legacyApi = FakeTasksApi(listOf(expiredTodo), featureSet = setOf("todo_seen"))
            val legacyStore = TasksStore(legacyApi, FakeConnection(), legacyScope)
            rule.setContent {
                PersonaTheme(reduceMotion = true) {
                    TodosScreen(listOf(expiredTodo), emptyList(), legacyStore, onBack = {}, onOpenTodo = {}, now = now)
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Other open", useUnmergedTree = true).assertExists()
            assertEquals(0, legacyApi.todosReads)
        } finally {
            legacyScope.cancel()
        }
    }

    @Test
    fun expiredNextChangeAtWithTodoViewEnabledTriggersReloadAndReevaluatesSection() {
        val expiredSomeday = Todo(
            id = "someday_back",
            title = "Return from Someday",
            view = TodoSummary(
                phase = TodoPhase.Someday,
                section = TodoListSection.Someday,
                reason = TodoReason.Deferred,
                nextChangeAt = "2026-11-10T11:59:00Z", // expired at `now`
                rank = 0,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val api = FakeTasksApi(listOf(expiredSomeday), featureSet = setOf(TODO_VIEW_FEATURE))
            val store = TasksStore(api, FakeConnection(), scope)
            rule.setContent {
                PersonaTheme(reduceMotion = true) {
                    TodosScreen(listOf(expiredSomeday), emptyList(), store, onBack = {}, onOpenTodo = {}, now = now)
                }
            }
            rule.waitForIdle()
            // Re-evaluated locally out of Someday into To do, AND triggered hub reload.
            rule.onNodeWithTag("todos-section-todo", useUnmergedTree = true).assertExists()
            rule.onNodeWithText("Return from Someday", useUnmergedTree = true).assertExists()
            assertTrue("Expected expired next_change_at to trigger reloadTodos()", api.todosReads >= 1)
        } finally {
            scope.cancel()
        }
    }
}
