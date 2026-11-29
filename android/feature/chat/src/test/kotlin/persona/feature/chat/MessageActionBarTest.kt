package persona.feature.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import persona.core.contracts.Item
import persona.core.contracts.SessionKey
import persona.core.contracts.api.DeliveryState
import persona.core.designsystem.AppStyle
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Tokens
import persona.core.domain.lines.ChatLine
import persona.core.domain.lines.ChatRow
import persona.core.domain.lines.WorkItem

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-w720dp-h1200dp-xhdpi")
class MessageActionBarTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val res get() = context.resources

    private fun rowActions(menu: MessageMenuState?) = ChatRowActions(
        session = SessionKey("mac", "s1"),
        fullText = { it.text.orEmpty() },
        openPath = null,
        photos = null,
        pictures = { emptyList() },
        openImages = { _, _ -> },
        menu = menu,
        retryLineId = null,
        onRetry = {},
    )

    @Test fun replyVisibilityAndActionsFollowStreamingLivePickingAndCapabilities() {
        val forkable = MessageTarget("u#1", "Done", user = false)
        val nonForkable = MessageTarget("line3", "Done", user = false)
        val blank = MessageTarget("u#2", "   ", user = false)

        assertTrue(replyBarVisible(forkable, streaming = false, liveAnswerId = null, picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(replyBarVisible(forkable, streaming = true, liveAnswerId = null, picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(replyBarVisible(forkable, streaming = false, liveAnswerId = "u#1", picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertTrue(replyBarVisible(forkable, streaming = false, liveAnswerId = "other#9", picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(replyBarVisible(blank, streaming = false, liveAnswerId = null, picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(replyBarVisible(forkable, streaming = false, liveAnswerId = null, picking = true, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(replyBarVisible(forkable, streaming = false, liveAnswerId = null, picking = false, selecting = true, inPicture = false, hasMenu = true))
        assertFalse(replyBarVisible(forkable, streaming = false, liveAnswerId = null, picking = false, selecting = false, inPicture = true, hasMenu = true))
        assertFalse(replyBarVisible(forkable, streaming = false, liveAnswerId = null, picking = false, selecting = false, inPicture = false, hasMenu = false))

        assertEquals(listOf(QuickAction.Copy, QuickAction.Quote, QuickAction.Fork, QuickAction.More), replyQuickActions(forkable, canQuote = true, canFork = true))
        assertEquals(listOf(QuickAction.Copy, QuickAction.Quote, QuickAction.More), replyQuickActions(nonForkable, canQuote = true, canFork = true))
        assertEquals(listOf(QuickAction.Copy, QuickAction.Quote, QuickAction.More), replyQuickActions(forkable, canQuote = true, canFork = false))
        assertEquals(listOf(QuickAction.Copy, QuickAction.Fork, QuickAction.More), replyQuickActions(forkable, canQuote = false, canFork = true))
        assertEquals(listOf(QuickAction.Copy, QuickAction.More), replyQuickActions(forkable, canQuote = false, canFork = false))
        assertEquals(emptyList<QuickAction>(), replyQuickActions(blank, canQuote = true, canFork = true))
    }

    @Test fun userBubbleVisibilityAndActionsFollowTranscriptLatestToggleAndReadOnly() {
        val sent = MessageTarget("u#1", "Hello", user = true, editText = "Hello raw")
        val pending = sent.copy(pending = DeliveryState.Sending)
        val blank = sent.copy(text = " ")

        assertTrue(userBubbleCanShowActionBar(sent, menuEnabled = true, streaming = false, picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(userBubbleCanShowActionBar(pending, menuEnabled = true, streaming = false, picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(userBubbleCanShowActionBar(sent, menuEnabled = false, streaming = false, picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(userBubbleCanShowActionBar(sent, menuEnabled = true, streaming = true, picking = false, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(userBubbleCanShowActionBar(sent, menuEnabled = true, streaming = false, picking = true, selecting = false, inPicture = false, hasMenu = true))
        assertFalse(userBubbleCanShowActionBar(sent, menuEnabled = true, streaming = false, picking = false, selecting = true, inPicture = false, hasMenu = true))
        assertFalse(userBubbleCanShowActionBar(sent, menuEnabled = true, streaming = false, picking = false, selecting = false, inPicture = true, hasMenu = true))
        assertFalse(userBubbleCanShowActionBar(sent, menuEnabled = true, streaming = false, picking = false, selecting = false, inPicture = false, hasMenu = false))
        assertFalse(userBubbleCanShowActionBar(blank, menuEnabled = true, streaming = false, picking = false, selecting = false, inPicture = false, hasMenu = true))

        assertTrue(userBubbleActionBarVisible(canShow = true, isLatest = true, expanded = false))
        assertFalse(userBubbleActionBarVisible(canShow = true, isLatest = false, expanded = false))
        assertTrue(userBubbleActionBarVisible(canShow = true, isLatest = false, expanded = true))
        assertFalse(userBubbleActionBarVisible(canShow = false, isLatest = true, expanded = true))

        assertEquals(listOf(QuickAction.Copy, QuickAction.Quote, QuickAction.Edit, QuickAction.More), userQuickActions(sent, canQuote = true, canEdit = true))
        assertEquals(listOf(QuickAction.Copy, QuickAction.More), userQuickActions(sent, canQuote = false, canEdit = false))
        assertEquals(emptyList<QuickAction>(), userQuickActions(pending, canQuote = true, canEdit = true))

        val state = MessageMenuState()
        assertNull(state.expandedUserBubbleId)
        state.toggleUserBubbleActions("u#1")
        assertEquals("u#1", state.expandedUserBubbleId)
        state.toggleUserBubbleActions("u#2")
        assertEquals("u#2", state.expandedUserBubbleId)
        state.toggleUserBubbleActions("u#2")
        assertNull(state.expandedUserBubbleId)
    }

    @Test fun finishedReplyShowsActionsBesideUsageAndDispatchesAllActions() {
        var quoted: MessageTarget? = null
        var forkedId: String? = null
        val menu = MessageMenuState().apply {
            quote = { quoted = it }
            fork = { forkedId = it }
        }
        val answer = Item("u#1", role = "assistant", kind = "text", text = "Build succeeded.", ts = "2026-11-29T05:30:00Z")
        val line = ChatLine.Row(ChatRow("reply", answer.asLineItem()))
        val usage = ReplyUsageView("1.2k tokens", listOf("1,200 tokens"), "本轮明细")

        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true, style = AppStyle.Glass) {
                val ctx = LocalContext.current
                val loader = remember { ImageLoader.Builder(ctx).build() }
                CompositionLocalProvider(
                    LocalChatRowActions provides rowActions(menu),
                    LocalReplyUsage provides mapOf(answer.id to usage),
                ) {
                    ChatLineContent(
                        line = line,
                        session = SessionKey("mac", "s1"),
                        loader = loader,
                        recordedDuration = null,
                        onToggle = {},
                        onFold = {},
                        folding = emptySet(),
                        foldErrors = emptyMap(),
                        onFullText = {},
                    )
                }
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("reply-action-bar-u#1").assertIsDisplayed()
        val copyNode = rule.onNodeWithTag("reply-action-u#1-copy")
        copyNode.assertIsDisplayed()
        copyNode.assertContentDescriptionEquals(res.getString(R.string.chat_menu_copy))
        rule.onNodeWithTag("reply-action-u#1-quote").assertIsDisplayed()
        rule.onNodeWithTag("reply-action-u#1-fork").assertIsDisplayed()
        rule.onNodeWithTag("reply-action-u#1-more").assertIsDisplayed()
        rule.onNodeWithText("1.2k tokens").assertIsDisplayed()

        // Copy switches icon to checkmark (Copied) for 1.5s then restores Copy.
        rule.mainClock.autoAdvance = false
        copyNode.performClick()
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("Build succeeded.", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        copyNode.assertContentDescriptionEquals(res.getString(R.string.chat_menu_copied))
        rule.mainClock.advanceTimeBy(COPY_FEEDBACK_MILLIS + 100L)
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        copyNode.assertContentDescriptionEquals(res.getString(R.string.chat_menu_copy))
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        // Quote, Fork, and More dispatch to MessageMenuState.
        rule.onNodeWithTag("reply-action-u#1-quote").performClick()
        rule.waitForIdle()
        assertEquals("u#1", quoted?.id)

        rule.onNodeWithTag("reply-action-u#1-fork").performClick()
        rule.waitForIdle()
        assertEquals("u#1", forkedId)

        rule.onNodeWithTag("reply-action-u#1-more").performClick()
        rule.waitForIdle()
        assertEquals("u#1", menu.target?.id)

        // Usage label stays tappable on the same row.
        rule.onNodeWithText("1.2k tokens").performClick()
        rule.mainClock.advanceTimeBy(500L)
        rule.waitForIdle()
        rule.onNode(isDialog()).assertExists()
        rule.onNodeWithText("1,200 tokens").assertIsDisplayed()
    }

    @Test fun replyActionBarHidesWhileStreamingLiveOnNarrationReadOnlyAndPicking() {
        val menu = MessageMenuState().apply {
            quote = {}
            fork = {}
        }
        var streaming by mutableStateOf(true)
        var liveAnswerId by mutableStateOf<String?>(null)
        val replyItem = Item("u#1", role = "assistant", kind = "text", text = "Working output", ts = "2026-11-29T05:30:00Z")
        val replyLine = ChatLine.Row(ChatRow("reply", replyItem.asLineItem()))
        val nonForkItem = Item("line3", role = "assistant", kind = "text", text = "No uuid reply")
        val nonForkLine = ChatLine.Row(ChatRow("reply", nonForkItem.asLineItem()))
        val narrationItem = Item("u#2", role = "assistant", kind = "text", text = "Intermediate step narration")
        val narrationLine = ChatLine.Step("w-1", WorkItem.Narration(narrationItem.asLineItem()), first = true)

        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true, style = AppStyle.Glass) {
                val ctx = LocalContext.current
                val loader = remember { ImageLoader.Builder(ctx).build() }
                CompositionLocalProvider(
                    LocalChatRowActions provides rowActions(menu),
                    LocalLiveAnswerId provides liveAnswerId,
                ) {
                    Column {
                        ChatLineContent(
                            line = replyLine,
                            session = SessionKey("mac", "s1"),
                            loader = loader,
                            recordedDuration = null,
                            onToggle = {},
                            onFold = {},
                            folding = emptySet(),
                            foldErrors = emptyMap(),
                            onFullText = {},
                            textUpdates = if (streaming) mapOf("u#1" to ChatTextUpdate("Working output", streaming = true)) else emptyMap(),
                        )
                        ChatLineContent(
                            line = nonForkLine,
                            session = SessionKey("mac", "s1"),
                            loader = loader,
                            recordedDuration = null,
                            onToggle = {},
                            onFold = {},
                            folding = emptySet(),
                            foldErrors = emptyMap(),
                            onFullText = {},
                        )
                        ChatLineContent(
                            line = narrationLine,
                            session = SessionKey("mac", "s1"),
                            loader = loader,
                            recordedDuration = null,
                            onToggle = {},
                            onFold = {},
                            folding = emptySet(),
                            foldErrors = emptyMap(),
                            onFullText = {},
                        )
                    }
                }
            }
        }
        rule.waitForIdle()

        // Hidden while streaming.
        rule.onNodeWithTag("reply-action-bar-u#1").assertDoesNotExist()
        // Narration never gets an action bar.
        rule.onNodeWithTag("reply-action-bar-u#2").assertDoesNotExist()
        // Non-forkable reply hides Fork, keeps Copy/Quote/More.
        rule.onNodeWithTag("reply-action-bar-line3").assertIsDisplayed()
        rule.onNodeWithTag("reply-action-line3-fork").assertDoesNotExist()
        rule.onNodeWithTag("reply-action-line3-quote").assertIsDisplayed()

        // Stopped streaming, but turn is still live -> still hidden.
        rule.runOnUiThread {
            streaming = false
            liveAnswerId = "u#1"
        }
        rule.waitForIdle()
        rule.onNodeWithTag("reply-action-bar-u#1").assertDoesNotExist()

        // Turn settled -> bar appears with Fork.
        rule.runOnUiThread { liveAnswerId = null }
        rule.waitForIdle()
        rule.onNodeWithTag("reply-action-bar-u#1").assertIsDisplayed()
        rule.onNodeWithTag("reply-action-u#1-fork").assertIsDisplayed()

        // Read-only session hides Quote and Fork when unavailable.
        rule.runOnUiThread {
            menu.quote = null
            menu.fork = null
        }
        rule.waitForIdle()
        rule.onNodeWithTag("reply-action-u#1-copy").assertIsDisplayed()
        rule.onNodeWithTag("reply-action-u#1-more").assertIsDisplayed()
        rule.onNodeWithTag("reply-action-u#1-quote").assertDoesNotExist()
        rule.onNodeWithTag("reply-action-u#1-fork").assertDoesNotExist()

        // Multi-select forwarding hides reply action bars.
        rule.runOnUiThread {
            menu.forwardPick.open(MessageTarget("u#1", "Working output", user = false))
            menu.forwardPick.start()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("reply-action-bar-u#1").assertDoesNotExist()
        rule.onNodeWithTag("reply-action-bar-line3").assertDoesNotExist()
    }

    @Test fun latestUserBubblePinsActionsAndHistoricalBubbleTogglesWithoutBreakingLongPressOrLinks() {
        var quoted: MessageTarget? = null
        var edited: String? = null
        val openedUrls = mutableListOf<String>()
        val menu = MessageMenuState().apply {
            quote = { quoted = it }
            edit = { edited = it }
        }
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) { openedUrls += uri }
        }
        val oldItem = Item("old#1", role = "user", kind = "text", text = "Earlier question", ts = "2026-11-29T05:10:00Z")
        val secondOld = Item("old#2", role = "user", kind = "text", text = "Second earlier question", ts = "2026-11-29T05:15:00Z")
        val linkItem = Item("link#3", role = "user", kind = "text", text = "https://example.com/docs", ts = "2026-11-29T05:20:00Z")
        val latestItem = Item("new#4", role = "user", kind = "text", text = "Latest sent question", ts = "2026-11-29T05:25:00Z")

        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true, style = AppStyle.Glass) {
                CompositionLocalProvider(
                    LocalChatRowActions provides rowActions(menu),
                    LocalUriHandler provides uriHandler,
                ) {
                    Column(Modifier.width(360.dp).padding(Tokens.Space.m), verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
                        MergedUserBubble(listOf(oldItem), isLatest = false)
                        MergedUserBubble(listOf(secondOld), isLatest = false)
                        MergedUserBubble(listOf(linkItem), isLatest = false)
                        MergedUserBubble(listOf(latestItem), isLatest = true)
                        UserBubble("Queued outbox message", id = "outbox-1", pending = DeliveryState.Queued)
                    }
                }
            }
        }
        rule.waitForIdle()

        // Latest sent user bubble pins Copy / Quote / Edit / More; historical and outbox bubbles stay clean.
        rule.onNodeWithTag("user-action-bar-new#4").assertIsDisplayed()
        rule.onNodeWithTag("user-action-new#4-copy").assertIsDisplayed()
        rule.onNodeWithTag("user-action-new#4-quote").assertIsDisplayed()
        rule.onNodeWithTag("user-action-new#4-edit").assertIsDisplayed()
        rule.onNodeWithTag("user-action-new#4-more").assertIsDisplayed()
        rule.onNodeWithTag("user-action-bar-old#1").assertDoesNotExist()
        rule.onNodeWithTag("user-action-bar-old#2").assertDoesNotExist()
        rule.onNodeWithTag("user-action-bar-link#3").assertDoesNotExist()
        rule.onNodeWithTag("user-action-bar-outbox-1").assertDoesNotExist()

        // Latest bubble actions dispatch properly + copy feedback resets after 1.5s.
        val latestCopy = rule.onNodeWithTag("user-action-new#4-copy")
        rule.mainClock.autoAdvance = false
        latestCopy.performClick()
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("Latest sent question", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        latestCopy.assertContentDescriptionEquals(res.getString(R.string.chat_menu_copied))
        rule.mainClock.advanceTimeBy(COPY_FEEDBACK_MILLIS + 100L)
        Snapshot.sendApplyNotifications()
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        latestCopy.assertContentDescriptionEquals(res.getString(R.string.chat_menu_copy))
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()

        rule.onNodeWithTag("user-action-new#4-quote").performClick()
        rule.waitForIdle()
        assertEquals("new#4", quoted?.id)

        rule.onNodeWithTag("user-action-new#4-edit").performClick()
        rule.waitForIdle()
        assertEquals("Latest sent question", edited)

        rule.onNodeWithTag("user-action-new#4-more").performClick()
        rule.waitForIdle()
        assertEquals("new#4", menu.target?.id)
        rule.runOnUiThread { menu.close() }
        rule.waitForIdle()

        // Tap historical bubble toggles its action bar open, switching to another closes the first, tapping again closes.
        rule.onNodeWithText("Earlier question", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("user-action-bar-old#1").assertIsDisplayed()

        rule.onNodeWithText("Second earlier question", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("user-action-bar-old#1").assertDoesNotExist()
        rule.onNodeWithTag("user-action-bar-old#2").assertIsDisplayed()

        rule.onNodeWithText("Second earlier question", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("user-action-bar-old#2").assertDoesNotExist()

        // Long press on historical bubble still opens MessageMenu and does not toggle the bar.
        rule.onNodeWithText("Earlier question", useUnmergedTree = true).performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals("old#1", menu.target?.id)
        rule.onNodeWithTag("user-action-bar-old#1").assertDoesNotExist()
        rule.runOnUiThread { menu.close() }
        rule.waitForIdle()

        // Tapping a link in a historical bubble opens the link without toggling the action bar.
        rule.onNodeWithText("https://example.com/docs", useUnmergedTree = true).performTouchInput { click(Offset(24f, centerY)) }
        rule.waitForIdle()
        assertEquals(listOf("https://example.com/docs"), openedUrls)
        rule.onNodeWithTag("user-action-bar-link#3").assertDoesNotExist()

        // Outbox bubble never reveals an action bar on tap.
        rule.onNodeWithText("Queued outbox message", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("user-action-bar-outbox-1").assertDoesNotExist()

        // Read-only hides Quote and Edit on user bubbles, keeping Copy and More.
        rule.runOnUiThread {
            menu.quote = null
            menu.edit = null
        }
        rule.waitForIdle()
        rule.onNodeWithTag("user-action-new#4-copy").assertIsDisplayed()
        rule.onNodeWithTag("user-action-new#4-more").assertIsDisplayed()
        rule.onNodeWithTag("user-action-new#4-quote").assertDoesNotExist()
        rule.onNodeWithTag("user-action-new#4-edit").assertDoesNotExist()

        // Multi-select forwarding hides user bubble action bars.
        rule.runOnUiThread {
            menu.forwardPick.open(MessageTarget("new#4", "Latest sent question", user = true))
            menu.forwardPick.start()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("user-action-bar-new#4").assertDoesNotExist()
    }

    @Test fun actionBarsFitNarrowAndWideWidthsAcrossAllStylesAndThemes() {
        val menu = MessageMenuState().apply {
            quote = {}
            edit = {}
            fork = {}
        }
        val userItem = Item("u#1", role = "user", kind = "text", text = "Check layout on Fold cover and inner screens", ts = "2026-11-29T05:30:00Z")
        val replyItem = Item("a#1", role = "assistant", kind = "text", text = "All checks passed.", ts = "2026-11-29T05:31:00Z")
        val replyLine = ChatLine.Row(ChatRow("reply", replyItem.asLineItem()))
        val usage = ReplyUsageView("价值 $0.12", listOf("本轮明细"), "本轮明细")

        var style by mutableStateOf(AppStyle.Glass)
        var dark by mutableStateOf(false)
        var containerWidth by mutableStateOf(320.dp)

        rule.setContent {
            PersonaTheme(darkTheme = dark, reduceMotion = true, style = style) {
                val ctx = LocalContext.current
                val loader = remember { ImageLoader.Builder(ctx).build() }
                CompositionLocalProvider(
                    LocalChatRowActions provides rowActions(menu),
                    LocalReplyUsage provides mapOf(replyItem.id to usage),
                ) {
                    Column(
                        Modifier
                            .width(containerWidth)
                            .background(PersonaTheme.palette.background)
                            .padding(Tokens.Space.l),
                        verticalArrangement = Arrangement.spacedBy(Tokens.Space.m),
                    ) {
                        MergedUserBubble(listOf(userItem), isLatest = true)
                        ChatLineContent(
                            line = replyLine,
                            session = SessionKey("mac", "s1"),
                            loader = loader,
                            recordedDuration = null,
                            onToggle = {},
                            onFold = {},
                            folding = emptySet(),
                            foldErrors = emptyMap(),
                            onFullText = {},
                        )
                    }
                }
            }
        }

        for (w in listOf(320.dp, 680.dp)) {
            for (s in AppStyle.entries) {
                for (d in listOf(false, true)) {
                    rule.runOnUiThread {
                        containerWidth = w
                        style = s
                        dark = d
                    }
                    rule.waitForIdle()
                    val moreBounds = rule.onNodeWithTag("reply-action-a#1-more").getUnclippedBoundsInRoot()
                    val usageBounds = rule.onNodeWithText(usage.label).getUnclippedBoundsInRoot()
                    assertTrue(
                        "$s dark=$d width=$w: actions $moreBounds overlap usage $usageBounds",
                        moreBounds.right <= usageBounds.left,
                    )
                    assertTrue(
                        "$s dark=$d width=$w: usage $usageBounds collapsed",
                        usageBounds.right > usageBounds.left,
                    )
                    rule.onNodeWithTag("user-action-bar-u#1").assertIsDisplayed()
                }
            }
        }
    }

    @Test fun quickActionButtonsMeetMinimumTouchTargetAndAcceptEdgeTapsAcrossStyles() {
        var quotes = 0
        var edits = 0
        var forks = 0
        val menu = MessageMenuState().apply {
            quote = { quotes++ }
            edit = { edits++ }
            fork = { forks++ }
        }
        val replyItem = Item("a#1", role = "assistant", kind = "text", text = "Completed reply", ts = "2026-11-29T05:31:00Z")
        val replyTarget = MessageTarget("a#1", "Completed reply", user = false)
        val userTarget = MessageTarget("u#1", "Sent prompt", user = true, editText = "Sent prompt")
        val usage = ReplyUsageView("价值 $0.12", listOf("本轮明细"), "本轮明细")
        var style by mutableStateOf(AppStyle.Glass)

        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true, style = style) {
                CompositionLocalProvider(LocalChatRowActions provides rowActions(menu)) {
                    Box(Modifier.testTag("touch-stage").padding(Tokens.Space.xl)) {
                        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.xl)) {
                            ReplyActionFooter(replyItem, replyTarget, streaming = false, usage = usage)
                            UserBubbleActionBar(userTarget, menu)
                        }
                    }
                }
            }
        }

        val minTouchPx = with(rule.density) { Tokens.MinTouch.android.toPx() }
        val compactHeightPx = with(rule.density) { Tokens.Space.Standard.xxl.toPx() }
        val replyTags = listOf("reply-action-a#1-copy", "reply-action-a#1-quote", "reply-action-a#1-fork", "reply-action-a#1-more")
        val userTags = listOf("user-action-u#1-copy", "user-action-u#1-quote", "user-action-u#1-edit", "user-action-u#1-more")
        val stageNode = rule.onNodeWithTag("touch-stage")

        for (s in AppStyle.entries) {
            rule.runOnUiThread {
                style = s
                quotes = 0
                edits = 0
                forks = 0
                menu.close()
            }
            rule.waitForIdle()

            for (tag in replyTags + userTags) {
                val node = rule.onNodeWithTag(tag).fetchSemanticsNode()
                val visual = node.boundsInRoot
                val touch = node.touchBoundsInRoot
                assertEquals("$s $tag compact visual height", compactHeightPx, visual.height, 0.5f)
                assertTrue("$s $tag touch width ${touch.width} < $minTouchPx", touch.width >= minTouchPx - 0.5f)
                assertTrue("$s $tag touch height ${touch.height} < $minTouchPx", touch.height >= minTouchPx - 0.5f)
            }

            // Real taps in the 48dp ring around a middle reply button (above, below, left outer edge, right outer edge)
            // must all hit Quote and never miss or hit adjacent Copy/Fork.
            val stageBounds = stageNode.fetchSemanticsNode().boundsInRoot
            val replyQuoteVisual = rule.onNodeWithTag("reply-action-a#1-quote").fetchSemanticsNode().boundsInRoot
            val verticalEdge = with(rule.density) { 6.dp.toPx() }
            val horizontalEdge = with(rule.density) { 20.dp.toPx() }
            val replyEdgePoints = listOf(
                Offset(replyQuoteVisual.center.x, replyQuoteVisual.top - verticalEdge),
                Offset(replyQuoteVisual.center.x, replyQuoteVisual.bottom + verticalEdge),
                Offset(replyQuoteVisual.center.x - horizontalEdge, replyQuoteVisual.center.y),
                Offset(replyQuoteVisual.center.x + horizontalEdge, replyQuoteVisual.center.y),
            )
            for ((index, point) in replyEdgePoints.withIndex()) {
                stageNode.performTouchInput { click(Offset(point.x - stageBounds.left, point.y - stageBounds.top)) }
                rule.waitForIdle()
                assertEquals("$s reply Quote edge tap #$index", index + 1, quotes)
                assertEquals("$s reply Quote edge tap #$index must not hit Fork", 0, forks)
            }

            // Same 48dp ring check on UserBubbleActionBar's Edit button (above, below, left, right edges).
            val userEditVisual = rule.onNodeWithTag("user-action-u#1-edit").fetchSemanticsNode().boundsInRoot
            val userEdgePoints = listOf(
                Offset(userEditVisual.center.x, userEditVisual.top - verticalEdge),
                Offset(userEditVisual.center.x, userEditVisual.bottom + verticalEdge),
                Offset(userEditVisual.center.x - horizontalEdge, userEditVisual.center.y),
                Offset(userEditVisual.center.x + horizontalEdge, userEditVisual.center.y),
            )
            for ((index, point) in userEdgePoints.withIndex()) {
                stageNode.performTouchInput { click(Offset(point.x - stageBounds.left, point.y - stageBounds.top)) }
                rule.waitForIdle()
                assertEquals("$s user Edit edge tap #$index", index + 1, edits)
                assertNull("$s user Edit edge tap #$index must not hit More", menu.target)
            }
        }
    }
}
