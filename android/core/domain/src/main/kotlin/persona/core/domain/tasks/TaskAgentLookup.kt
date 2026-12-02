package persona.core.domain.tasks

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.api.SessionListExpired
import persona.core.contracts.api.TasksApi
import java.util.concurrent.atomic.AtomicLong

/**
 * Metadata for the visible conversation's bound agents, outside the filtered Agents window.
 *
 * A watch reads each agent exactly once. Each later `sessions_list` hint then makes one changes-only read since the
 * last revision ([TasksApi.sessionChanges]) and re-reads only the bound agents it names, plus any whose last read
 * failed. Before, every hint re-read every bound agent's complete row one at a time: with a few agents bound and agents
 * running elsewhere that was most of the app's requests, in the foreground and the background alike, and enough
 * allocation to exhaust the heap.
 */
internal class TaskAgentLookup(private val api: TasksApi, scope: CoroutineScope) {
    private val rows = MutableStateFlow<Map<SessionKey, Session>>(emptyMap())
    val sessions = rows.asStateFlow()
    private val failed = MutableStateFlow<Map<SessionKey, Exception>>(emptyMap())
    val failures = failed.asStateFlow()
    private val wanted = MutableStateFlow(emptySet<SessionKey>())
    private val invalidations = Channel<Unit>(Channel.CONFLATED)
    private val generation = AtomicLong()
    /** The revision the rows are known to hold, for the watch it was read for; null: read every agent again. */
    private var checkpoint: Pair<Long, String>? = null

    init {
        scope.launch {
            for (ignored in invalidations) {
                val epoch = generation.get()
                val keys = wanted.value
                if (keys.isEmpty()) {
                    checkpoint = null
                    continue
                }
                var since = checkpoint?.takeIf { it.first == epoch }?.second
                val changes = try { api.sessionChanges(since) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: SessionListExpired) {
                    // The hub no longer keeps that revision (it restarted): read every agent from a new one.
                    since = null
                    baseline()
                }
                catch (_: Exception) {
                    // A changes read that failed is retried from the same revision on the next hint.
                    if (since != null) continue
                    null
                }
                // Only bound agents the changes name, and those whose last read failed, until one succeeds (#6524:
                // watched metadata recovers on invalidations); an unchanged agent read before is not read again.
                val retry = failed.value.keys
                val reread = if (since != null && changes != null) {
                    keys.filterTo(mutableSetOf()) { it in changes.touched || it in retry }
                } else keys
                val next = if (reread == keys) mutableMapOf() else rows.value.filterKeysTo(mutableMapOf()) { it in keys }
                val errors = if (reread == keys) mutableMapOf() else failed.value.filterKeysTo(mutableMapOf()) { it in keys && it !in reread }
                for (key in reread) {
                    next.remove(key)
                    try {
                        api.taskAgent(key)?.takeIf { it.key == key }?.let { next[key] = it }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        errors[key] = error
                        // A failed metadata read falls back to the durable binding, never to another launch.
                        // Do not retain an old working state when its live lookup failed.
                    }
                }
                if (generation.get() == epoch && wanted.value == keys) {
                    rows.value = next
                    failed.value = errors
                    checkpoint = changes?.let { epoch to it.revision }
                }
            }
        }
    }

    fun watch(keys: Set<SessionKey>) {
        if (keys == wanted.value) return
        generation.incrementAndGet()
        wanted.value = keys.toSet()
        rows.value = rows.value.filterKeys { it in keys }
        failed.value = failed.value.filterKeys { it in keys }
        refresh()
    }

    fun refresh() { invalidations.trySend(Unit) }

    private suspend fun baseline() = try { api.sessionChanges(null) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    private inline fun <V> Map<SessionKey, V>.filterKeysTo(
        destination: MutableMap<SessionKey, V>,
        predicate: (SessionKey) -> Boolean,
    ): MutableMap<SessionKey, V> = filterTo(destination) { predicate(it.key) }
}
