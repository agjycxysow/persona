package persona.feature.chat

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.FeedItem
import persona.core.contracts.GroupKeys
import persona.core.contracts.Interaction
import persona.core.contracts.FeedResponse
import persona.core.contracts.ServerEvent
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.Supervision
import persona.core.contracts.TaskPlan
import persona.core.contracts.TaskProgress
import persona.core.contracts.Todo
import persona.core.contracts.TodoAgent
import persona.core.contracts.TodoPRStatus
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.TasksApi
import persona.core.designsystem.AppStyleStore
import persona.core.designsystem.LocalAppStyleStore
import persona.core.designsystem.PersonaTheme
import persona.core.domain.tasks.TasksStore
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h900dp")
class AssistantRunningOverviewTrayTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var scope: CoroutineScope
    private val nowIso = Instant.now().toString()

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        rule.activity.getSharedPreferences("persona-appearance", Context.MODE_PRIVATE).edit().clear().commit()
        rule.activity.getSharedPreferences(RunningTrayModeStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        scope.cancel()
        rule.activity.getSharedPreferences("persona-appearance", Context.MODE_PRIVATE).edit().clear().commit()
        rule.activity.getSharedPreferences(RunningTrayModeStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun hostFor(
        todos: List<Todo>,
        sessions: List<Session>,
        onOpen: (SessionKey) -> Unit,
    ): AssistantTaskHost {
        val api = object : TasksApi {
            override val features: StateFlow<Set<String>> = MutableStateFlow(emptySet())
            override suspend fun todos(): List<Todo> = todos
            override suspend fun feed(conversation: String, since: String?): FeedResponse = FeedResponse()
            override suspend fun startPlan(id: String, remember: Boolean): TaskPlan = error("unused")
            override suspend fun dismissPlan(id: String): TaskPlan = error("unused")
            override suspend fun retryTask(todoId: String): Todo = error("unused")
            override suspend fun answerTaskStart(todoId: String, choice: String): Todo = error("unused")
            override suspend fun removeTask(todoId: String) = Unit
            override suspend fun route(conversation: String, todoId: String, text: String): FeedItem = error("unused")
            override suspend fun today(conversation: String): FeedItem = error("unused")
            override suspend fun mainConversation(): String = "main"
            override suspend fun inboxReply(itemId: String, text: String, card: String?) = Unit
        }
        val connection = object : HubConnection {
            override val state = MutableStateFlow(ConnectionState.WaitingForNetwork)
            override val events = MutableSharedFlow<ServerEvent>()
            override fun reconnect() = Unit
            override fun send(message: JsonObject) = true
        }
        val tasks = TasksStore(api, connection, scope).also {
            it.mainConversation.value = "main"
            it.load("main")
            it.reloadTodos()
        }
        return AssistantTaskHost(
            tasks = tasks,
            conversation = "main",
            sessions = sessions,
            machineName = { "Computer" },
            onOpen = onOpen,
            onError = {},
            say = {},
            pending = emptyList(),
            sheet = mutableStateOf(null),
        )
    }

    @Test
    fun `switches between details and overview, persists choice, expands steps, and opens bound agent`() {
        val opened = mutableListOf<SessionKey>()
        val workerSession = Session(
            machineId = "box",
            sessionId = "worker-1",
            title = "Build worker",
            cwd = "/demo",
            state = "working",
            status = "working",
            activity = "Running unit tests",
            updatedAt = nowIso,
        )
        val standaloneSession = Session(
            machineId = "box",
            sessionId = "standalone-1",
            title = "Inspect logs",
            cwd = "/demo",
            state = "working",
            status = "working",
            activity = "Checking metrics",
            updatedAt = nowIso,
        )
        val concern = Todo(
            id = "concern-1",
            title = "Ship tray overview",
            kind = "concern",
            origin = "main",
            createdAt = nowIso,
            updatedAt = nowIso,
        )
        val doneStep = Todo(
            id = "step-done",
            title = "Design domain model",
            origin = "main",
            partOf = "concern-1",
            doneAt = nowIso,
            createdAt = nowIso,
            updatedAt = nowIso,
        )
        val activeStep = Todo(
            id = "step-active",
            title = "Build Compose UI",
            origin = "main",
            partOf = "concern-1",
            createdAt = nowIso,
            updatedAt = nowIso,
            agents = listOf(TodoAgent(machineId = "box", sessionId = "worker-1", title = "Build worker", linkedAt = nowIso)),
            supervision = Supervision(progress = TaskProgress(text = "Wiring toggle bar")),
        )
        val externalPr = Todo(
            id = "todo-external",
            title = "Upstream cleanup PR",
            origin = "main",
            createdAt = nowIso,
            updatedAt = nowIso,
            prUrl = "https://github.com/org/repo/pull/42",
            prStatus = TodoPRStatus(url = "https://github.com/org/repo/pull/42", state = "open", review = "required", checkedAt = nowIso),
        )

        val host = hostFor(
            todos = listOf(concern, doneStep, activeStep, externalPr),
            sessions = listOf(workerSession, standaloneSession),
            onOpen = { opened += it },
        )
        val store = AppStyleStore(rule.activity)
        val trayState = AssistantTrayState()

        rule.setContent {
            CompositionLocalProvider(LocalAppStyleStore provides store) {
                PersonaTheme(reduceMotion = true) {
                    AssistantTrays(
                        host, trayState, emptyList(), emptyList(), emptyList(), { 540.dp },
                        busy = false, enabled = true, onApprove = {}, onReview = {}, onSend = {}, onSchedule = {},
                    )
                }
            }
        }
        rule.waitForIdle()

        // Open Running tray: default mode is Details
        rule.onNodeWithTag("assistant-entry-running").performClick()
        rule.waitForIdle()
        assertEquals(AssistantTray.Running, trayState.expanded)
        rule.onNodeWithTag("assistant-running-mode-toggle").assertIsDisplayed()
        rule.onNodeWithTag("assistant-progress-todo:step-active").assertIsDisplayed()

        // Switch to Overview mode and verify SharedPreferences persistence
        rule.onNodeWithText("Overview", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(RunningTrayMode.Overview, RunningTrayModeStore(rule.activity).read())

        // Overview summary and grouped top-level item
        rule.onNodeWithTag("assistant-overview-summary").assertIsDisplayed()
        rule.onNodeWithText("Ship tray overview", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("1 / 2", useUnmergedTree = true).assertIsDisplayed()

        // Expand top-level item to inspect steps and click direct Agent button
        rule.onNodeWithTag("assistant-overview-toggle-concern-1").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("assistant-overview-step-step-active").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("assistant-overview-agent-step-active").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf(SessionKey("box", "worker-1")), opened)

        // Collapse item so lower sections fit cleanly, then click standalone agent
        rule.onNodeWithTag("assistant-overview-toggle-concern-1").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("assistant-agent-standalone-1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("assistant-agent-standalone-1").performClick()
        rule.waitForIdle()
        assertEquals(listOf(SessionKey("box", "worker-1"), SessionKey("box", "standalone-1")), opened)

        // Expand external group and confirm passive PR item appears
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("assistant-overview-external-toggle"))
        rule.onNodeWithTag("assistant-overview-external-toggle").performClick()
        rule.waitForIdle()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("assistant-overview-item-todo-external"))
        rule.onNodeWithTag("assistant-overview-item-todo-external").assertIsDisplayed()
    }

    @Test
    fun `overview mode keeps open-PR task in external group when display mirror card has group-suffixed machineId`() {
        val groupedMachine = GroupKeys.machine("box", "g12345678")
        val prSession = Session(
            machineId = "box",
            sessionId = "pr-worker",
            title = "PR worker",
            cwd = "/demo",
            state = "idle",
            status = "done",
            updatedAt = nowIso,
        )
        val externalPr = Todo(
            id = "todo-external-mirror",
            title = "External PR with mirror",
            origin = "main",
            createdAt = nowIso,
            updatedAt = nowIso,
            agents = listOf(TodoAgent(machineId = "box", sessionId = "pr-worker", title = "PR worker", linkedAt = nowIso)),
            prUrl = "https://github.com/org/repo/pull/77",
            prStatus = TodoPRStatus(url = "https://github.com/org/repo/pull/77", state = "open", review = "required", checkedAt = nowIso),
        )
        val mirrorCard = Interaction(
            id = "ix-mirror-ui",
            machineId = groupedMachine,
            sessionId = "pr-worker",
            kind = "permission",
            delegating = false,
            mirrorOf = "ix-source",
            createdAt = nowIso,
        )
        val host = hostFor(
            todos = listOf(externalPr),
            sessions = listOf(prSession),
            onOpen = {},
        )
        val store = AppStyleStore(rule.activity)
        val trayState = AssistantTrayState()

        rule.setContent {
            CompositionLocalProvider(LocalAppStyleStore provides store) {
                PersonaTheme(reduceMotion = true) {
                    AssistantTrays(
                        host, trayState, listOf(mirrorCard), emptyList(), emptyList(), { 540.dp },
                        busy = false, enabled = true, onApprove = {}, onReview = {}, onSend = {}, onSchedule = {},
                    )
                }
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("assistant-entry-running").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Overview", useUnmergedTree = true).performClick()
        rule.waitForIdle()

        // Must stay in the collapsible external group despite the mirror_of card
        rule.onNodeWithTag("assistant-overview-external-toggle").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("assistant-overview-item-todo-external-mirror").assertIsDisplayed()
    }
}
