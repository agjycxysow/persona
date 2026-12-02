package persona.feature.chat

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.CONVERSATION_TOPICS_FEATURE
import persona.core.contracts.ConversationTopic
import persona.core.contracts.ConversationTopicAddInput
import persona.core.contracts.ConversationTopicBoard
import persona.core.contracts.ConversationTopicCounts
import persona.core.contracts.ConversationTopicFreshness
import persona.core.contracts.ConversationTopicLabels
import persona.core.contracts.ConversationTopicPatchInput
import persona.core.contracts.ConversationTopicSourceState
import persona.core.contracts.ConversationTopicStatus
import persona.core.contracts.ConversationTopicTodoProjection
import persona.core.contracts.ConversationTopicTodoState
import persona.core.contracts.ConversationTopicsCapability
import persona.core.contracts.ConversationTopicsEvent
import persona.core.contracts.ConversationTopicsRead
import persona.core.contracts.Machine
import persona.core.contracts.ServerEvent
import persona.core.contracts.Session
import persona.core.contracts.SessionInfo
import persona.core.contracts.SessionKey
import persona.core.contracts.api.AssistantManagement
import persona.core.contracts.api.AssistantRefused
import persona.core.contracts.api.ChatAction
import persona.core.contracts.api.ChatActionResult
import persona.core.contracts.api.ChatActions
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.ScheduledTask
import persona.core.contracts.api.SocketHello
import persona.core.contracts.generated.TodoPhase
import persona.core.contracts.generated.TodoReason
import persona.core.contracts.generated.TodoSummary
import persona.core.designsystem.AppStyle
import persona.core.designsystem.LocalHubFeatures
import persona.core.designsystem.PersonaTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en")
class ConversationTopicsOverviewTest {
    @get:Rule val rule = createComposeRule()

    private val chatActions = object : ChatActions {
        override suspend fun isMuted(session: Session) = false
        override suspend fun execute(session: Session, action: ChatAction) = ChatActionResult.Done
        override suspend fun verify(session: Session, action: ChatAction) = ChatActionResult.Done
        override suspend fun info(session: Session) = SessionInfo(sessionId = session.sessionId, cwd = "/repo")
    }

    private val assistantSession = Session(
        machineId = "hub",
        sessionId = "conv-1",
        title = "Project planning",
        agent = "claude",
        assistant = true,
        state = "idle",
    )

    private fun labels() = ConversationTopicLabels(
        needsAction = "Needs action",
        handedOff = "Handed off",
        resolved = "Resolved",
        fresh = "Recorded topics are up to date",
        stale = "New content is waiting to be organized",
        incomplete = "This review is incomplete",
        error = "The last organization attempt failed",
        unknown = "Review status is unknown",
        unavailable = "Conversation review is unavailable",
        pendingDelivery = "Waiting for delivery",
    )

    private fun topicsApi(
        read: () -> ConversationTopicsRead,
        onPatch: (ConversationTopicPatchInput) -> ConversationTopicsRead = { read() },
    ): AssistantManagement = object : AssistantManagement {
        override suspend fun warm() = Unit
        override suspend fun endConversation(session: SessionKey) = Unit
        override suspend fun tasks(): List<ScheduledTask> = emptyList()
        override suspend fun saveTask(task: ScheduledTask) = task
        override suspend fun deleteTask(id: String) = Unit
        override suspend fun runTask(id: String) = SessionKey("hub", "conv-1")
        override suspend fun freshTask(id: String) = ScheduledTask()
        override suspend fun runs() = emptyList<persona.core.contracts.api.Run>()
        override suspend fun notes() = persona.core.contracts.api.AssistantNotes("")
        override suspend fun setNotes(text: String) = Unit
        override suspend fun memory() = emptyList<persona.core.contracts.api.MemoryFile>()
        override suspend fun saveMemory(name: String, content: String) = Unit
        override suspend fun deleteMemory(name: String) = Unit
        override suspend fun conversationTopics(session: SessionKey) = read()
        override suspend fun addConversationTopic(
            session: SessionKey,
            input: ConversationTopicAddInput,
        ) = read()
        override suspend fun patchConversationTopic(
            session: SessionKey,
            itemId: String,
            input: ConversationTopicPatchInput,
        ) = onPatch(input)
    }

    @Test fun emptyBoardHasZeroPresenceAndNoOuterBadge() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val state = ChatChromeState(res, chatActions, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), {}, {})
        val emptyState = conversationTopicsUiStateOf(
            ConversationTopicsRead(
                capability = ConversationTopicsCapability.Available,
                board = ConversationTopicBoard(logicalConversationId = "conv-1", version = 0, freshness = ConversationTopicFreshness.Unknown),
                labels = labels(),
            ),
        )
        assertFalse(emptyState.toBadge().shown)

        rule.setContent {
            PersonaTheme(style = AppStyle.Glass, reduceMotion = true) {
                ChatHeader(
                    session = assistantSession,
                    machine = Machine("hub", "Hub", online = true),
                    sessions = listOf(assistantSession),
                    state = state,
                    connection = ConnectionState.Online,
                    readOnly = false,
                    onBack = {},
                    onOpenSession = null,
                    onConnectionDetails = null,
                    onOverlay = {},
                    topicsState = emptyState,
                )
                SessionOverviewSheet(
                    session = assistantSession,
                    machine = Machine("hub", "Hub", online = true),
                    machines = listOf(Machine("hub", "Hub", online = true)),
                    childRows = emptyList(),
                    state = state,
                    topicsState = emptyState,
                    onDismiss = {},
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("overview-topics-entry").assertDoesNotExist()
        rule.onNodeWithTag("section-topics-header").assertDoesNotExist()
        rule.onNodeWithText("What we talked about").assertDoesNotExist()
    }

    @Test fun unavailableStateShowsHonestNoticeNeverZeroPendingAndNoBadge() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val state = ChatChromeState(res, chatActions, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), {}, {})
        val unavailable = conversationTopicsUiStateOf(
            ConversationTopicsRead(capability = ConversationTopicsCapability.Unavailable, board = null, labels = labels()),
        )
        assertFalse(unavailable.toBadge().shown)

        rule.setContent {
            PersonaTheme(style = AppStyle.Glass, reduceMotion = true) {
                SessionOverviewSheet(
                    session = assistantSession,
                    machine = Machine("hub", "Hub", online = true),
                    machines = listOf(Machine("hub", "Hub", online = true)),
                    childRows = emptyList(),
                    state = state,
                    topicsState = unavailable,
                    onDismiss = {},
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("topics-unavailable-notice").assertIsDisplayed()
        rule.onNodeWithText("Conversation review is unavailable").assertExists()
        rule.onAllNodesWithText("0 needs action").assertCountEquals(0)
    }

    @Test fun groupedListSupportsJumpsMutationsRefreshAndPersistentSuppression() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val chrome = ChatChromeState(res, chatActions, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), {}, {})
        val board = ConversationTopicBoard(
            logicalConversationId = "conv-1",
            goal = "Ship mobile review",
            version = 3,
            freshness = ConversationTopicFreshness.Fresh,
            persistent = true,
            counts = ConversationTopicCounts(needsAction = 1, handedOff = 1, resolved = 1, total = 3),
            topics = listOf(
                ConversationTopic(
                    id = "t-needs",
                    title = "Confirm rollout date",
                    status = ConversationTopicStatus.NeedsAction,
                    todoId = "todo-pending",
                    sourceItemId = "item-10",
                    sourceState = ConversationTopicSourceState.Available,
                ),
                ConversationTopic(
                    id = "t-handed",
                    title = "Verify migration script",
                    status = ConversationTopicStatus.HandedOff,
                    todoId = "todo-7",
                    sourceItemId = "item-12",
                    sourceState = ConversationTopicSourceState.Missing,
                    todo = ConversationTopicTodoProjection(
                        state = ConversationTopicTodoState.Available,
                        summary = TodoSummary(phase = TodoPhase.NeedsYou, reason = TodoReason.FailedStart),
                    ),
                ),
                ConversationTopic(
                    id = "t-resolved",
                    title = "Keep existing sheet",
                    status = ConversationTopicStatus.Resolved,
                    resolution = "Reused SessionOverviewSheet",
                    sourceState = ConversationTopicSourceState.Unknown,
                ),
            ),
        )
        val ready = conversationTopicsUiStateOf(
            ConversationTopicsRead(capability = ConversationTopicsCapability.Available, board = board, labels = labels()),
        )
        assertTrue(ready.toBadge().shown)
        assertEquals(1, ready.toBadge().needsAction)

        val jumped = mutableListOf<String>()
        val openedTodos = mutableListOf<String>()
        val resolvedCalls = mutableListOf<Pair<String, String>>()
        val reopenedCalls = mutableListOf<String>()
        val deletedCalls = mutableListOf<String>()
        val addedCalls = mutableListOf<Triple<String, Boolean, String>>()
        var refreshed = 0

        val topicActions = ConversationTopicsActions(
            onRefresh = { refreshed++ },
            onAdd = { title, isResolved, resolution -> addedCalls += Triple(title, isResolved, resolution) },
            onResolve = { topic, resolution -> resolvedCalls += topic.id to resolution },
            onReopen = { topic -> reopenedCalls += topic.id },
            onDelete = { topic -> deletedCalls += topic.id },
        )

        rule.setContent {
            PersonaTheme(style = AppStyle.Glass, reduceMotion = true) {
                SessionOverviewSheet(
                    session = assistantSession,
                    machine = Machine("hub", "Hub", online = true),
                    machines = listOf(Machine("hub", "Hub", online = true)),
                    childRows = emptyList(),
                    state = chrome,
                    onOpenTodo = { openedTodos += it },
                    topicsState = ready,
                    topicsActions = topicActions,
                    onJumpToMessage = { jumped += it },
                    onDismiss = {},
                )
            }
        }
        rule.waitForIdle()

        // Persistent conversation never shows closing/up-to-date wrap-up copy.
        rule.onAllNodesWithText("Recorded topics are up to date").assertCountEquals(0)
        rule.onNodeWithText("What we talked about").assertExists()
        rule.onNodeWithText("Ship mobile review").assertExists()
        rule.onNodeWithText("Confirm rollout date").assertExists()
        rule.onNodeWithText("Waiting for delivery").assertExists()

        // Source jump and linked to-do status badge + jump.
        rule.onNodeWithTag("topic-source:t-needs").performClick()
        assertEquals(listOf("item-10"), jumped)

        rule.onNodeWithTag("session-overview-list").performScrollToKey("topic:handed:t-handed")
        rule.onNodeWithText("Start failed").assertExists()
        rule.onNodeWithTag("topic-todo:t-handed").performClick()
        assertEquals(listOf("todo-7"), openedTodos)

        // Manual refresh & add missed topic.
        rule.onNodeWithTag("session-overview-list").performScrollToKey("section-topics")
        rule.onNodeWithTag("topics-refresh-button").performClick()
        assertEquals(1, refreshed)

        rule.onNodeWithTag("topics-add-button").performClick()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("topics-add-title-input")))
            .performTextInput("Check Japanese copy")
        rule.onNodeWithText("Add").performClick()
        rule.waitForIdle()
        assertEquals(listOf(Triple("Check Japanese copy", false, "")), addedCalls)

        // Resolve needs_action topic with outcome note.
        rule.onNodeWithTag("session-overview-list").performScrollToKey("topic:needs:t-needs")
        rule.onNodeWithTag("topic-menu:t-needs").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Mark resolved").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Completed").performClick()
        rule.onNodeWithText("Save").performClick()
        rule.waitForIdle()
        assertEquals(listOf("t-needs" to "Completed"), resolvedCalls)

        // Reopen & delete resolved topic.
        rule.onNodeWithTag("session-overview-list").performScrollToKey("topic:resolved:t-resolved")
        rule.onNodeWithText("Reused SessionOverviewSheet").assertExists()
        rule.onNodeWithTag("topic-menu:t-resolved").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Reopen").performClick()
        rule.waitForIdle()
        assertEquals(listOf("t-resolved"), reopenedCalls)

        rule.onNodeWithTag("topic-menu:t-resolved").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        assertEquals(listOf("t-resolved"), deletedCalls)
    }

    @Test fun reopenSendsOnlyStatusWithoutClearingResolution() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val resolvedTopic = ConversationTopic(
            id = "t-resolved",
            title = "Keep the outcome",
            status = ConversationTopicStatus.Resolved,
            resolution = "Confirmed the existing sheet",
        )
        val read = ConversationTopicsRead(
            capability = ConversationTopicsCapability.Available,
            board = ConversationTopicBoard(
                logicalConversationId = "conv-1",
                version = 4,
                freshness = ConversationTopicFreshness.Fresh,
                counts = ConversationTopicCounts(resolved = 1, total = 1),
                topics = listOf(resolvedTopic),
            ),
            labels = labels(),
        )
        val patches = mutableListOf<ConversationTopicPatchInput>()
        val fakeApi = topicsApi(read = { read }, onPatch = { input ->
            patches += input
            read
        })
        val controller = ConversationTopicsController(
            session = SessionKey("hub", "conv-1"),
            api = fakeApi,
            connection = null,
            featureSupported = true,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            res = res,
        )
        controller.reload()
        rule.waitForIdle()
        assertTrue(controller.state.value is ConversationTopicsUiState.Ready)

        controller.reopenTopic(resolvedTopic)
        rule.waitForIdle()

        val input = patches.single()
        assertEquals(4L, input.expectedVersion)
        assertEquals(ConversationTopicStatus.NeedsAction, input.status)
        assertNull(input.resolution)
        controller.stop()
    }

    @Test fun missingConversationHidesTopicsInsteadOfShowingUnavailable() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val fakeApi = topicsApi(read = {
            throw AssistantRefused("conversation_topics_not_found", "Conversation missing")
        })
        val controller = ConversationTopicsController(
            session = SessionKey("hub", "conv-1"),
            api = fakeApi,
            connection = null,
            featureSupported = true,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            res = res,
        )

        controller.reload()
        rule.waitForIdle()

        assertEquals(ConversationTopicsUiState.Hidden, controller.state.value)
        assertFalse(controller.state.value.toBadge().shown)
        assertEquals(0, conversationTopicsItemCount(controller.state.value))
        controller.stop()
    }

    @Test fun conflictNoticeSurvivesTheSilentReloadUntilDismissed() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val topic = ConversationTopic(
            id = "t-needs",
            title = "Resolve the rollout",
            status = ConversationTopicStatus.NeedsAction,
        )
        fun read(version: Long) = ConversationTopicsRead(
            capability = ConversationTopicsCapability.Available,
            board = ConversationTopicBoard(
                logicalConversationId = "conv-1",
                version = version,
                freshness = ConversationTopicFreshness.Fresh,
                counts = ConversationTopicCounts(needsAction = 1, total = 1),
                topics = listOf(topic),
            ),
            labels = labels(),
        )
        var currentRead = read(4)
        val fakeApi = topicsApi(
            read = { currentRead },
            onPatch = { throw AssistantRefused("conversation_topics_conflict", "Board changed") },
        )
        val controller = ConversationTopicsController(
            session = SessionKey("hub", "conv-1"),
            api = fakeApi,
            connection = null,
            featureSupported = true,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            res = res,
        )
        controller.reload()
        rule.waitForIdle()
        currentRead = read(5)

        controller.resolveTopic(topic, "Done")
        rule.waitUntil(5_000) {
            (controller.state.value as? ConversationTopicsUiState.Ready)?.board?.version == 5L
        }

        val landed = controller.state.value as ConversationTopicsUiState.Ready
        assertEquals("Board changed", landed.actionError)
        controller.dismissError()
        assertNull((controller.state.value as ConversationTopicsUiState.Ready).actionError)
        controller.stop()
    }

    @Test fun controllerRefreshesOnMatchingWebsocketInvalidationEvent() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 4)
        val fakeConnection = object : HubConnection {
            override val state = MutableStateFlow<ConnectionState>(ConnectionState.Online)
            override val events = events
            override fun reconnect() = Unit
            override fun send(message: JsonObject) = true
        }
        var calls = 0
        val fakeApi = object : AssistantManagement {
            override suspend fun warm() = Unit
            override suspend fun endConversation(session: SessionKey) = Unit
            override suspend fun tasks(): List<ScheduledTask> = emptyList()
            override suspend fun saveTask(task: ScheduledTask) = task
            override suspend fun deleteTask(id: String) = Unit
            override suspend fun runTask(id: String) = SessionKey("hub", "conv-1")
            override suspend fun freshTask(id: String) = ScheduledTask()
            override suspend fun runs() = emptyList<persona.core.contracts.api.Run>()
            override suspend fun notes() = persona.core.contracts.api.AssistantNotes("")
            override suspend fun setNotes(text: String) = Unit
            override suspend fun memory() = emptyList<persona.core.contracts.api.MemoryFile>()
            override suspend fun saveMemory(name: String, content: String) = Unit
            override suspend fun deleteMemory(name: String) = Unit
            override suspend fun conversationTopics(session: SessionKey): ConversationTopicsRead {
                calls++
                return ConversationTopicsRead(
                    capability = ConversationTopicsCapability.Available,
                    board = ConversationTopicBoard(
                        logicalConversationId = session.sessionId,
                        version = calls.toLong(),
                        freshness = ConversationTopicFreshness.Fresh,
                        counts = ConversationTopicCounts(needsAction = calls, total = calls),
                        topics = listOf(
                            ConversationTopic(
                                id = "t-$calls",
                                title = "Topic v$calls",
                                status = ConversationTopicStatus.NeedsAction,
                            ),
                        ),
                    ),
                    labels = labels(),
                )
            }
            override suspend fun addConversationTopic(
                session: SessionKey,
                input: ConversationTopicAddInput,
            ) = conversationTopics(session)
            override suspend fun patchConversationTopic(
                session: SessionKey,
                itemId: String,
                input: ConversationTopicPatchInput,
            ) = conversationTopics(session)
        }

        val chrome = ChatChromeState(res, chatActions, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), {}, {})
        rule.setContent {
            CompositionLocalProvider(LocalHubFeatures provides setOf(CONVERSATION_TOPICS_FEATURE)) {
                PersonaTheme(style = AppStyle.Glass, reduceMotion = true) {
                    ChatHeader(
                        session = assistantSession,
                        machine = Machine("hub", "Hub", online = true),
                        sessions = listOf(assistantSession),
                        state = chrome,
                        connection = ConnectionState.Online,
                        readOnly = false,
                        onBack = {},
                        onOpenSession = null,
                        onConnectionDetails = null,
                        onOverlay = {},
                        overviewConnection = fakeConnection,
                        assistantManagement = fakeApi,
                    )
                }
            }
        }
        rule.waitForIdle()
        assertEquals(1, calls)
        rule.onNodeWithTag("overview-topics-entry").assertIsDisplayed()

        // Unrelated conversation event is ignored; matching conversation event triggers live reread.
        events.tryEmit(ConversationTopicsEvent(conversation = "other-conv", version = 9))
        rule.waitForIdle()
        assertEquals(1, calls)

        events.tryEmit(ConversationTopicsEvent(conversation = "conv-1", version = 2))
        rule.waitForIdle()
        assertEquals(2, calls)
    }
}
