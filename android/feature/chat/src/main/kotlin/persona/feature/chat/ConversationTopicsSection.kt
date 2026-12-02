package persona.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import persona.core.contracts.ConversationTopic
import persona.core.contracts.ConversationTopicBoard
import persona.core.contracts.ConversationTopicFreshness
import persona.core.contracts.ConversationTopicLabels
import persona.core.contracts.ConversationTopicSourceState
import persona.core.contracts.ConversationTopicStatus
import persona.core.designsystem.GroupPosition
import persona.core.designsystem.JAction
import persona.core.designsystem.JButton
import persona.core.designsystem.JButtonKind
import persona.core.designsystem.JButtonSize
import persona.core.designsystem.JDialog
import persona.core.designsystem.JGroupItem
import persona.core.designsystem.JIcon
import persona.core.designsystem.JIconButton
import persona.core.designsystem.JMenu
import persona.core.designsystem.JNotice
import persona.core.designsystem.JSectionHeader
import persona.core.designsystem.JStatusDot
import persona.core.designsystem.JTag
import persona.core.designsystem.JTextField
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Status
import persona.core.designsystem.Tokens
import persona.core.designsystem.icons.PersonaIcons
import persona.core.designsystem.rowPadding

/** Holds transient modal dialog selections for Conversation Topics owner mutations. */
class ConversationTopicsDialogState {
    var adding by mutableStateOf(false)
    var resolving by mutableStateOf<ConversationTopic?>(null)
    var deleting by mutableStateOf<ConversationTopic?>(null)
}

@Composable
fun rememberConversationTopicsDialogState(): ConversationTopicsDialogState = remember { ConversationTopicsDialogState() }

/**
 * Lightweight outer overview entry button with count/dot badge; renders nothing when empty, loading,
 * or unavailable/unknown so short conversations keep zero presence.
 */
@Composable
fun ConversationTopicsEntryButton(
    badge: ConversationTopicsBadge,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!badge.shown) return
    val label = if (badge.needsAction > 0) {
        stringResource(R.string.chat_topics_entry_pending, badge.needsAction)
    } else {
        stringResource(R.string.chat_topics_entry_available)
    }
    JIconButton(
        icon = PersonaIcons.conversation,
        contentDescription = label,
        onClick = onClick,
        modifier = modifier.testTag("overview-topics-entry"),
        badge = badge.needsAction > 0 || badge.total > 0,
        count = badge.needsAction,
    )
}

/** Exact number of LazyColumn items emitted by [conversationTopicsSection], for accurate section scroll indices. */
internal fun conversationTopicsItemCount(state: ConversationTopicsUiState): Int = when (state) {
    ConversationTopicsUiState.Hidden,
    ConversationTopicsUiState.Loading,
    is ConversationTopicsUiState.Empty,
    -> 0
    is ConversationTopicsUiState.Unavailable,
    is ConversationTopicsUiState.Unknown,
    -> 2 // section header + honest notice
    is ConversationTopicsUiState.Ready -> {
        val grouped = groupConversationTopics(state.board.topics)
        var count = 1 // header
        if (state.board.goal.isNotBlank() || hasTopicsSummaryLine(state.board)) count++
        if (hasFreshnessBanner(state.board)) count++
        if (!state.actionError.isNullOrBlank()) count++
        if (grouped.needsAction.isNotEmpty()) count += 1 + grouped.needsAction.size
        if (grouped.handedOff.isNotEmpty()) count += 1 + grouped.handedOff.size
        if (grouped.resolved.isNotEmpty()) count += 1 + grouped.resolved.size
        if (grouped.other.isNotEmpty()) count += 1 + grouped.other.size
        count
    }
}

private fun hasTopicsSummaryLine(board: ConversationTopicBoard): Boolean {
    if (board.counts.total > 0) return true
    return !board.persistent && board.freshness == ConversationTopicFreshness.Fresh
}

private fun hasFreshnessBanner(board: ConversationTopicBoard): Boolean = when (board.freshness) {
    ConversationTopicFreshness.Stale,
    ConversationTopicFreshness.Incomplete,
    ConversationTopicFreshness.Error,
    ConversationTopicFreshness.Unavailable,
    -> true
    ConversationTopicFreshness.Unknown -> board.topics.isNotEmpty() || board.goal.isNotBlank()
    ConversationTopicFreshness.Fresh,
    is ConversationTopicFreshness.Other,
    -> false
}

/**
 * Adds the top "What we talked about" (Conversation Topics) section inside a [LazyColumn] such as
 * [SessionOverviewSheet]. Empty states emit zero items for zero presence.
 */
internal fun LazyListScope.conversationTopicsSection(
    state: ConversationTopicsUiState,
    actions: ConversationTopicsActions,
    dialogs: ConversationTopicsDialogState,
    onJumpToMessage: ((String) -> Unit)?,
    onOpenTodo: ((String) -> Unit)?,
    onDismissSheet: () -> Unit,
) {
    when (state) {
        ConversationTopicsUiState.Hidden,
        ConversationTopicsUiState.Loading,
        is ConversationTopicsUiState.Empty,
        -> Unit
        is ConversationTopicsUiState.Unavailable -> {
            item(key = "section-topics") {
                ConversationTopicsHeader(refreshing = false, mutating = false, showControls = false, onRefresh = {}, onAdd = {})
            }
            item(key = "topics-unavailable") {
                JNotice(
                    text = state.message ?: stringResource(R.string.chat_topics_unavailable),
                    modifier = Modifier.testTag("topics-unavailable-notice"),
                    status = Status.Unknown,
                    icon = PersonaIcons.info,
                )
            }
        }
        is ConversationTopicsUiState.Unknown -> {
            item(key = "section-topics") {
                ConversationTopicsHeader(refreshing = false, mutating = false, showControls = false, onRefresh = {}, onAdd = {})
            }
            item(key = "topics-unknown") {
                JNotice(
                    text = state.message ?: stringResource(R.string.chat_topics_unknown),
                    modifier = Modifier.testTag("topics-unknown-notice"),
                    status = Status.Unknown,
                    icon = PersonaIcons.error,
                    actionLabel = stringResource(R.string.chat_info_retry),
                    onAction = actions.onReload,
                )
            }
        }
        is ConversationTopicsUiState.Ready -> {
            val board = state.board
            val labels = state.labels
            val grouped = groupConversationTopics(board.topics)
            item(key = "section-topics") {
                ConversationTopicsHeader(
                    refreshing = state.refreshing,
                    mutating = state.mutating,
                    showControls = true,
                    onRefresh = actions.onRefresh,
                    onAdd = { dialogs.adding = true },
                )
            }
            if (board.goal.isNotBlank() || hasTopicsSummaryLine(board)) {
                item(key = "topics-summary") {
                    ConversationTopicsSummaryCard(board, labels)
                }
            }
            if (hasFreshnessBanner(board)) {
                item(key = "topics-freshness") {
                    ConversationTopicsFreshnessNotice(board, labels, state.refreshing, actions.onRefresh)
                }
            }
            state.actionError?.takeIf(String::isNotBlank)?.let { err ->
                item(key = "topics-action-error") {
                    JNotice(
                        text = err,
                        modifier = Modifier.padding(top = Tokens.Space.xs).testTag("topics-action-error"),
                        status = Status.NeedsYou,
                        icon = PersonaIcons.error,
                        actionLabel = stringResource(R.string.chat_chrome_notice_dismiss),
                        onAction = actions.onDismissError,
                    )
                }
            }
            topicGroupItems(
                keyPrefix = "needs",
                groupTitle = labels.needsAction.ifBlank { null },
                fallbackRes = R.string.chat_topics_needs_action,
                topics = grouped.needsAction,
                labels = labels,
                mutating = state.mutating,
                dialogs = dialogs,
                actions = actions,
                onJumpToMessage = onJumpToMessage,
                onOpenTodo = onOpenTodo,
                onDismissSheet = onDismissSheet,
            )
            topicGroupItems(
                keyPrefix = "handed",
                groupTitle = labels.handedOff.ifBlank { null },
                fallbackRes = R.string.chat_topics_handed_off,
                topics = grouped.handedOff,
                labels = labels,
                mutating = state.mutating,
                dialogs = dialogs,
                actions = actions,
                onJumpToMessage = onJumpToMessage,
                onOpenTodo = onOpenTodo,
                onDismissSheet = onDismissSheet,
            )
            topicGroupItems(
                keyPrefix = "resolved",
                groupTitle = labels.resolved.ifBlank { null },
                fallbackRes = R.string.chat_topics_resolved,
                topics = grouped.resolved,
                labels = labels,
                mutating = state.mutating,
                dialogs = dialogs,
                actions = actions,
                onJumpToMessage = onJumpToMessage,
                onOpenTodo = onOpenTodo,
                onDismissSheet = onDismissSheet,
            )
            topicGroupItems(
                keyPrefix = "other",
                groupTitle = null,
                fallbackRes = R.string.chat_topics_other,
                topics = grouped.other,
                labels = labels,
                mutating = state.mutating,
                dialogs = dialogs,
                actions = actions,
                onJumpToMessage = onJumpToMessage,
                onOpenTodo = onOpenTodo,
                onDismissSheet = onDismissSheet,
            )
        }
    }
}

private fun LazyListScope.topicGroupItems(
    keyPrefix: String,
    groupTitle: String?,
    fallbackRes: Int,
    topics: List<ConversationTopic>,
    labels: ConversationTopicLabels,
    mutating: Boolean,
    dialogs: ConversationTopicsDialogState,
    actions: ConversationTopicsActions,
    onJumpToMessage: ((String) -> Unit)?,
    onOpenTodo: ((String) -> Unit)?,
    onDismissSheet: () -> Unit,
) {
    if (topics.isEmpty()) return
    item(key = "topics-group-$keyPrefix") {
        val label = groupTitle ?: stringResource(fallbackRes)
        JSectionHeader(
            title = stringResource(R.string.chat_topics_group_count, label, topics.size),
            sub = true,
        )
    }
    itemsIndexed(topics, key = { _, topic -> "topic:$keyPrefix:${topic.id}" }) { index, topic ->
        ConversationTopicRow(
            topic = topic,
            labels = labels,
            position = GroupPosition.of(index, topics.size),
            mutating = mutating,
            onJumpToMessage = onJumpToMessage?.let { jump ->
                {
                    onDismissSheet()
                    jump(topic.sourceItemId)
                }
            },
            onOpenTodo = onOpenTodo?.let { open ->
                {
                    onDismissSheet()
                    open(topic.todoId)
                }
            },
            onRequestResolve = { dialogs.resolving = topic },
            onReopen = { actions.onReopen(topic) },
            onRequestDelete = { dialogs.deleting = topic },
        )
    }
}

/**
 * Column-based wrapper for scrollable sheets (such as the Persona tab's Session Info sheet) so the same
 * Conversation Topics UI is shared everywhere.
 */
@Composable
fun ConversationTopicsBlock(
    state: ConversationTopicsUiState,
    actions: ConversationTopicsActions,
    onJumpToMessage: ((String) -> Unit)? = null,
    onOpenTodo: ((String) -> Unit)? = null,
    onDismissSheet: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val dialogs = rememberConversationTopicsDialogState()
    when (state) {
        ConversationTopicsUiState.Hidden,
        ConversationTopicsUiState.Loading,
        is ConversationTopicsUiState.Empty,
        -> return
        is ConversationTopicsUiState.Unavailable -> {
            Column(modifier.fillMaxWidth().padding(bottom = Tokens.Space.m)) {
                ConversationTopicsHeader(refreshing = false, mutating = false, showControls = false, onRefresh = {}, onAdd = {})
                JNotice(
                    text = state.message ?: stringResource(R.string.chat_topics_unavailable),
                    modifier = Modifier.testTag("topics-unavailable-notice"),
                    status = Status.Unknown,
                    icon = PersonaIcons.info,
                )
            }
        }
        is ConversationTopicsUiState.Unknown -> {
            Column(modifier.fillMaxWidth().padding(bottom = Tokens.Space.m)) {
                ConversationTopicsHeader(refreshing = false, mutating = false, showControls = false, onRefresh = {}, onAdd = {})
                JNotice(
                    text = state.message ?: stringResource(R.string.chat_topics_unknown),
                    modifier = Modifier.testTag("topics-unknown-notice"),
                    status = Status.Unknown,
                    icon = PersonaIcons.error,
                    actionLabel = stringResource(R.string.chat_info_retry),
                    onAction = actions.onReload,
                )
            }
        }
        is ConversationTopicsUiState.Ready -> {
            val board = state.board
            val labels = state.labels
            val grouped = remember(board.topics) { groupConversationTopics(board.topics) }
            Column(modifier.fillMaxWidth().padding(bottom = Tokens.Space.m)) {
                ConversationTopicsHeader(
                    refreshing = state.refreshing,
                    mutating = state.mutating,
                    showControls = true,
                    onRefresh = actions.onRefresh,
                    onAdd = { dialogs.adding = true },
                )
                if (board.goal.isNotBlank() || hasTopicsSummaryLine(board)) {
                    ConversationTopicsSummaryCard(board, labels)
                }
                if (hasFreshnessBanner(board)) {
                    ConversationTopicsFreshnessNotice(board, labels, state.refreshing, actions.onRefresh)
                }
                state.actionError?.takeIf(String::isNotBlank)?.let { err ->
                    JNotice(
                        text = err,
                        modifier = Modifier.padding(top = Tokens.Space.xs).testTag("topics-action-error"),
                        status = Status.NeedsYou,
                        icon = PersonaIcons.error,
                        actionLabel = stringResource(R.string.chat_chrome_notice_dismiss),
                        onAction = actions.onDismissError,
                    )
                }
                ConversationTopicGroupColumn(
                    groupTitle = labels.needsAction.ifBlank { stringResource(R.string.chat_topics_needs_action) },
                    topics = grouped.needsAction,
                    labels = labels,
                    mutating = state.mutating,
                    dialogs = dialogs,
                    actions = actions,
                    onJumpToMessage = onJumpToMessage,
                    onOpenTodo = onOpenTodo,
                    onDismissSheet = onDismissSheet,
                )
                ConversationTopicGroupColumn(
                    groupTitle = labels.handedOff.ifBlank { stringResource(R.string.chat_topics_handed_off) },
                    topics = grouped.handedOff,
                    labels = labels,
                    mutating = state.mutating,
                    dialogs = dialogs,
                    actions = actions,
                    onJumpToMessage = onJumpToMessage,
                    onOpenTodo = onOpenTodo,
                    onDismissSheet = onDismissSheet,
                )
                ConversationTopicGroupColumn(
                    groupTitle = labels.resolved.ifBlank { stringResource(R.string.chat_topics_resolved) },
                    topics = grouped.resolved,
                    labels = labels,
                    mutating = state.mutating,
                    dialogs = dialogs,
                    actions = actions,
                    onJumpToMessage = onJumpToMessage,
                    onOpenTodo = onOpenTodo,
                    onDismissSheet = onDismissSheet,
                )
                ConversationTopicGroupColumn(
                    groupTitle = stringResource(R.string.chat_topics_other),
                    topics = grouped.other,
                    labels = labels,
                    mutating = state.mutating,
                    dialogs = dialogs,
                    actions = actions,
                    onJumpToMessage = onJumpToMessage,
                    onOpenTodo = onOpenTodo,
                    onDismissSheet = onDismissSheet,
                )
            }
        }
    }
    ConversationTopicsDialogs(dialogs, actions)
}

@Composable
private fun ConversationTopicGroupColumn(
    groupTitle: String,
    topics: List<ConversationTopic>,
    labels: ConversationTopicLabels,
    mutating: Boolean,
    dialogs: ConversationTopicsDialogState,
    actions: ConversationTopicsActions,
    onJumpToMessage: ((String) -> Unit)?,
    onOpenTodo: ((String) -> Unit)?,
    onDismissSheet: () -> Unit,
) {
    if (topics.isEmpty()) return
    JSectionHeader(
        title = stringResource(R.string.chat_topics_group_count, groupTitle, topics.size),
        sub = true,
    )
    topics.forEachIndexed { index, topic ->
        ConversationTopicRow(
            topic = topic,
            labels = labels,
            position = GroupPosition.of(index, topics.size),
            mutating = mutating,
            onJumpToMessage = onJumpToMessage?.let { jump ->
                {
                    onDismissSheet()
                    jump(topic.sourceItemId)
                }
            },
            onOpenTodo = onOpenTodo?.let { open ->
                {
                    onDismissSheet()
                    open(topic.todoId)
                }
            },
            onRequestResolve = { dialogs.resolving = topic },
            onReopen = { actions.onReopen(topic) },
            onRequestDelete = { dialogs.deleting = topic },
        )
    }
}

@Composable
private fun ConversationTopicsHeader(
    refreshing: Boolean,
    mutating: Boolean,
    showControls: Boolean,
    onRefresh: () -> Unit,
    onAdd: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("section-topics-header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            JSectionHeader(
                title = stringResource(R.string.chat_topics_title),
                leading = {
                    JIcon(
                        PersonaIcons.conversation,
                        null,
                        size = Tokens.Size.markS,
                        tint = PersonaTheme.palette.ink2,
                        decorative = true,
                    )
                },
            )
        }
        if (showControls) {
            JIconButton(
                icon = PersonaIcons.retry,
                contentDescription = stringResource(if (refreshing) R.string.chat_topics_refreshing else R.string.chat_topics_refresh),
                onClick = onRefresh,
                enabled = !refreshing && !mutating,
                modifier = Modifier.testTag("topics-refresh-button"),
            )
            JIconButton(
                icon = PersonaIcons.add,
                contentDescription = stringResource(R.string.chat_topics_add),
                onClick = onAdd,
                enabled = !mutating,
                modifier = Modifier.testTag("topics-add-button"),
            )
        }
    }
}

@Composable
private fun ConversationTopicsSummaryCard(
    board: ConversationTopicBoard,
    labels: ConversationTopicLabels,
) {
    val palette = PersonaTheme.palette
    val type = PersonaTheme.type
    val countParts = buildList {
        if (board.counts.needsAction > 0) {
            add(stringResource(R.string.chat_topics_count_needs_action, board.counts.needsAction))
        }
        if (board.counts.handedOff > 0) {
            add(stringResource(R.string.chat_topics_count_handed_off, board.counts.handedOff))
        }
        if (board.counts.resolved > 0) {
            add(stringResource(R.string.chat_topics_count_resolved, board.counts.resolved))
        }
    }
    // Long-lived conversations (main chat and persistent directions) never show wrap-up / archive copy.
    val summaryText = when {
        countParts.isNotEmpty() -> countParts.joinToString(" · ")
        !board.persistent && board.freshness == ConversationTopicFreshness.Fresh ->
            labels.fresh.ifBlank { stringResource(R.string.chat_topics_fresh) }
        else -> null
    }
    JGroupItem(GroupPosition.Single, Modifier.padding(bottom = Tokens.Space.xs)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = rowPadding, vertical = Tokens.Space.s),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
        ) {
            if (board.goal.isNotBlank()) {
                Text(
                    text = board.goal,
                    style = type.callout.copy(fontWeight = FontWeight.Medium),
                    color = palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (summaryText != null) {
                Text(
                    text = summaryText,
                    style = type.caption,
                    color = if (board.counts.needsAction > 0) palette.status(Status.NeedsYou).text else palette.ink2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("topics-summary-line"),
                )
            }
        }
    }
}

@Composable
private fun ConversationTopicsFreshnessNotice(
    board: ConversationTopicBoard,
    labels: ConversationTopicLabels,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val (text, status, showRefresh) = when (board.freshness) {
        ConversationTopicFreshness.Stale -> Triple(
            labels.stale.ifBlank { stringResource(R.string.chat_topics_stale) },
            Status.Waiting,
            true,
        )
        ConversationTopicFreshness.Incomplete -> Triple(
            labels.incomplete.ifBlank { stringResource(R.string.chat_topics_incomplete) },
            Status.Unknown,
            true,
        )
        ConversationTopicFreshness.Error -> Triple(
            labels.error.ifBlank { stringResource(R.string.chat_topics_error) },
            Status.NeedsYou,
            true,
        )
        ConversationTopicFreshness.Unavailable -> Triple(
            labels.unavailable.ifBlank { stringResource(R.string.chat_topics_unavailable) },
            Status.Unknown,
            false,
        )
        else -> Triple(
            labels.unknown.ifBlank { stringResource(R.string.chat_topics_unknown) },
            Status.Unknown,
            true,
        )
    }
    JNotice(
        text = text,
        modifier = Modifier.padding(bottom = Tokens.Space.xs).testTag("topics-freshness-notice"),
        status = status,
        icon = if (status == Status.NeedsYou) PersonaIcons.error else PersonaIcons.info,
        actionLabel = if (showRefresh && !refreshing) stringResource(R.string.chat_topics_refresh) else null,
        onAction = if (showRefresh && !refreshing) onRefresh else null,
        inlineAction = true,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConversationTopicRow(
    topic: ConversationTopic,
    labels: ConversationTopicLabels,
    position: GroupPosition,
    mutating: Boolean,
    onJumpToMessage: (() -> Unit)?,
    onOpenTodo: (() -> Unit)?,
    onRequestResolve: () -> Unit,
    onReopen: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val palette = PersonaTheme.palette
    val type = PersonaTheme.type
    val res = LocalResources.current
    var menuOpen by remember(topic.id) { mutableStateOf(false) }
    val canJumpSource = onJumpToMessage != null &&
        topic.sourceState == ConversationTopicSourceState.Available &&
        topic.sourceItemId.isNotBlank()
    val todoBadge = remember(topic.todoId, topic.todo, res) {
        if (topic.todoId.isNotBlank()) linkedTodoBadge(topic.todo, res) else null
    }
    val pendingDelivery = topic.status == ConversationTopicStatus.NeedsAction &&
        (topic.targetConversationId.isNotBlank() || topic.todoId.isNotBlank())
    val statusDot = when (topic.status) {
        ConversationTopicStatus.NeedsAction -> Status.NeedsYou
        ConversationTopicStatus.HandedOff -> Status.Working
        ConversationTopicStatus.Resolved -> Status.Idle
        is ConversationTopicStatus.Unknown -> Status.Unknown
    }

    JGroupItem(position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = rowPadding, end = Tokens.Space.xs, top = Tokens.Space.s, bottom = Tokens.Space.s)
                .testTag("topic-row:${topic.id}"),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
        ) {
            Box(Modifier.padding(top = Tokens.Space.xs)) {
                JStatusDot(statusDot, breathes = false)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
            ) {
                Text(
                    text = topic.title,
                    style = type.callout.copy(
                        fontWeight = if (topic.status == ConversationTopicStatus.NeedsAction) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (topic.status == ConversationTopicStatus.Resolved) palette.ink2 else palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (topic.resolution.isNotBlank()) {
                    Text(
                        text = topic.resolution,
                        style = type.caption,
                        color = palette.ink2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (pendingDelivery || todoBadge != null || canJumpSource || topic.sourceState == ConversationTopicSourceState.Missing) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                        verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs),
                    ) {
                        if (pendingDelivery) {
                            JTag(
                                text = labels.pendingDelivery.ifBlank { stringResource(R.string.chat_topics_pending_delivery) },
                                status = Status.Waiting,
                            )
                        }
                        if (todoBadge != null) {
                            val todoClickMod = if (todoBadge.openable && onOpenTodo != null) {
                                Modifier
                                    .clickable(role = Role.Button, onClick = onOpenTodo)
                                    .testTag("topic-todo:${topic.id}")
                            } else {
                                Modifier.testTag("topic-todo:${topic.id}")
                            }
                            JTag(
                                text = todoBadge.label,
                                modifier = todoClickMod,
                                status = todoBadge.status,
                            )
                        }
                        if (canJumpSource) {
                            JTag(
                                text = stringResource(R.string.chat_topics_jump_source),
                                modifier = Modifier
                                    .clickable(role = Role.Button, onClick = onJumpToMessage)
                                    .testTag("topic-source:${topic.id}"),
                            )
                        } else if (topic.sourceItemId.isNotBlank() && topic.sourceState == ConversationTopicSourceState.Missing) {
                            JTag(text = stringResource(R.string.chat_topics_source_missing))
                        }
                    }
                }
            }
            Box {
                JIconButton(
                    icon = PersonaIcons.more,
                    contentDescription = stringResource(R.string.chat_topics_more_actions),
                    onClick = { menuOpen = true },
                    enabled = !mutating,
                    modifier = Modifier.testTag("topic-menu:${topic.id}"),
                )
                val menuActions = buildList {
                    if (canJumpSource) {
                        add(
                            JAction(stringResource(R.string.chat_topics_jump_source), PersonaIcons.conversation) {
                                menuOpen = false
                                onJumpToMessage.invoke()
                            },
                        )
                    }
                    if (todoBadge != null && todoBadge.openable && onOpenTodo != null) {
                        add(
                            JAction(stringResource(R.string.chat_topics_open_todo), PersonaIcons.todo) {
                                menuOpen = false
                                onOpenTodo.invoke()
                            },
                        )
                    }
                    if (topic.status == ConversationTopicStatus.Resolved) {
                        add(
                            JAction(stringResource(R.string.chat_topics_reopen), PersonaIcons.retry) {
                                menuOpen = false
                                onReopen()
                            },
                        )
                    } else {
                        add(
                            JAction(stringResource(R.string.chat_topics_resolve), PersonaIcons.done) {
                                menuOpen = false
                                onRequestResolve()
                            },
                        )
                    }
                    add(
                        JAction(stringResource(R.string.chat_topics_delete), PersonaIcons.delete, destructive = true) {
                            menuOpen = false
                            onRequestDelete()
                        },
                    )
                }
                JMenu(expanded = menuOpen, onDismiss = { menuOpen = false }, actions = menuActions)
            }
        }
    }
}

/** Modal dialogs for adding a missed topic, resolving a topic with an outcome note, or confirming deletion. */
@Composable
fun ConversationTopicsDialogs(
    dialogs: ConversationTopicsDialogState,
    actions: ConversationTopicsActions,
) {
    if (dialogs.adding) {
        AddConversationTopicDialog(
            onDismiss = { dialogs.adding = false },
            onSubmit = { title, resolved, resolution ->
                dialogs.adding = false
                actions.onAdd(title, resolved, resolution)
            },
        )
    }
    dialogs.resolving?.let { topic ->
        ResolveConversationTopicDialog(
            topic = topic,
            onDismiss = { dialogs.resolving = null },
            onConfirm = { resolution ->
                dialogs.resolving = null
                actions.onResolve(topic, resolution)
            },
        )
    }
    dialogs.deleting?.let { topic ->
        JDialog(
            onDismiss = { dialogs.deleting = null },
            title = stringResource(R.string.chat_topics_delete_title),
            text = stringResource(R.string.chat_topics_delete_message),
            confirm = stringResource(R.string.chat_topics_delete) to {
                dialogs.deleting = null
                actions.onDelete(topic)
            },
            destructive = true,
        )
    }
}

@Composable
private fun AddConversationTopicDialog(
    onDismiss: () -> Unit,
    onSubmit: (title: String, resolved: Boolean, resolution: String) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var resolved by remember { mutableStateOf(false) }
    var resolution by remember { mutableStateOf("") }
    val valid = title.trim().isNotEmpty() && (!resolved || resolution.trim().isNotEmpty())
    JDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.chat_topics_add_title),
        confirm = stringResource(R.string.chat_topics_add_submit) to { onSubmit(title, resolved, resolution) },
        confirmEnabled = valid,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.m)) {
                JTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = stringResource(R.string.chat_topics_add_field_title),
                    placeholder = stringResource(R.string.chat_topics_add_field_title_placeholder),
                    singleLine = true,
                    modifier = Modifier.testTag("topics-add-title-input"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
                    JButton(
                        text = stringResource(R.string.chat_topics_needs_action),
                        onClick = { resolved = false },
                        kind = if (!resolved) JButtonKind.Primary else JButtonKind.Secondary,
                        size = JButtonSize.Small,
                    )
                    JButton(
                        text = stringResource(R.string.chat_topics_resolved),
                        onClick = { resolved = true },
                        kind = if (resolved) JButtonKind.Primary else JButtonKind.Secondary,
                        size = JButtonSize.Small,
                    )
                }
                if (resolved) {
                    JTextField(
                        value = resolution,
                        onValueChange = { resolution = it },
                        label = stringResource(R.string.chat_topics_add_field_resolution),
                        placeholder = stringResource(R.string.chat_topics_add_field_resolution_placeholder),
                        singleLine = true,
                        modifier = Modifier.testTag("topics-add-resolution-input"),
                    )
                }
            }
        },
    )
}

@Composable
private fun ResolveConversationTopicDialog(
    topic: ConversationTopic,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val donePreset = stringResource(R.string.chat_topics_resolve_done_preset)
    val wontDoPreset = stringResource(R.string.chat_topics_resolve_wont_do_preset)
    var resolution by remember(topic.id) { mutableStateOf(topic.resolution) }
    JDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.chat_topics_resolve_title),
        text = topic.title,
        confirm = stringResource(R.string.chat_topics_resolve_confirm) to { onConfirm(resolution) },
        confirmEnabled = resolution.trim().isNotEmpty(),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
                    JButton(
                        text = donePreset,
                        onClick = { resolution = donePreset },
                        kind = JButtonKind.Secondary,
                        size = JButtonSize.Small,
                    )
                    JButton(
                        text = wontDoPreset,
                        onClick = { resolution = wontDoPreset },
                        kind = JButtonKind.Secondary,
                        size = JButtonSize.Small,
                    )
                }
                JTextField(
                    value = resolution,
                    onValueChange = { resolution = it },
                    label = stringResource(R.string.chat_topics_add_field_resolution),
                    placeholder = stringResource(R.string.chat_topics_add_field_resolution_placeholder),
                    singleLine = true,
                    modifier = Modifier.testTag("topics-resolve-input"),
                )
            }
        },
    )
}
