package persona.core.domain.tasks

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import persona.core.contracts.FeedItem
import persona.core.contracts.FeedResponse
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.TaskPlan
import persona.core.contracts.api.SessionChanges
import persona.core.contracts.api.SessionListExpired
import persona.core.contracts.api.TasksApi
import java.io.IOException

/**
 * A conversation with a few bound agents, on a hub whose other agents keep the session list changing: each
 * `sessions_list` hint used to re-read every bound agent's complete row, one request each (about seven requests per hint
 * on a real phone, most of its traffic and enough allocation to run out of heap).
 */
class TaskAgentLookupTest {
    private val bound = (1..6).map { SessionKey("box", "agent-$it") }.toSet()
    private val elsewhere = SessionKey("box", "busy-agent")

    private class Api(private val follows: Boolean = true) : TasksApi {
        val rows = mutableMapOf<SessionKey, Session>()
        val exactReads = mutableListOf<SessionKey>()
        val asked = mutableListOf<String?>()
        var touched = emptySet<SessionKey>()
        var failure: Exception? = null
        /** Bound agents whose exact read fails for now. */
        val unreachable = mutableSetOf<SessionKey>()
        private var revision = 0

        override suspend fun taskAgent(key: SessionKey): Session? {
            exactReads += key
            if (key in unreachable) throw IOException("offline")
            return rows[key]
        }

        override suspend fun sessionChanges(since: String?): SessionChanges? {
            if (!follows) return null
            asked += since
            failure?.let { failure = null; throw it }
            return SessionChanges("r${++revision}", if (since == null) emptySet() else touched)
        }

        override suspend fun todos() = emptyList<persona.core.contracts.Todo>()
        override suspend fun feed(conversation: String, since: String?) = FeedResponse(emptyList())
        override suspend fun startPlan(id: String, remember: Boolean): TaskPlan = error("unused")
        override suspend fun dismissPlan(id: String): TaskPlan = error("unused")
        override suspend fun retryTask(todoId: String): persona.core.contracts.Todo = error("unused")
        override suspend fun removeTask(todoId: String) = Unit
        override suspend fun route(conversation: String, todoId: String, text: String): FeedItem = error("unused")
        override suspend fun today(conversation: String): FeedItem = error("unused")
        override suspend fun mainConversation(): String? = null
        override suspend fun inboxReply(itemId: String, text: String, card: String?) = Unit
    }

    private fun Api.withRows() = apply { bound.forEach { rows[it] = Session(it.machineId, it.sessionId, state = "working") } }

    private fun TestScope.hints(lookup: TaskAgentLookup, count: Int) = repeat(count) {
        lookup.refresh()
        runCurrent()
    }

    @Test fun hintsThatTouchNoBoundAgentReadNoAgent() = runTest {
        val api = Api().withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        lookup.watch(bound)
        runCurrent()
        assertEquals("a watch reads each bound agent once", bound, api.exactReads.toSet())
        assertEquals(6, api.exactReads.size)

        api.touched = setOf(elsewhere)
        hints(lookup, 60)
        assertEquals("one changes read per hint, never an exact read of an unchanged agent", 6, api.exactReads.size)
        assertEquals(listOf(null) + (1..60).map { "r$it" }, api.asked)
        assertEquals(bound, lookup.sessions.value.keys)
    }

    @Test fun aChangedBoundAgentIsTheOnlyOneReadAgain() = runTest {
        val api = Api().withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        lookup.watch(bound)
        runCurrent()
        val changed = bound.elementAt(2)
        api.rows[changed] = Session(changed.machineId, changed.sessionId, state = "idle")
        api.touched = setOf(changed, elsewhere)
        hints(lookup, 1)
        assertEquals(changed, api.exactReads.drop(6).single())
        assertEquals("idle", lookup.sessions.value.getValue(changed).state)
        assertEquals(bound, lookup.sessions.value.keys)

        val gone = bound.elementAt(4)
        api.rows.remove(gone)
        api.touched = setOf(gone)
        hints(lookup, 1)
        assertEquals("a removed agent's row goes", bound - gone, lookup.sessions.value.keys)
    }

    @Test fun aBoundAgentWhoseReadFailedIsReadAgainOnEachHintUntilItSucceeds() = runTest {
        val api = Api().withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        val flaky = bound.elementAt(1)
        api.unreachable += flaky
        lookup.watch(bound)
        runCurrent()
        assertEquals(setOf(flaky), lookup.failures.value.keys)
        assertEquals(bound - flaky, lookup.sessions.value.keys)

        api.touched = setOf(elsewhere)
        hints(lookup, 2)
        assertEquals("only the failed agent is read again, on every hint", listOf(flaky, flaky), api.exactReads.drop(6))
        assertEquals(setOf(flaky), lookup.failures.value.keys)

        api.unreachable.clear()
        hints(lookup, 1)
        assertEquals(flaky, api.exactReads.last())
        assertEquals(emptySet<SessionKey>(), lookup.failures.value.keys)
        assertEquals(bound, lookup.sessions.value.keys)
        val reads = api.exactReads.size
        hints(lookup, 5)
        assertEquals("once it succeeded it is followed like the others", reads, api.exactReads.size)
    }

    @Test fun aTouchedAgentThatFailsIsRetriedAfterLaterHintsTouchOthers() = runTest {
        val api = Api().withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        lookup.watch(bound)
        runCurrent()
        val flaky = bound.elementAt(3)
        api.unreachable += flaky
        api.touched = setOf(flaky)
        hints(lookup, 1)
        assertEquals(setOf(flaky), lookup.failures.value.keys)

        api.unreachable.clear()
        api.touched = setOf(elsewhere)
        hints(lookup, 1)
        assertEquals(listOf(flaky, flaky), api.exactReads.drop(6))
        assertEquals(emptySet<SessionKey>(), lookup.failures.value.keys)
        assertEquals(bound, lookup.sessions.value.keys)
    }

    @Test fun anExpiredRevisionReadsEveryAgentFromANewOne() = runTest {
        val api = Api().withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        lookup.watch(bound)
        runCurrent()
        api.failure = SessionListExpired()
        hints(lookup, 1)
        assertEquals(listOf(null, "r1", null), api.asked)
        assertEquals("after a hub restart every agent is read again", 12, api.exactReads.size)
        api.touched = emptySet()
        hints(lookup, 1)
        assertEquals("r2", api.asked.last())
        assertEquals(12, api.exactReads.size)
    }

    @Test fun aFailedChangesReadIsRetriedFromTheSameRevision() = runTest {
        val api = Api().withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        lookup.watch(bound)
        runCurrent()
        api.failure = IOException("offline")
        hints(lookup, 1)
        assertEquals(6, api.exactReads.size)
        val changed = bound.first()
        api.touched = setOf(changed)
        hints(lookup, 1)
        assertEquals(listOf(null, "r1", "r1"), api.asked)
        assertEquals(changed, api.exactReads.drop(6).single())
    }

    @Test fun aNewWatchStartsFromItsOwnRevision() = runTest {
        val api = Api().withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        lookup.watch(bound)
        runCurrent()
        val fewer = bound.take(2).toSet()
        lookup.watch(fewer)
        runCurrent()
        assertEquals(listOf(null, null), api.asked)
        assertEquals(fewer, api.exactReads.drop(6).toSet())
        lookup.watch(emptySet())
        hints(lookup, 3)
        assertEquals("nothing watched, nothing read", 2, api.asked.size)
        assertNull(lookup.failures.value.values.firstOrNull())
    }

    @Test fun aHubWithoutBoundedListsStillReadsEachAgentOnEveryHint() = runTest {
        val api = Api(follows = false).withRows()
        val lookup = TaskAgentLookup(api, backgroundScope)
        lookup.watch(bound)
        runCurrent()
        hints(lookup, 3)
        assertEquals(6 * 4, api.exactReads.size)
        assertEquals(bound, lookup.sessions.value.keys)
    }
}
