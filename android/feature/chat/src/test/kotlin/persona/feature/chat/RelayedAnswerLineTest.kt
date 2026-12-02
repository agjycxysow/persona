package persona.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import persona.core.contracts.FeedItem
import persona.core.contracts.FeedResponse
import persona.core.contracts.ServerEvent
import persona.core.contracts.TaskPlan
import persona.core.contracts.Todo
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.TasksApi
import persona.core.designsystem.AppStyle
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Tokens
import persona.core.domain.tasks.AssistantExtra
import persona.core.domain.tasks.TasksStore

/**
 * Hub-relayed answers (`kind == "routed"`, `body.relay == "answer"`, #19825) render as a compact single-line
 * expandable capsule matching `AnsweredLine` across Glass, Brief, and Board, while user-typed routed messages keep
 * their right-aligned user bubble and Persona-sent routed messages keep `RoutedExchange` / `SentLine`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w400dp-h900dp-xhdpi")
class RelayedAnswerLineTest {
    @get:Rule val rule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    @After fun close() = scope.cancel()

    private val now = Instant.parse("2026-11-21T12:00:00Z")
    private val taskTitle = "Upgrade relay capsule"

    private class Api(private val title: String) : TasksApi {
        override suspend fun todos() = listOf(Todo("task1", title = title, createdAt = "2026-11-21T11:00:00Z", origin = "main"))
        override suspend fun feed(conversation: String, since: String?) = FeedResponse(emptyList())
        override suspend fun startPlan(id: String, remember: Boolean): TaskPlan = error("unused")
        override suspend fun dismissPlan(id: String): TaskPlan = error("unused")
        override suspend fun retryTask(todoId: String): Todo = error("unused")
        override suspend fun removeTask(todoId: String) = Unit
        override suspend fun route(conversation: String, todoId: String, text: String): FeedItem = error("unused")
        override suspend fun today(conversation: String): FeedItem = error("unused")
        override suspend fun mainConversation(): String? = "main"
        override suspend fun inboxReply(itemId: String, text: String, card: String?) = Unit
    }

    private class Connection : HubConnection {
        override val state = MutableStateFlow(ConnectionState.WaitingForNetwork)
        override val events = MutableSharedFlow<ServerEvent>()
        override fun reconnect() = Unit
        override fun send(message: JsonObject) = true
    }

    private fun host(): AssistantTaskHost {
        val store = TasksStore(Api(taskTitle), Connection(), scope)
        store.reloadTodos()
        return AssistantTaskHost(store, "main", emptyList(), { it }, {}, { throw it }, {})
    }

    private fun routed(id: String, vararg fields: Pair<String, String>) = FeedItem(
        id = id,
        conversation = "main",
        at = now.toString(),
        kind = "routed",
        ref = "task1",
        body = buildJsonObject { fields.forEach { (k, v) -> put(k, JsonPrimitive(v)) } },
    )

    private var style by mutableStateOf(AppStyle.Glass)
    private var dark by mutableStateOf(false)
    private var activeItem by mutableStateOf<FeedItem?>(null)

    private fun setLook(style: AppStyle, dark: Boolean) {
        this.style = style
        this.dark = dark
        Snapshot.sendApplyNotifications()
        rule.waitForIdle()
    }

    private fun setItem(item: FeedItem) {
        activeItem = item
        Snapshot.sendApplyNotifications()
        rule.waitForIdle()
    }

    @Test fun structuredRelayedAnswerExpandsFoldsAndOpensTaskAcrossGlassAndNonGlass() {
        val host = host()
        val fullText = "The user chose this option:\nPlan A (Server + Web first)\n(what it leads to: mobile follow-up)\n\nGo on with it."
        val item = routed("r-structured", "relay" to "answer", "answer" to "Plan A (Server + Web first)", "text" to fullText)
        activeItem = item

        rule.setContent {
            PersonaTheme(style = style, darkTheme = dark, reduceMotion = true) {
                CompositionLocalProvider(LocalRippleConfiguration provides null) {
                    Column(Modifier.testTag("host").width(380.dp).background(PersonaTheme.palette.background)) {
                        activeItem?.let { AssistantExtraLine(AssistantExtra.Feed(it), host) }
                    }
                }
            }
        }

        for (appStyle in listOf(AppStyle.Glass, AppStyle.Brief, AppStyle.Board)) {
            host.sheet.value = null
            setLook(appStyle, dark = false)

            val capsule = rule.onNodeWithTag("relayed-answer-line", useUnmergedTree = true).assertIsDisplayed()
            val containerBounds = rule.onNodeWithTag("host").getUnclippedBoundsInRoot()
            val capsuleBounds = capsule.getUnclippedBoundsInRoot()
            assertTrue("$appStyle capsule should stay left-aligned", capsuleBounds.left <= containerBounds.left + 1.dp)

            rule.onNodeWithTag("exchange-user-routed").assertDoesNotExist()
            rule.onNodeWithTag("routed-owner").assertDoesNotExist()
            rule.onNodeWithTag("exchange-routed").assertDoesNotExist()
            rule.onNodeWithTag("sent-line").assertDoesNotExist()

            rule.onNodeWithText(taskTitle).assertIsDisplayed()
            rule.onNodeWithText("· Plan A (Server + Web first)").assertIsDisplayed()
            rule.onNodeWithTag("answered-detail").assertDoesNotExist()

            // Tapping task title opens the task without expanding the capsule.
            rule.onNodeWithText(taskTitle).performClick()
            rule.runOnIdle { assertEquals(TaskSheet.Task("task1"), host.sheet.value) }
            rule.onNodeWithTag("answered-detail").assertDoesNotExist()

            // Tapping summary expands full relayed text; tapping again folds it back.
            rule.onNodeWithText("· Plan A (Server + Web first)", useUnmergedTree = true).performClick()
            rule.onNodeWithTag("answered-detail").assertIsDisplayed()
            rule.onNodeWithText(fullText).assertIsDisplayed()

            rule.onNodeWithText("· Plan A (Server + Web first)", useUnmergedTree = true).performClick()
            rule.onNodeWithTag("answered-detail").assertDoesNotExist()
        }
    }

    @Test fun historicalRelayedAnswersFallbackAcrossZhEnJaAndDisableExpansionWhenEmpty() {
        val host = host()
        val samples = listOf(
            Triple("hist-zh", "用户选了推荐的做法：\n先灰度 10%\n\n照这个接着做。", "· 先灰度 10%"),
            Triple("hist-en", "The user chose this option:\nShip Server + Web\n(what it leads to: fast review)\n\nGo on with it.", "· Ship Server + Web"),
            Triple("hist-ja", "ユーザーはこの選択肢を選びました：\n案Aで進める\n（結果：コンパクト表示）\n\nこのとおり進めてください。", "· 案Aで進める"),
        )
        activeItem = routed(samples.first().first, "relay" to "answer", "text" to samples.first().second)

        rule.setContent {
            PersonaTheme(style = style, darkTheme = dark, reduceMotion = true) {
                CompositionLocalProvider(LocalRippleConfiguration provides null) {
                    Column(Modifier.width(380.dp).background(PersonaTheme.palette.background)) {
                        activeItem?.let { AssistantExtraLine(AssistantExtra.Feed(it), host) }
                    }
                }
            }
        }
        setLook(AppStyle.Glass, dark = false)

        for ((id, text, summaryLabel) in samples) {
            setItem(routed(id, "relay" to "answer", "text" to text))
            rule.onNodeWithTag("relayed-answer-line").assertIsDisplayed()
            rule.onNodeWithText(summaryLabel).assertIsDisplayed()
            rule.onNodeWithTag("answered-detail").assertDoesNotExist()

            rule.onNodeWithText(summaryLabel, useUnmergedTree = true).performClick()
            rule.onNodeWithTag("answered-detail").assertIsDisplayed()
            rule.onNodeWithText(text).assertIsDisplayed()

            rule.onNodeWithText(summaryLabel, useUnmergedTree = true).performClick()
            rule.onNodeWithTag("answered-detail").assertDoesNotExist()
        }

        // Historical relay with no answer and no text displays fallback label and cannot expand.
        setItem(routed("hist-empty", "relay" to "answer"))
        rule.onNodeWithTag("relayed-answer-line").assertIsDisplayed()
        rule.onNodeWithText("· Answered").assertIsDisplayed()
        rule.onNodeWithText("· Answered", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("answered-detail").assertDoesNotExist()
    }

    @Test fun userTypedAndAssistantRoutedMessagesKeepTheirExistingRenderersAcrossStyles() {
        val host = host()
        val directUser = routed("u-direct", "text" to "Check timeout retries too")
        val byAssistant = routed("a-sent", "from" to "assistant", "text" to "Add unit tests\nCover edge cases")

        rule.setContent {
            PersonaTheme(style = style, darkTheme = dark, reduceMotion = true) {
                CompositionLocalProvider(LocalRippleConfiguration provides null) {
                    Column(
                        Modifier.width(380.dp).background(PersonaTheme.palette.background),
                        verticalArrangement = Arrangement.spacedBy(Tokens.Space.m),
                    ) {
                        AssistantExtraLine(AssistantExtra.Feed(directUser), host)
                        AssistantExtraLine(AssistantExtra.Feed(byAssistant), host)
                    }
                }
            }
        }

        // Glass: UserRoutedExchange + RoutedExchange
        setLook(AppStyle.Glass, dark = false)
        rule.onAllNodesWithTag("relayed-answer-line", useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithTag("exchange-user-routed").assertIsDisplayed()
        rule.onNodeWithTag("exchange-routed").assertIsDisplayed()
        rule.onNodeWithText("Check timeout retries too").assertIsDisplayed()

        // Brief (non-glass): right-aligned routed-owner + SentLine
        setLook(AppStyle.Brief, dark = false)
        rule.onAllNodesWithTag("relayed-answer-line", useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithTag("routed-owner").assertIsDisplayed()
        rule.onNodeWithTag("sent-line").assertIsDisplayed()
        rule.onNodeWithText("To “$taskTitle”").assertIsDisplayed()
        rule.onNodeWithText("Check timeout retries too").assertIsDisplayed()

        // Board (non-glass, dark): right-aligned routed-owner + SentLine
        setLook(AppStyle.Board, dark = true)
        rule.onAllNodesWithTag("relayed-answer-line", useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithTag("routed-owner").assertIsDisplayed()
        rule.onNodeWithTag("sent-line").assertIsDisplayed()
    }
}
