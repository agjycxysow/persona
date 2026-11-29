package persona.platform.phonetools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.Hello
import persona.core.contracts.HubScope
import persona.core.contracts.ServerEvent
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.PhoneToolCall
import persona.core.contracts.api.PhoneToolResult
import persona.core.contracts.api.PhoneToolSpec
import persona.core.contracts.api.PhoneToolsTransport
import persona.core.contracts.api.SocketHello
import kotlin.coroutines.ContinuationInterceptor

/**
 * Reconnection and registration contract for [PhoneToolsRuntime]:
 * - Re-registers tools on every authenticated socket generation ([HubConnection.currentHello]),
 *   even when [HubConnection.state] stays [ConnectionState.Online] throughout a grace-period reconnect
 *   or blue-green hub cutover.
 * - Retries transient registration send failures with bounded backoff within the active socket hello,
 *   and cancels pending retries when the socket drops or advances generation.
 * - Does not spam duplicate registrations for an unchanged [SocketHello].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class PhoneToolsRuntimeReconnectTest {
    private data class RegisterAttempt(
        val generation: Long?,
        val toolNames: List<String>,
        val accepted: Boolean,
    )

    private class FakeTransport(
        private val currentGeneration: () -> Long?,
    ) : PhoneToolsTransport {
        private val incoming = Channel<PhoneToolCall>(capacity = Channel.UNLIMITED)
        override val calls: Flow<PhoneToolCall> = incoming.receiveAsFlow()
        val attempts = mutableListOf<RegisterAttempt>()
        var registerHandler: (List<PhoneToolSpec>) -> Boolean = { true }

        override fun discardPending() {
            while (incoming.tryReceive().isSuccess) { /* drop */ }
        }

        override fun register(
            deviceId: String,
            deviceName: String,
            simulator: Boolean,
            tools: List<PhoneToolSpec>,
        ): Boolean {
            val accepted = registerHandler(tools)
            attempts += RegisterAttempt(currentGeneration(), tools.map { it.name }, accepted)
            return accepted
        }

        override fun result(callId: String, result: PhoneToolResult): Boolean = true
    }

    private class FakeConnection(
        initialState: ConnectionState = ConnectionState.Online,
        initialHello: SocketHello? = SocketHello(1L, Hello()),
    ) : HubConnection {
        override val state = MutableStateFlow(initialState)
        override val currentHello = MutableStateFlow(initialHello)
        override val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 16)
        override fun reconnect() {}
        override fun send(message: JsonObject): Boolean = true
    }

    private fun createRuntime(
        scope: CoroutineScope,
        transport: FakeTransport,
        connection: FakeConnection,
        hubId: String,
    ): PhoneToolsRuntime {
        val scheduler = (scope.coroutineContext[ContinuationInterceptor] as TestDispatcher).scheduler
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        val context = ApplicationProvider.getApplicationContext<Context>()
        return PhoneToolsRuntime(
            context = context,
            hubScope = HubScope(hubId, "gen-1"),
            deviceId = "device-1",
            connection = connection,
            transport = transport,
            parentScope = scope,
            simulator = true,
        )
    }

    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    @Test
    fun reregistersOnNewSocketGenerationWhileStateStaysOnline() = runTest {
        val connection = FakeConnection(
            initialState = ConnectionState.Online,
            initialHello = SocketHello(1L, Hello()),
        )
        val transport = FakeTransport { connection.currentHello.value?.generation }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val runtime = createRuntime(scope, transport, connection, "reconnect-grace")
        runtime.settings.setEnabled(PhoneSource.Device, true)
        runtime.setForeground(true)
        advanceUntilIdle()

        val gen1NonEmpty = transport.attempts.filter { it.generation == 1L && it.toolNames.isNotEmpty() }
        assertEquals(1, gen1NonEmpty.size)
        assertTrue("phone_device_info" in gen1NonEmpty.single().toolNames)

        // Simulate fast reconnect / hub blue-green cutover within the Online grace window:
        // state remains Online the entire time while currentHello transitions 1 -> null -> 2.
        connection.currentHello.value = null
        advanceUntilIdle()
        assertEquals(ConnectionState.Online, connection.state.value)

        connection.currentHello.value = SocketHello(2L, Hello())
        advanceUntilIdle()
        assertEquals(ConnectionState.Online, connection.state.value)

        val gen2NonEmpty = transport.attempts.filter { it.generation == 2L && it.toolNames.isNotEmpty() }
        assertEquals(1, gen2NonEmpty.size)
        assertEquals(gen1NonEmpty.single().toolNames, gen2NonEmpty.single().toolNames)

        runtime.close()
        scope.cancel()
    }

    @Test
    fun reregistersWhenGenerationAdvancesDirectlyWithoutObservedNull() = runTest {
        val connection = FakeConnection(
            initialState = ConnectionState.Online,
            initialHello = SocketHello(1L, Hello()),
        )
        val transport = FakeTransport { connection.currentHello.value?.generation }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val runtime = createRuntime(scope, transport, connection, "reconnect-direct")
        runtime.settings.setEnabled(PhoneSource.Device, true)
        runtime.setForeground(true)
        advanceUntilIdle()

        assertEquals(1, transport.attempts.count { it.generation == 1L && it.toolNames.isNotEmpty() })

        connection.currentHello.value = SocketHello(2L, Hello())
        advanceUntilIdle()

        assertEquals(1, transport.attempts.count { it.generation == 2L && it.toolNames.isNotEmpty() })

        runtime.close()
        scope.cancel()
    }

    @Test
    fun doesNotDuplicateRegistrationForIdenticalSocketHello() = runTest {
        val hello = SocketHello(1L, Hello(hubId = "hub-1"))
        val connection = FakeConnection(initialState = ConnectionState.Online, initialHello = hello)
        val transport = FakeTransport { connection.currentHello.value?.generation }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val runtime = createRuntime(scope, transport, connection, "reconnect-dedup")
        runtime.settings.setEnabled(PhoneSource.Device, true)
        runtime.setForeground(true)
        advanceUntilIdle()

        val before = transport.attempts.size
        connection.currentHello.value = SocketHello(1L, Hello(hubId = "hub-1"))
        advanceUntilIdle()

        assertEquals(before, transport.attempts.size)

        runtime.close()
        scope.cancel()
    }

    @Test
    fun retriesRegisterWithinSameHelloWhenSendInitiallyReturnsFalse() = runTest {
        val connection = FakeConnection(
            initialState = ConnectionState.Online,
            initialHello = null,
        )
        val transport = FakeTransport { connection.currentHello.value?.generation }
        var remainingFailures = 2
        transport.registerHandler = { tools ->
            if (tools.isEmpty()) true
            else if (remainingFailures > 0) {
                remainingFailures--
                false
            } else {
                true
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val runtime = createRuntime(scope, transport, connection, "reconnect-retry-ok")
        runtime.settings.setEnabled(PhoneSource.Device, true)
        runtime.setForeground(true)
        advanceUntilIdle()
        transport.attempts.clear()

        connection.currentHello.value = SocketHello(1L, Hello())
        runCurrent()
        assertEquals(1, transport.attempts.size)
        assertEquals(false, transport.attempts[0].accepted)

        // First retry at +250ms still fails.
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(2, transport.attempts.size)
        assertEquals(false, transport.attempts[1].accepted)

        // Second retry at +500ms succeeds; no further retries afterwards.
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(3, transport.attempts.size)
        assertEquals(true, transport.attempts[2].accepted)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(3, transport.attempts.size)

        runtime.close()
        scope.cancel()
    }

    @Test
    fun retryStopsAtBoundAndCancelsWhenHelloDropsOrChangesGeneration() = runTest {
        val connection = FakeConnection(
            initialState = ConnectionState.Online,
            initialHello = null,
        )
        val transport = FakeTransport { connection.currentHello.value?.generation }
        transport.registerHandler = { tools -> tools.isEmpty() }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val runtime = createRuntime(scope, transport, connection, "reconnect-retry-cancel")
        runtime.settings.setEnabled(PhoneSource.Device, true)
        runtime.setForeground(true)
        advanceUntilIdle()
        transport.attempts.clear()

        // Part 1: persistent failure is bounded (1 initial + 3 retries = 4 attempts).
        connection.currentHello.value = SocketHello(1L, Hello())
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(4, transport.attempts.count { it.generation == 1L && it.toolNames.isNotEmpty() })

        // Part 2: drop to null mid-backoff cancels pending retry for generation 2.
        transport.attempts.clear()
        connection.currentHello.value = SocketHello(2L, Hello())
        runCurrent()
        assertEquals(1, transport.attempts.count { it.generation == 2L && it.toolNames.isNotEmpty() })

        advanceTimeBy(100L)
        connection.currentHello.value = null
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, transport.attempts.count { it.generation == 2L && it.toolNames.isNotEmpty() })

        // Part 3: generation 3 starts fresh and succeeds immediately without stale retries.
        transport.registerHandler = { true }
        connection.currentHello.value = SocketHello(3L, Hello())
        advanceUntilIdle()
        assertEquals(1, transport.attempts.count { it.generation == 3L && it.toolNames.isNotEmpty() })

        runtime.close()
        scope.cancel()
    }
}
