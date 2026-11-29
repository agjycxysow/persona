package persona.feature.agents

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.DetectedEngine
import persona.core.contracts.Interaction
import persona.core.contracts.Machine
import persona.core.contracts.Resolution
import persona.core.contracts.ServerEvent
import persona.core.contracts.Session
import persona.core.contracts.SessionCapabilities
import persona.core.contracts.SessionKey
import persona.core.contracts.api.AgentOperationPreferences
import persona.core.contracts.api.AgentOperations
import persona.core.contracts.api.AgentWorkspace
import persona.core.contracts.api.AssistantConversations
import persona.core.contracts.api.AssistantSnapshot
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.HubPreferences
import persona.core.contracts.api.HubPreferencesSnapshot
import persona.core.contracts.api.InteractionCenter
import persona.core.contracts.api.MessageSender
import persona.core.contracts.api.OutboxMessage
import persona.core.contracts.api.PaneAbilities
import persona.core.contracts.api.PaneHost
import persona.core.contracts.api.PanesResponse
import persona.core.contracts.api.SessionsRepository
import persona.core.designsystem.JAction
import persona.core.designsystem.PersonaTheme
import persona.core.domain.engines.HostAbilities
import persona.core.domain.engines.HostAbilitiesSnapshot
import persona.core.domain.engines.canRenameTab
import persona.core.domain.sort.AgentSession
import persona.core.domain.sort.SessionRename
import persona.feature.chat.LocalHostAbilities

@RunWith(AndroidJUnit4::class)
// 320dp default width: on Robolectric a JDialog holding a JTextField never goes idle at 360dp and wider.
@Config(sdk = [35], qualifiers = "en")
class HostAbilitiesGatingTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun agentMenuAndSwipeKeepSessionCloseAvailableOnOlderNodesAcrossTerminalHosts() {
        val closeLabel = context.getString(R.string.agents_action_close_agent)
        val herdr = Session("m1", "s1", status = "idle", paneId = "w1:p1", spaceKind = "herdr")
        val orca = Session("m1", "s2", status = "idle", paneId = "orca:p1", spaceKind = "orca")
        val herdrCore = Session("m1", "s3", status = "idle", paneId = "herdr-core:t1", spaceKind = "herdr-core")
        val tern = Session("m1", "s4", status = "idle", paneId = "tern:1", spaceKind = "tern")
        val rex = Session("m1", "s5", status = "idle", paneId = "rex:1", spaceKind = "rex")
        val botmux = Session("m1", "s6", status = "idle", paneId = "botmux:1", spaceKind = "botmux")
        val paseo = Session(
            "m1", "p1", status = "idle", sourceKind = "runtime", spaceKind = "paseo",
            capabilities = SessionCapabilities(read = true, send = true, close = true),
        )
        val nonClosable = Session(
            "m1", "nc1", status = "idle", sourceKind = "runtime", spaceKind = "custom",
            capabilities = SessionCapabilities(read = true, send = true, close = false),
        )

        var currentSession by mutableStateOf(herdr)
        var currentAbilities by mutableStateOf(HostAbilitiesSnapshot.EMPTY)
        var items: List<JAction> = emptyList()

        rule.setContent {
            PersonaTheme {
                CompositionLocalProvider(LocalHostAbilities provides currentAbilities) {
                    items = AgentSessionMenuItems(
                        row = AgentSession(currentSession),
                        pinned = false,
                        muted = false,
                        busy = false,
                        onOpen = {},
                        onPin = {},
                        onMute = {},
                        onRead = {},
                        onRename = {},
                        onStopLoop = {},
                        onHandoff = {},
                        onClose = {},
                    )
                }
            }
        }

        fun labelsFor(session: Session, abilities: HostAbilitiesSnapshot = HostAbilitiesSnapshot.EMPTY): List<String> {
            rule.runOnIdle {
                currentSession = session
                currentAbilities = abilities
            }
            rule.waitForIdle()
            return items.map { it.label }
        }

        // Session-level close (`POST sessions/{id}/close`) stays enabled for all terminal hosts on older nodes
        // omitting `abilities`, even when pane-level `closePane` is false (matching Web `sessionCan` and iOS `canClose`).
        for (terminalSession in listOf(herdr, orca, herdrCore, tern, rex, botmux)) {
            assertTrue(closeLabel in labelsFor(terminalSession))
            assertNotNull(closeSwipe(AgentSession(terminalSession), busy = false) {})
        }
        assertTrue(closeLabel in labelsFor(paseo))
        assertNotNull(closeSwipe(AgentSession(paseo), busy = false) {})
        assertFalse(closeLabel in labelsFor(nonClosable))
        assertNull(closeSwipe(AgentSession(nonClosable), busy = false) {})

        // Reporting closePane = false on the host only gates pane-level `panes/close`, not session-level close.
        val reportedNoClosePane = HostAbilitiesSnapshot.EMPTY.remember(
            "m1",
            PanesResponse(
                listOf(
                    PaneHost("herdr", abilities = PaneAbilities(closePane = false)),
                    PaneHost("herdr-core", abilities = PaneAbilities(closePane = false)),
                ),
            ),
        )
        assertTrue(closeLabel in labelsFor(herdr, reportedNoClosePane))
        assertTrue(closeLabel in labelsFor(herdrCore, reportedNoClosePane))
        assertNotNull(closeSwipe(AgentSession(herdr), busy = false) {})
        assertNotNull(closeSwipe(AgentSession(herdrCore), busy = false) {})
    }

    @Test fun spaceMenuGatesRenameSpaceByHostAbilities() {
        val renameSpaceLabel = context.getString(R.string.agents_dialog_rename_space)
        val herdr = Session("m1", "s1", paneId = "w1:p1", workspaceId = "w1", spaceId = "w1", spaceName = "app", spaceKind = "herdr")
        val orcaChat = Session("m1", "s2", sourceKind = "runtime", sourceInstanceId = "orca", spaceId = "repo::/app", spaceName = "app", spaceKind = "orca")
        val herdrCore = Session("m1", "s3", paneId = "herdr-core:t1", workspaceId = "hc1", spaceId = "hc1", spaceName = "app", spaceKind = "herdr-core")
        val botmux = Session("m1", "s4", paneId = "botmux:1", workspaceId = "b1", spaceId = "b1", spaceName = "chat", spaceKind = "botmux")

        var currentSession by mutableStateOf(herdr)
        var currentAbilities by mutableStateOf(HostAbilitiesSnapshot.EMPTY)
        var items: List<JAction> = emptyList()

        rule.setContent {
            PersonaTheme {
                CompositionLocalProvider(LocalHostAbilities provides currentAbilities) {
                    items = agentSpaceActions(
                        session = currentSession,
                        pinned = false,
                        muted = false,
                        busy = false,
                        onPin = {},
                        onMute = {},
                        onRename = {},
                    )
                }
            }
        }

        fun labelsFor(session: Session, abilities: HostAbilitiesSnapshot = HostAbilitiesSnapshot.EMPTY): List<String> {
            rule.runOnIdle {
                currentSession = session
                currentAbilities = abilities
            }
            rule.waitForIdle()
            return items.map { it.label }
        }

        assertTrue(renameSpaceLabel in labelsFor(herdr))
        assertTrue(renameSpaceLabel in labelsFor(orcaChat))
        assertFalse(renameSpaceLabel in labelsFor(herdrCore))
        assertFalse(renameSpaceLabel in labelsFor(botmux))

        val reported = HostAbilitiesSnapshot.EMPTY.remember(
            "m1",
            PanesResponse(
                listOf(
                    PaneHost("orca", abilities = PaneAbilities(rename = false, git = true)),
                    PaneHost("herdr-core", abilities = PaneAbilities(rename = true)),
                ),
            ),
        )
        assertFalse(renameSpaceLabel in labelsFor(orcaChat, reported))
        assertTrue(renameSpaceLabel in labelsFor(herdrCore, reported))
    }

    @Test fun renameNoteAndOrcaWorktreeGateRespectReportedAbilities() {
        val herdrCore = Session("m1", "s1", paneId = "herdr-core:t1", spaceKind = "herdr-core")
        assertNull(renameNote(herdrCore, space = false))
        assertEquals(R.string.agents_dialog_rename_text, renameNote(herdrCore, space = false, canRenameTab = true))

        val machine = Machine("m1", "Mac", online = true, engineHosts = listOf("orca"), engines = listOf(DetectedEngine("orca", "Orca", true)))
        val row = AgentWorkspace(machineId = "m1", source = "orca", sourceId = "w1", title = "feat", cwd = "/work/feat", isMain = false)
        val target = WorktreeTarget.of(row)
        val defaultGate = WorktreeGates.resolve(target, listOf(row), listOf(machine), WorktreeAccess.Full)
        assertTrue(defaultGate.canRename)

        val noRenameGate = WorktreeGates.resolve(
            target,
            listOf(row),
            listOf(machine),
            WorktreeAccess.Full,
            HostAbilities(rename = false, closePane = true, git = true),
        )
        assertFalse(noRenameGate.canRename)
        assertTrue(noRenameGate.canCreate && noRenameGate.canDelete)
    }

    @Test fun renameDialogAndViewModelSendTabRenameWhenHostReportsRenameAbility() {
        val herdrCore = Session(
            machineId = "m1",
            sessionId = "hc-1",
            title = "CLI session",
            paneId = "herdr-core:t1",
            spaceKind = "herdr-core",
            slotId = "t1",
            slotName = "Old tab",
        )
        val futureHost = Session(
            machineId = "m1",
            sessionId = "fm-1",
            title = "Future CLI",
            paneId = "future-mux:1",
            spaceKind = "future-mux",
            slotId = "t2",
            slotName = "Future old tab",
        )
        val reported = HostAbilitiesSnapshot.EMPTY.remember(
            "m1",
            PanesResponse(
                listOf(
                    PaneHost("herdr-core", abilities = PaneAbilities(rename = true)),
                    PaneHost("future-mux", abilities = PaneAbilities(rename = true)),
                ),
            ),
        )
        val blocked = HostAbilitiesSnapshot.EMPTY.remember(
            "m1",
            PanesResponse(listOf(PaneHost("herdr-core", abilities = PaneAbilities(rename = false)))),
        )

        val renamerWrites = mutableListOf<SessionRename>()
        val modelWithRenamer = viewModelRecording(listOf(herdrCore, futureHost), renamerWrites, withRenamer = true)
        val opsWrites = mutableListOf<SessionRename>()
        val modelWithOps = viewModelRecording(listOf(herdrCore, futureHost), opsWrites, withRenamer = false)

        var currentSession by mutableStateOf(herdrCore)
        var currentAbilities by mutableStateOf(reported)
        var currentModel by mutableStateOf(modelWithRenamer)

        rule.setContent {
            PersonaTheme(reduceMotion = true) {
                CompositionLocalProvider(LocalHostAbilities provides currentAbilities) {
                    AgentOperationDialog(
                        dialog = AgentOperationDialog.Rename(currentSession),
                        model = currentModel,
                        machineName = "Mac",
                        dismiss = {},
                    )
                }
            }
        }

        // 1) herdr-core with reported rename = true: tab-only edit via AgentsSessionRenamer reaches API.
        rule.onNode(hasSetTextAction() and hasText("Old tab")).performTextReplacement("Herdr core tab")
        rule.onNodeWithText("Save").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf(SessionRename(title = null, tabName = "Herdr core tab")), renamerWrites)

        // 2) herdr-core with reported rename = true: title + tab edit reaches API with both fields.
        renamerWrites.clear()
        rule.runOnIdle { currentSession = herdrCore.copy(sessionId = "hc-2") }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasText("Old tab")).performTextReplacement("Herdr core tab 2")
        rule.onNode(hasSetTextAction() and hasText("CLI session")).performTextReplacement("Herdr core CLI")
        rule.onNodeWithText("Save").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf(SessionRename(title = "Herdr core CLI", tabName = "Herdr core tab 2")), renamerWrites)

        // 3) Unknown future host with reported rename = true via AgentOperationsState fallback path.
        rule.runOnIdle {
            currentModel = modelWithOps
            currentSession = futureHost
        }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasText("Future old tab")).performTextReplacement("Future tab")
        rule.onNodeWithText("Save").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf(SessionRename(title = null, tabName = "Future tab")), opsWrites)

        // 4) rename = false hides tab input and direct ViewModel write rejects tabName.
        renamerWrites.clear()
        opsWrites.clear()
        rule.runOnIdle {
            currentModel = modelWithRenamer
            currentAbilities = blocked
            currentSession = herdrCore.copy(sessionId = "hc-3")
        }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasText("Old tab")).assertDoesNotExist()
        rule.runOnIdle {
            modelWithRenamer.rename(herdrCore, null, "Blocked tab", canRenameTab = herdrCore.canRenameTab(blocked))
            modelWithOps.rename(herdrCore, null, "Blocked tab", canRenameTab = herdrCore.canRenameTab(blocked))
        }
        rule.waitForIdle()
        assertTrue(renamerWrites.isEmpty())
        assertTrue(opsWrites.isEmpty())

        rule.runOnIdle {
            modelWithRenamer.rename(herdrCore, "CLI only", "Blocked tab", canRenameTab = herdrCore.canRenameTab(blocked))
            modelWithOps.rename(herdrCore, "CLI only", "Blocked tab", canRenameTab = herdrCore.canRenameTab(blocked))
        }
        rule.waitForIdle()
        assertEquals(listOf(SessionRename(title = "CLI only", tabName = null)), renamerWrites)
        assertEquals(listOf(SessionRename(title = "CLI only", tabName = null)), opsWrites)
    }

    private fun viewModelRecording(
        initialSessions: List<Session>,
        renames: MutableList<SessionRename>,
        withRenamer: Boolean,
    ): AgentsViewModel {
        val repo = object : SessionsRepository {
            override val sessions = MutableStateFlow(initialSessions)
            override val machines = MutableStateFlow(emptyList<Machine>())
            override suspend fun refresh() = Unit
        }
        val interactions = object : InteractionCenter {
            override val pending = MutableStateFlow(emptyList<Interaction>())
            override suspend fun refresh() = Unit
            override suspend fun resolve(id: String, resolution: Resolution) = Unit
        }
        val connection = object : HubConnection {
            override val state = MutableStateFlow(ConnectionState.Online)
            override val events = MutableSharedFlow<ServerEvent>()
            override fun reconnect() = Unit
            override fun send(message: JsonObject) = true
        }
        val sender = object : MessageSender {
            override val outbox = MutableStateFlow(emptyList<OutboxMessage>())
            override suspend fun send(session: SessionKey, text: String, clientMessageId: String, clearDraft: String?) = Unit
        }
        val store = object : DataStore<Preferences> {
            override val data = MutableStateFlow<Preferences>(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
                transform(data.value).also { data.value = it }
        }
        val hubPrefs = object : HubPreferences {
            override val preferences = MutableStateFlow(HubPreferencesSnapshot())
            override suspend fun refresh() = Unit
            override suspend fun togglePin(path: String, space: Boolean) = Unit
            override suspend fun toggleMute(path: String, space: Boolean) = Unit
            override suspend fun markSeen(session: SessionKey, version: String) = Unit
        }
        val ops = object : AgentOperations {
            override val scope = "fixture"
            override suspend fun pins() = AgentOperationPreferences()
            override suspend fun mutes() = AgentOperationPreferences()
            override suspend fun savePins(value: AgentOperationPreferences) = Unit
            override suspend fun saveMutes(value: AgentOperationPreferences) = Unit
            override suspend fun renameSession(key: SessionKey, title: String?, tabName: String?) {
                renames += SessionRename(title = title, tabName = tabName)
            }
            override suspend fun renameSpace(machineId: String, workspaceId: String, name: String) = Unit
            override suspend fun closeSession(key: SessionKey) = Unit
            override suspend fun attachSession(key: SessionKey) = Unit
            override suspend fun interruptSession(key: SessionKey) = Unit
            override suspend fun deleteSession(key: SessionKey) = Unit
            override suspend fun forkSession(key: SessionKey) = "forked"
        }
        val assistant = object : AssistantConversations {
            override val assistant = MutableStateFlow(AssistantSnapshot())
            override val pinned = MutableStateFlow(emptySet<SessionKey>())
            override suspend fun startConversation() = SessionKey("m1", "assistant")
            override suspend fun refresh() = Unit
        }
        val bindings = AgentsOperationsBindings(ops, assistant)
        val renamer = if (withRenamer) {
            AgentsSessionRenamer(
                object : AgentsWiring {
                    override val state = MutableStateFlow(AgentsWiringState(ops.scope, bindings))
                },
                repo,
            )
        } else null
        return AgentsViewModel(
            repository = repo,
            interactions = interactions,
            connection = connection,
            sender = sender,
            preferences = AgentsPreferences(store, hubPrefs),
            bindings = bindings,
            renamer = renamer,
        )
    }
}
