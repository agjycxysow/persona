package persona.core.domain.lines

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.Botmux
import persona.core.contracts.ImagePayload
import persona.core.contracts.Injected
import persona.core.contracts.Interaction
import persona.core.contracts.Item
import persona.core.contracts.MessageSource
import persona.core.contracts.Session
import persona.core.contracts.SessionCompaction
import persona.core.contracts.SessionKey
import persona.core.contracts.generated.AgentPhase
import persona.core.contracts.generated.AgentView
import persona.core.contracts.generated.ReasonHostUnknown
import persona.core.contracts.generated.ReasonSeen

class EmptyResponseTest {
    private fun user(
        seq: Int,
        text: String,
        queued: Boolean? = null,
        from: String? = null,
        source: MessageSource? = null,
    ) = LineItem(
        Item(
            id = "u$seq#0",
            seq = seq,
            role = "user",
            kind = "text",
            text = text,
            queued = queued,
            from = from,
            source = source,
        ),
    )

    private fun reply(seq: Int, text: String) = LineItem(
        Item(id = "a$seq#0", seq = seq, role = "assistant", kind = "text", text = text),
    )

    private fun thinking(seq: Int, text: String = "Thinking...") = LineItem(
        Item(id = "t$seq#0", seq = seq, role = "assistant", kind = "thinking", text = text),
    )

    private fun toolUse(
        seq: Int,
        callId: String,
        toolName: String = "Read",
        input: kotlinx.serialization.json.JsonObject? = null,
        botmux: Botmux? = null,
    ) = LineItem(
        Item(
            id = "tu$seq#0",
            seq = seq,
            role = "assistant",
            kind = "tool_use",
            toolUseId = callId,
            toolName = toolName,
            toolInput = input,
            botmux = botmux,
        ),
    )

    private fun toolResult(seq: Int, callId: String, text: String = "ok", isError: Boolean = false) = LineItem(
        Item(
            id = "tr$seq#0",
            seq = seq,
            role = "user",
            kind = "tool_result",
            toolUseId = callId,
            text = text,
            isError = isError,
        ),
    )

    private fun notice(seq: Int, text: String) = LineItem(
        Item(id = "n$seq#0", seq = seq, role = "system", kind = "notice", text = text),
    )

    private fun emptyIds(items: List<LineItem>, options: LineOptions = LineOptions()): List<String> =
        chatLines(items, options).lines.filterIsInstance<ChatLine.EmptyResponse>().map { it.id }

    @Test fun classifiesSettledUnansweredAndWhitespaceTurnsWithoutAffectingValidReplies() {
        val first = user(1, "Check this")
        val thought = thinking(2, "Considering it")
        val blank = reply(3, " \n\t")

        // Blank / unanswered turns emit EmptyResponse with stable id and original user item.
        val settled = chatLines(listOf(first, thought, blank)).lines
        val fallback = settled.filterIsInstance<ChatLine.EmptyResponse>().single()
        assertEquals("empty-u1#0", fallback.id)
        assertEquals(first, fallback.user)
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(first)))

        // Live, answered, API error, queued, non-user, and interrupted turns do not emit EmptyResponse.
        assertTrue(emptyIds(listOf(first, thought, blank), LineOptions(live = true)).isEmpty())
        assertTrue(emptyIds(listOf(first, thought, reply(3, "An answer"))).isEmpty())
        assertTrue(emptyIds(listOf(first, thought, reply(3, "API Error: 503 Unavailable"))).isEmpty())
        assertTrue(emptyIds(listOf(thought, blank)).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "Queued", queued = true), blank)).isEmpty())
        assertTrue(emptyIds(listOf(first, thought, blank, notice(4, "Interrupted"))).isEmpty())
        assertTrue(emptyIds(listOf(first, thought, blank, notice(4, "已中断"))).isEmpty())
        assertTrue(emptyIds(listOf(first, thought, blank, notice(4, "中断しました"))).isEmpty())
    }

    @Test fun omitsEmptyResponseForNonOwnMessagesAssistantImagesBotmuxAndSilentSupervision() {
        // Non-own messages (peer, source, cross-session, injected) are never marked empty.
        assertTrue(emptyIds(listOf(user(1, "Peer note", from = "worker-1"))).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "Patrol run", source = MessageSource("patrol", title = "Daily")))).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "<cross-session-message from=\"other\">hi</cross-session-message>"))).isEmpty())
        val injectedItem = LineItem(
            Item(
                id = "inj1#0",
                seq = 1,
                role = "user",
                kind = "text",
                text = "Check task",
                injected = Injected("supervise", "supervise", "Task", line = "Checking task"),
            ),
        )
        assertTrue(emptyIds(listOf(injectedItem)).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "🔔 任务「Deploy」做完了\n这是 Persona 的任务通知"))).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "/loop 5m check CI"))).isEmpty())
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(user(1, "/loop/notes.md"))))

        // Assistant image output counts as a valid response.
        val assistantImage = LineItem(
            Item(id = "img2#0", seq = 2, role = "assistant", kind = "image", image = ImagePayload("image/png", "AA==")),
        )
        assertTrue(emptyIds(listOf(user(1, "Draw a chart"), assistantImage)).isEmpty())

        // Botmux reply sent to Lark counts as a valid response.
        val botmuxReply = toolUse(2, "bm1", "Bash", botmux = Botmux("reply", "Done", attachments = 1))
        assertTrue(emptyIds(listOf(user(1, "Send to Lark"), botmuxReply, toolResult(3, "bm1"))).isEmpty())

        // Silent supervision finish (both pending and completed receipt) counts as intentionally silent.
        val silentFinish = toolUse(
            2,
            "sf1",
            "mcp__persona__supervision_finish",
            buildJsonObject { put("visibility", "silent") },
        )
        val silentReceipt = toolResult(3, "sf1", """{"visibility":"silent"}""")
        assertTrue(emptyIds(listOf(user(1, "Check this"), silentFinish, reply(4, "\n"))).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "Check this"), silentFinish, silentReceipt, reply(4, "\n"))).isEmpty())
    }

    @Test fun omitsEmptyResponseForCompactAndNoticeAnsweredLocalSlashCommands() {
        val compactWithArgs = user(1, "/compact Write every compaction summary in English.")
        val compactedStdout = notice(2, "Compacted PreCompact completed successfully")
        assertTrue(emptyIds(listOf(compactWithArgs, compactedStdout)).isEmpty())
        assertTrue(emptyIds(listOf(compactWithArgs)).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "/compact"))).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "/model opus"), notice(2, "Set model to Opus"))).isEmpty())
        assertTrue(emptyIds(listOf(user(1, "/cost"), notice(2, "Total cost: $0.04"))).isEmpty())

        // Model-invoking slash commands, paths, API error notices, and ordinary text still report EmptyResponse.
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(user(1, "/review"))))
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(user(1, "/review"), thinking(2), reply(3, " "))))
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(user(1, "/review"), notice(2, "API Error: 503 Unavailable"))))
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(user(1, "/compact/notes.md"))))
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(user(1, "/etc/hosts"), notice(2, "Checked"))))
        assertEquals(listOf("empty-u1#0"), emptyIds(listOf(user(1, "Please run /compact"))))
    }

    @Test fun staleSuppressesEveryTurnWhileLatestGuardsSuppressOnlyTheLatestTurn() {
        val firstTurn = listOf(user(1, "Earlier question"), thinking(2, "Hmm"))
        val latestTurn = listOf(user(3, "Latest question"), toolUse(4, "c1", "Read"))
        val all = firstTurn + latestTurn

        // Unsuppressed: both settled unanswered turns emit EmptyResponse.
        assertEquals(listOf("empty-u1#0", "empty-u3#0"), emptyIds(all))

        // Cached / stale page (#16304): suppresses every turn.
        assertTrue(emptyIds(all, LineOptions(stale = true)).isEmpty())

        // Latest-turn-only guards (#17298 needsYou, #17708 statusUnknown, compacting, streaming):
        // suppress only the latest turn while keeping live = false and preserving earlier turns.
        for (opts in listOf(
            LineOptions(needsYou = true),
            LineOptions(statusUnknown = true),
            LineOptions(compacting = true),
            LineOptions(streaming = true),
        )) {
            val snap = chatLines(all, opts)
            assertEquals(opts.toString(), listOf("empty-u1#0"), snap.lines.filterIsInstance<ChatLine.EmptyResponse>().map { it.id })
            assertTrue(opts.toString(), snap.lines.filterIsInstance<ChatLine.Work>().none { it.live })
        }

        // Memoization stays strictly identical across option transitions.
        val memo = ChatLinesMemo()
        for (opts in listOf(
            LineOptions(stale = true),
            LineOptions(statusUnknown = true),
            LineOptions(needsYou = true),
            LineOptions(compacting = true),
            LineOptions(streaming = true),
            LineOptions(),
        )) {
            assertEquals(opts.toString(), chatLines(all, opts), memo.lines(all, opts))
        }
    }

    @Test fun recognizesStatusUnknownAndReasonHostUnknownAndDerivesAllGuards() {
        val key = SessionKey("m1", "s1")
        val otherKey = SessionKey("m1", "s2")

        // Null session is unknown until metadata arrives.
        assertTrue(isChatStatusUnknown(null))

        // Legacy status == "unknown" without view.
        val legacyUnknown = Session("m1", "s1", status = "unknown")
        assertTrue(legacyUnknown.isStatusUnknown())
        assertTrue(isChatStatusUnknown(legacyUnknown))

        // Explicit state == "idle" with omitted status does not misclassify as unknown.
        val stateIdle = Session("m1", "s1", state = "idle")
        assertFalse(stateIdle.isStatusUnknown())
        assertFalse(isChatStatusUnknown(stateIdle))

        // AgentView ReasonHostUnknown (#17708) even when status/state report idle.
        val hostUnknown = Session(
            "m1",
            "s1",
            status = "idle",
            state = "idle",
            view = AgentView(AgentPhase.Idle, ReasonHostUnknown(), rank = 41),
        )
        assertTrue(hostUnknown.isStatusUnknown())
        assertTrue(isChatStatusUnknown(hostUnknown))

        // Unknown future AgentPhase falls back to unknown.
        val futurePhase = Session(
            "m1",
            "s1",
            status = "idle",
            state = "idle",
            view = AgentView(AgentPhase.Unknown("paused"), rank = 50),
        )
        assertTrue(futurePhase.isStatusUnknown())
        assertTrue(isChatStatusUnknown(futurePhase))

        // Settled AgentView ReasonSeen clears statusUnknown.
        val settled = Session(
            "m1",
            "s1",
            status = "idle",
            state = "idle",
            view = AgentView(AgentPhase.Idle, ReasonSeen(), rank = 40),
        )
        assertFalse(settled.isStatusUnknown())
        assertFalse(isChatStatusUnknown(settled))

        // Explicit turn/host/start failure settles out of unknown.
        assertFalse(isChatStatusUnknown(hostUnknown.copy(turnError = "API Error: 500")))
        assertFalse(isChatStatusUnknown(hostUnknown.copy(failureReason = "Host stopped")))
        assertFalse(isChatStatusUnknown(hostUnknown.copy(startError = "No binary")))

        // emptyResponseGuards checks each guard independently.
        val ownCard = Interaction(id = "ix1", machineId = "m1", sessionId = "s1", kind = "question")
        val otherCard = Interaction(id = "ix2", machineId = "m1", sessionId = "s2", kind = "question")

        assertEquals(
            EmptyResponseGuards(),
            emptyResponseGuards(settled, key, listOf(otherCard), verified = true, loading = false, hasError = false),
        )
        assertTrue(emptyResponseGuards(settled, key, emptyList(), verified = false, loading = false, hasError = false).stale)
        assertTrue(emptyResponseGuards(settled, key, emptyList(), verified = true, loading = true, hasError = false).stale)
        assertTrue(emptyResponseGuards(settled, key, emptyList(), verified = true, loading = false, hasError = true).stale)
        assertTrue(emptyResponseGuards(settled, key, listOf(ownCard), verified = true, loading = false, hasError = false).needsYou)
        assertTrue(emptyResponseGuards(settled.copy(pendingInteractions = 1), key, emptyList(), verified = true, loading = false, hasError = false).needsYou)
        // the frozen `state` speaks only for an older manager's row; the manager's view wins (#15397)
        assertTrue(emptyResponseGuards(settled.copy(state = "needs_you", view = null), key, emptyList(), verified = true, loading = false, hasError = false).needsYou)
        assertFalse(emptyResponseGuards(settled.copy(state = "needs_you"), key, emptyList(), verified = true, loading = false, hasError = false).needsYou)
        assertTrue(emptyResponseGuards(settled.copy(view = AgentView(AgentPhase.NeedsYou, rank = 0)), key, emptyList(), verified = true, loading = false, hasError = false).needsYou)
        assertTrue(emptyResponseGuards(hostUnknown, key, emptyList(), verified = true, loading = false, hasError = false).statusUnknown)
        assertTrue(emptyResponseGuards(settled.copy(compaction = SessionCompaction(state = "running")), key, emptyList(), verified = true, loading = false, hasError = false).compacting)
        assertFalse(emptyResponseGuards(settled.copy(compaction = SessionCompaction(state = "done")), key, emptyList(), verified = true, loading = false, hasError = false).compacting)
        assertTrue(emptyResponseGuards(settled, key, emptyList(), verified = true, loading = false, hasError = false, streaming = true).streaming)
        assertFalse(emptyResponseGuards(settled, otherKey, listOf(ownCard), verified = true, loading = false, hasError = false).needsYou)
    }
}
