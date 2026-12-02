package persona.feature.agents

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import persona.core.contracts.Machine
import persona.core.contracts.Session
import persona.core.contracts.api.*

/**
 * New Agent's launchers follow the engine a start opens in (#19313, the web's NewAgent.host-launchers.test.tsx): on a
 * computer with Orca and Paseo, Orca the default, a Paseo workspace reads Paseo's launchers once, keeps a pick it has,
 * gives one it lacks way to its default and says so, brings that pick back on the computer's own list, and waits with
 * the list shown meanwhile.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class NewAgentHostTest {
    private val own = listOf(AgentLauncher("claude"), AgentLauncher("codex", agentType = "codex"), AgentLauncher("krcc"))
    private val paseo = listOf(AgentLauncher("claude-sub", displayName = "Claude Sub", source = "paseo"),
        AgentLauncher("codex-cpa", agentType = "codex", source = "paseo"), AgentLauncher("krcc", source = "paseo"))
    private val box = Machine("box", online = true, engine = "orca", engineHosts = listOf("orca", "paseo"), engineDefault = "orca")
    private fun ws(source: String) = AgentWorkspace("box/$source/app", "box", source, "app", "app", "/code/app", "main", isMain = true,
        workspaceKind = "git", online = true, available = true)

    @Test fun theHostListedIsAWorkspacesEngineOtherThanTheDefault() {
        assertEquals("", NewAgentHost.listed(null, box))
        assertEquals("", NewAgentHost.listed("orca", box))
        assertEquals("paseo", NewAgentHost.listed("paseo", box))
        assertEquals("paseo", NewAgentHost.listed("paseo", null))
        assertEquals(NewAgentHost.Fit.Keep, NewAgentHost.fit("", false, paseo))
        assertEquals(NewAgentHost.Fit.Keep, NewAgentHost.fit("krcc", false, paseo))
        assertEquals(NewAgentHost.Fit.Drop, NewAgentHost.fit("codex", false, paseo))
        assertEquals(NewAgentHost.Fit.Restore, NewAgentHost.fit("codex", true, own))
    }

    @Test fun aPaseoWorkspaceListsPaseosLaunchersAndKeepsAPickItHas() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val service = Service()
        val model = NewAgentViewModel(service, Store("krcc"), MutableStateFlow(listOf(box)))
        try {
            advanceUntilIdle()
            assertEquals(listOf<String?>(null), service.lists)
            assertEquals(own, model.state.value.launchers)
            model.pickWorkspace(ws("paseo"))
            advanceUntilIdle()
            assertEquals(listOf(null, "paseo"), service.lists)
            assertEquals(paseo, model.state.value.launchers)
            assertEquals("paseo", model.state.value.launchersHost)
            assertEquals("krcc", model.state.value.selection.launcher)
            assertNull(model.state.value.hostDropped)
            // the model list is that provider's on Paseo
            assertEquals("krcc@paseo", service.models.last())
            // the computer's own list again, and Paseo's, from what was read
            model.chooseByFolder()
            assertEquals(own, model.state.value.launchers)
            model.pickWorkspace(ws("paseo"))
            advanceUntilIdle()
            assertEquals(listOf(null, "paseo"), service.lists)
            // an Orca workspace is the default's: no read of its own
            model.pickWorkspace(ws("orca"))
            advanceUntilIdle()
            assertEquals(listOf(null, "paseo"), service.lists)
            assertEquals(own, model.state.value.launchers)
            model.pickWorkspace(ws("paseo"))
            advanceUntilIdle()
            model.submit()
            advanceUntilIdle()
            assertEquals("krcc", service.request?.launcher)
            assertEquals("paseo", service.request?.host)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun aPickPaseoLacksGoesToItsDefaultSaidAndComesBack() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val service = Service()
        val model = NewAgentViewModel(service, Store("codex"), MutableStateFlow(listOf(box)))
        try {
            advanceUntilIdle()
            assertEquals("codex", model.state.value.selection.launcher)
            model.pickWorkspace(ws("paseo"))
            advanceUntilIdle()
            // an older hub's form (no model configuration to follow): Paseo's first launcher that can start
            assertEquals("claude-sub", model.state.value.selection.launcher)
            val note = requireNotNull(model.state.value.hostDropped)
            assertEquals(R.string.agents_new_host_dropped, note.id)
            model.chooseByFolder()
            assertEquals("codex", model.state.value.selection.launcher)
            assertNull(model.state.value.hostDropped)
            // a pick made on Paseo's list is the one that stays
            model.pickWorkspace(ws("paseo"))
            advanceUntilIdle()
            model.selection(model.state.value.selection.copy(launcher = "codex-cpa"))
            assertNull(model.state.value.hostDropped)
            model.chooseByFolder()
            assertNotEquals("codex", model.state.value.selection.launcher)
            assertNotNull(model.state.value.hostDropped)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun theListStaysWaitingWhileReadAndAFailureReadsThatOneAgain() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val service = Service()
        val model = NewAgentViewModel(service, Store("krcc"), MutableStateFlow(listOf(box)))
        try {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            service.gate = gate
            model.pickWorkspace(ws("paseo"))
            runCurrent()
            assertTrue(model.state.value.hostLoading)
            assertEquals(own, model.state.value.launchers)
            model.submit() // Start waits
            gate.complete(Unit)
            advanceUntilIdle()
            assertNull(service.request)
            assertFalse(model.state.value.hostLoading)

            model.chooseByFolder()
            service.failPaseo = true
            service.lists.clear()
            model.selectMachine("box") // a fresh read of the computer: Paseo's is read again
            advanceUntilIdle()
            model.pickWorkspace(ws("paseo"))
            advanceUntilIdle()
            assertTrue(model.state.value.hostUnread)
            assertEquals(R.string.agents_new_error_host_launchers, model.state.value.error?.id)
            assertEquals(own, model.state.value.launchers)
            service.failPaseo = false
            model.reload()
            advanceUntilIdle()
            assertEquals(listOf(null, "paseo", "paseo"), service.lists)
            assertEquals(paseo, model.state.value.launchers)
            assertNull(model.state.value.error)
            assertNotNull(model.state.value.workspace)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private class Store(private val launcher: String) : AgentCreationStore {
        override suspend fun lastMachine(scope: String) = "box"
        override suspend fun defaults(scope: String, machine: String) = AgentDefaults("/code/remembered", launcher)
        override suspend fun saveDefaults(scope: String, machine: String, defaults: AgentDefaults) {}
        override suspend fun pending(scope: String): AgentStartOperation? = null
        override suspend fun pending(scope: String, value: AgentStartOperation?) {}
    }

    private inner class Service : AgentCreationService {
        override val scope = "hub/pairing"
        val lists = mutableListOf<String?>()
        val models = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        var failPaseo = false
        var request: AgentStartRequest? = null
        override suspend fun launchers(machineId: String) = own
        override suspend fun launcherList(machineId: String) = launcherList(machineId, null)
        override suspend fun launcherList(machineId: String, host: String?): AssistantLaunchers {
            lists += host
            if (host == null) return AssistantLaunchers(own)
            gate?.let { gate = null; it.await() }
            if (failPaseo) throw IllegalStateException("Paseo did not answer")
            return AssistantLaunchers(paseo)
        }
        override suspend fun launcherModels(machineId: String, launcher: String, refresh: Boolean, host: String?): LauncherModels {
            models += "$launcher@${host.orEmpty()}"
            return LauncherModels(launcherAgentOf(launcher), emptyList())
        }
        private fun launcherAgentOf(name: String) = if (name.startsWith("codex")) "codex" else "claude"
        override suspend fun directories(machineId: String, path: String) = AgentDirectories(path.ifEmpty { "/code" })
        override suspend fun start(request: AgentStartRequest, operationId: String): AgentStartResult {
            this.request = request
            return AgentStartResult.Created(Session(machineId = request.machineId, sessionId = "s1"))
        }
        override suspend fun operation(operationId: String): AgentStartResult = AgentStartResult.Unknown
        override suspend fun workspaces(machineId: String) = listOf(ws("paseo"), ws("orca"))
    }
}
