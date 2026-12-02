package persona.feature.chat

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import persona.core.contracts.CONVERSATION_TOPICS_FEATURE
import persona.core.contracts.ConversationTopic
import persona.core.contracts.ConversationTopicAddInput
import persona.core.contracts.ConversationTopicBoard
import persona.core.contracts.ConversationTopicFreshness
import persona.core.contracts.ConversationTopicLabels
import persona.core.contracts.ConversationTopicPatchInput
import persona.core.contracts.ConversationTopicStatus
import persona.core.contracts.ConversationTopicTodoProjection
import persona.core.contracts.ConversationTopicTodoState
import persona.core.contracts.ConversationTopicsCapability
import persona.core.contracts.ConversationTopicsEvent
import persona.core.contracts.ConversationTopicsRead
import persona.core.contracts.Hello
import persona.core.contracts.SessionKey
import persona.core.contracts.api.AssistantManagement
import persona.core.contracts.api.AssistantRefused
import persona.core.contracts.api.HubConnection
import persona.core.contracts.generated.TodoPhase
import persona.core.contracts.generated.TodoReason
import persona.core.designsystem.Status
import persona.core.designsystem.operationFeedback

/** Authoritative UI state for one assistant conversation's Conversation Topics board. */
sealed interface ConversationTopicsUiState {
    /** Non-assistant conversation or surface without assistant management wired. */
    data object Hidden : ConversationTopicsUiState

    /** Initial read in flight; never displays zero counts or an outer badge. */
    data object Loading : ConversationTopicsUiState

    /** Feature available, but the conversation has no substantive topics yet (zero presence). */
    data class Empty(
        val board: ConversationTopicBoard,
        val labels: ConversationTopicLabels,
    ) : ConversationTopicsUiState

    /** Substantive board content (or an explicit incomplete/error board state) ready to display. */
    data class Ready(
        val board: ConversationTopicBoard,
        val labels: ConversationTopicLabels,
        val refreshing: Boolean = false,
        val mutating: Boolean = false,
        val actionError: String? = null,
    ) : ConversationTopicsUiState

    /** Hub/manager does not advertise `conversation_topics`, or durable store is unready. */
    data class Unavailable(val message: String? = null) : ConversationTopicsUiState

    /** Read failed (network/server error); honestly reports unknown status with retry, never 0 pending. */
    data class Unknown(val message: String? = null) : ConversationTopicsUiState
}

/** Lightweight outer overview entry badge state; hidden when empty, loading, or unavailable/unknown. */
data class ConversationTopicsBadge(
    val shown: Boolean = false,
    val needsAction: Int = 0,
    val total: Int = 0,
)

/** Grouped live topics for rendering in priority order. */
data class GroupedConversationTopics(
    val needsAction: List<ConversationTopic> = emptyList(),
    val handedOff: List<ConversationTopic> = emptyList(),
    val resolved: List<ConversationTopic> = emptyList(),
    val other: List<ConversationTopic> = emptyList(),
)

/** Canonical badge label and status tone for a topic's linked to-do projection. */
data class LinkedTodoBadge(
    val label: String,
    val status: Status?,
    val openable: Boolean,
)

/** User actions exposed by the Conversation Topics UI. */
data class ConversationTopicsActions(
    val onReload: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onAdd: (title: String, resolved: Boolean, resolution: String) -> Unit = { _, _, _ -> },
    val onResolve: (topic: ConversationTopic, resolution: String) -> Unit = { _, _ -> },
    val onReopen: (topic: ConversationTopic) -> Unit = {},
    val onDelete: (topic: ConversationTopic) -> Unit = {},
    val onDismissError: () -> Unit = {},
)

/** Computes whether an available board has substantive content or an explicit diagnostic state to surface. */
fun ConversationTopicBoard.hasSubstantivePresence(): Boolean =
    counts.total > 0 ||
        topics.isNotEmpty() ||
        goal.isNotBlank() ||
        freshness == ConversationTopicFreshness.Error ||
        freshness == ConversationTopicFreshness.Incomplete

/** Maps a server read response to [ConversationTopicsUiState], never turning unavailable into zero counts. */
fun conversationTopicsUiStateOf(read: ConversationTopicsRead): ConversationTopicsUiState {
    val board = read.board
    if (read.capability != ConversationTopicsCapability.Available || board == null) {
        return ConversationTopicsUiState.Unavailable(read.labels.unavailable.takeIf(String::isNotBlank))
    }
    return if (board.hasSubstantivePresence()) {
        ConversationTopicsUiState.Ready(board = board, labels = read.labels)
    } else {
        ConversationTopicsUiState.Empty(board = board, labels = read.labels)
    }
}

/** Derives the lightweight outer overview badge; empty and unavailable/unknown states keep zero presence. */
fun ConversationTopicsUiState.toBadge(): ConversationTopicsBadge = when (this) {
    is ConversationTopicsUiState.Ready -> {
        val total = maxOf(board.counts.total, board.topics.size)
        val needs = board.counts.needsAction
        ConversationTopicsBadge(
            shown = needs > 0 || total > 0,
            needsAction = needs,
            total = total,
        )
    }
    else -> ConversationTopicsBadge()
}

/** Groups topics by authoritative server status while preserving unknown future statuses. */
fun groupConversationTopics(topics: List<ConversationTopic>): GroupedConversationTopics {
    val needsAction = mutableListOf<ConversationTopic>()
    val handedOff = mutableListOf<ConversationTopic>()
    val resolved = mutableListOf<ConversationTopic>()
    val other = mutableListOf<ConversationTopic>()
    for (topic in topics) {
        when (topic.status) {
            ConversationTopicStatus.NeedsAction -> needsAction += topic
            ConversationTopicStatus.HandedOff -> handedOff += topic
            ConversationTopicStatus.Resolved -> resolved += topic
            is ConversationTopicStatus.Unknown -> other += topic
        }
    }
    return GroupedConversationTopics(
        needsAction = needsAction,
        handedOff = handedOff,
        resolved = resolved,
        other = other,
    )
}

/** Formats the independent live status badge for a linked to-do projection without altering the topic's own state. */
fun linkedTodoBadge(todo: ConversationTopicTodoProjection?, res: Resources): LinkedTodoBadge {
    if (todo == null) {
        return LinkedTodoBadge(res.getString(R.string.chat_topics_todo_unknown), Status.Unknown, openable = true)
    }
    return when (todo.state) {
        ConversationTopicTodoState.Missing ->
            LinkedTodoBadge(res.getString(R.string.chat_topics_todo_missing), Status.NeedsYou, openable = false)
        ConversationTopicTodoState.Unavailable, is ConversationTopicTodoState.Unknown ->
            LinkedTodoBadge(res.getString(R.string.chat_topics_todo_unknown), Status.Unknown, openable = true)
        ConversationTopicTodoState.Available -> {
            val summary = todo.summary
                ?: return LinkedTodoBadge(res.getString(R.string.chat_topics_todo_unknown), Status.Unknown, openable = true)
            when {
                summary.reason == TodoReason.FailedStart ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_failed), Status.NeedsYou, openable = true)
                summary.reason == TodoReason.Canceled ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_canceled), Status.Offline, openable = true)
                summary.phase == TodoPhase.NeedsYou ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_needs_you), Status.NeedsYou, openable = true)
                summary.phase == TodoPhase.Working ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_working), Status.Working, openable = true)
                summary.phase == TodoPhase.Waiting ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_waiting), Status.Waiting, openable = true)
                summary.phase == TodoPhase.Ready ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_ready), Status.Unread, openable = true)
                summary.phase == TodoPhase.Done ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_done), Status.Idle, openable = true)
                summary.phase == TodoPhase.Todo ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_todo), null, openable = true)
                summary.phase == TodoPhase.Someday ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_someday), null, openable = true)
                else ->
                    LinkedTodoBadge(res.getString(R.string.chat_topics_todo_unknown), Status.Unknown, openable = true)
            }
        }
    }
}

/**
 * Manages loading, WebSocket invalidation refresh, and owner corrections for one assistant conversation's
 * Conversation Topics board.
 */
class ConversationTopicsController(
    private val session: SessionKey,
    private val api: AssistantManagement,
    private val connection: HubConnection?,
    private val featureSupported: Boolean,
    private val scope: CoroutineScope,
    private val res: Resources,
) {
    private val _state = MutableStateFlow<ConversationTopicsUiState>(
        if (featureSupported) ConversationTopicsUiState.Loading else ConversationTopicsUiState.Unavailable(),
    )
    val state: StateFlow<ConversationTopicsUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var eventJob: Job? = null

    fun start() {
        if (!featureSupported) {
            _state.value = ConversationTopicsUiState.Unavailable()
            return
        }
        reload()
        if (eventJob == null && connection != null) {
            eventJob = scope.launch {
                connection.events.collect { event ->
                    when (event) {
                        is ConversationTopicsEvent -> {
                            if (event.conversation == session.sessionId) {
                                reload(silent = true)
                            }
                        }
                        is Hello -> {
                            if (CONVERSATION_TOPICS_FEATURE in event.features) {
                                reload(silent = true)
                            } else {
                                _state.value = ConversationTopicsUiState.Unavailable()
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    fun stop() {
        loadJob?.cancel()
        eventJob?.cancel()
        loadJob = null
        eventJob = null
    }

    fun reload(silent: Boolean = false) {
        if (!featureSupported) {
            _state.value = ConversationTopicsUiState.Unavailable()
            return
        }
        loadJob?.cancel()
        if (!silent && _state.value !is ConversationTopicsUiState.Ready) {
            _state.value = ConversationTopicsUiState.Loading
        }
        loadJob = scope.launch {
            try {
                val read = api.conversationTopics(session)
                val next = conversationTopicsUiStateOf(read)
                val actionError = if (silent) (_state.value as? ConversationTopicsUiState.Ready)?.actionError else null
                _state.value = if (next is ConversationTopicsUiState.Ready && actionError != null) {
                    next.copy(actionError = actionError)
                } else {
                    next
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if ((e as? AssistantRefused)?.code == "conversation_topics_not_found") {
                    _state.value = ConversationTopicsUiState.Hidden
                    return@launch
                }
                val message = (e as? AssistantRefused)?.message?.takeIf(String::isNotBlank)
                    ?: operationFeedback(e).text.resolve(res)
                if (!silent || _state.value !is ConversationTopicsUiState.Ready) {
                    _state.value = ConversationTopicsUiState.Unknown(message)
                } else {
                    _state.update { current ->
                        (current as? ConversationTopicsUiState.Ready)?.copy(refreshing = false, actionError = message) ?: current
                    }
                }
            }
        }
    }

    fun refresh() {
        val current = _state.value
        if (current is ConversationTopicsUiState.Ready) {
            _state.value = current.copy(refreshing = true, actionError = null)
        }
        scope.launch {
            try {
                api.refreshConversationTopics(session)
                reload(silent = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                reportActionError(e)
            }
        }
    }

    fun addTopic(title: String, resolved: Boolean, resolution: String) {
        val trimmedTitle = title.trim()
        val trimmedResolution = resolution.trim()
        if (trimmedTitle.isEmpty()) return
        if (resolved && trimmedResolution.isEmpty()) return
        val version = currentVersion() ?: return
        setMutating(true)
        scope.launch {
            try {
                val read = api.addConversationTopic(
                    session,
                    ConversationTopicAddInput(
                        expectedVersion = version,
                        title = trimmedTitle,
                        status = if (resolved) ConversationTopicStatus.Resolved else ConversationTopicStatus.NeedsAction,
                        resolution = trimmedResolution.takeIf { it.isNotEmpty() },
                    ),
                )
                _state.value = conversationTopicsUiStateOf(read)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                reportActionError(e)
            }
        }
    }

    fun resolveTopic(topic: ConversationTopic, resolution: String) {
        val trimmedResolution = resolution.trim()
        if (trimmedResolution.isEmpty()) return
        patchTopic(
            topic.id,
            ConversationTopicPatchInput(
                expectedVersion = currentVersion() ?: return,
                status = ConversationTopicStatus.Resolved,
                resolution = trimmedResolution,
            ),
        )
    }

    fun reopenTopic(topic: ConversationTopic) {
        patchTopic(
            topic.id,
            ConversationTopicPatchInput(
                expectedVersion = currentVersion() ?: return,
                status = ConversationTopicStatus.NeedsAction,
            ),
        )
    }

    fun deleteTopic(topic: ConversationTopic) {
        patchTopic(
            topic.id,
            ConversationTopicPatchInput(
                expectedVersion = currentVersion() ?: return,
                deleted = true,
            ),
        )
    }

    fun dismissError() {
        _state.update { current ->
            (current as? ConversationTopicsUiState.Ready)?.copy(actionError = null) ?: current
        }
    }

    fun actions(): ConversationTopicsActions = ConversationTopicsActions(
        onReload = { reload() },
        onRefresh = ::refresh,
        onAdd = ::addTopic,
        onResolve = ::resolveTopic,
        onReopen = ::reopenTopic,
        onDelete = ::deleteTopic,
        onDismissError = ::dismissError,
    )

    private fun patchTopic(itemId: String, input: ConversationTopicPatchInput) {
        setMutating(true)
        scope.launch {
            try {
                val read = api.patchConversationTopic(session, itemId, input)
                _state.value = conversationTopicsUiStateOf(read)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                reportActionError(e)
            }
        }
    }

    private fun currentVersion(): Long? = when (val s = _state.value) {
        is ConversationTopicsUiState.Ready -> s.board.version
        is ConversationTopicsUiState.Empty -> s.board.version
        else -> null
    }

    private fun setMutating(value: Boolean) {
        _state.update { current ->
            (current as? ConversationTopicsUiState.Ready)?.copy(mutating = value, actionError = null) ?: current
        }
    }

    private fun reportActionError(e: Exception) {
        val refused = e as? AssistantRefused
        if (refused?.code == "conversation_topics_not_found") {
            _state.value = ConversationTopicsUiState.Hidden
            return
        }
        val isConflict = refused?.code == "conversation_topics_conflict"
        val message = when {
            isConflict -> refused.message?.takeIf(String::isNotBlank)
                ?: res.getString(R.string.chat_topics_conflict_reloaded)
            refused != null && !refused.message.isNullOrBlank() -> refused.message.orEmpty()
            else -> operationFeedback(e).text.resolve(res).ifBlank { res.getString(R.string.chat_topics_action_failed) }
        }
        _state.update { current ->
            (current as? ConversationTopicsUiState.Ready)?.copy(
                refreshing = false,
                mutating = false,
                actionError = message,
            ) ?: current
        }
        if (isConflict) {
            reload(silent = true)
        }
    }
}

/** Remembers and binds a [ConversationTopicsController] for an active assistant conversation. */
@Composable
fun rememberConversationTopicsController(
    session: SessionKey?,
    isAssistant: Boolean,
    api: AssistantManagement?,
    connection: HubConnection?,
    features: Set<String>,
): ConversationTopicsController? {
    if (!isAssistant || session == null || api == null) return null
    val scope = rememberCoroutineScope()
    val res = LocalResources.current
    val supported = CONVERSATION_TOPICS_FEATURE in features
    val controller = remember(session, api, connection, supported) {
        ConversationTopicsController(
            session = session,
            api = api,
            connection = connection,
            featureSupported = supported,
            scope = scope,
            res = res,
        )
    }
    LaunchedEffect(controller) { controller.start() }
    DisposableEffect(controller) { onDispose { controller.stop() } }
    return controller
}
