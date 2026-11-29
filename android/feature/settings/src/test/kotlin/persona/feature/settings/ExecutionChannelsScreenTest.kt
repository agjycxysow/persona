package persona.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.Machine
import persona.core.contracts.api.ChannelBinding
import persona.core.contracts.api.ChannelCatalogView
import persona.core.contracts.api.ChannelConfig
import persona.core.contracts.api.ChannelRevision
import persona.core.contracts.api.CombinationVerdict
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionChannelDelete
import persona.core.contracts.api.ExecutionChannelMutation
import persona.core.contracts.api.ExecutionChannelRollback
import persona.core.contracts.api.ExecutionConfig
import persona.core.contracts.api.ExecutionSpec
import persona.core.contracts.api.HubLauncher
import persona.core.contracts.api.MachineReadiness
import persona.core.contracts.api.NewProvider
import persona.core.contracts.api.ProviderPreset
import persona.core.contracts.api.ProviderSetup
import persona.core.contracts.api.RuntimeCapability
import persona.core.designsystem.PersonaTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h900dp-xhdpi")
class ExecutionChannelsScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val sampleCatalog = ExecutionCatalog(
        runtimes = listOf(
            RuntimeCapability(
                runtime = "claude",
                protocols = listOf("anthropic_messages"),
                efforts = listOf("low", "high"),
                liveSwitch = listOf("model", "effort"),
                managed = true,
            ),
        ),
        machines = listOf(
            MachineReadiness("m1", name = "Studio", online = true, known = true, runtimes = listOf("claude")),
            MachineReadiness("m2", name = "Desk", online = false, known = true, runtimes = listOf("claude")),
        ),
    )

    private val sampleChannels = ChannelCatalogView(
        revision = 2L,
        channels = listOf(
            ChannelConfig(
                name = "gw",
                displayName = "Shared Gateway",
                baseUrl = "https://gw.example",
                hasKey = true,
                hasHeaders = true,
                endpoints = listOf("anthropic_messages"),
                bindings = listOf(ChannelBinding("claude", "claude-gw")),
                share = "all",
            ),
        ),
        rollbacks = listOf(
            ChannelRevision(1L, "2026-11-29T00:00:00Z", "save", "gw", listOf("gw")),
        ),
    )

    private fun fakeExecution(
        onSave: (ChannelConfig, Long?) -> ExecutionChannelMutation = { _, _ -> ExecutionChannelMutation.Saved(3L, null) },
        onRollback: (Long?) -> ExecutionChannelRollback = { ExecutionChannelRollback.RolledBack(3L) },
    ): ExecutionConfig = object : ExecutionConfig {
        override suspend fun catalog(machine: String?): ExecutionCatalog = sampleCatalog
        override suspend fun validate(spec: ExecutionSpec, machine: String?): CombinationVerdict? = null
        override suspend fun channels(): ChannelCatalogView = sampleChannels
        override suspend fun saveChannel(config: ChannelConfig, revision: Long?) = onSave(config, revision)
        override suspend fun deleteChannel(name: String, revision: Long?) = ExecutionChannelDelete.Deleted(3L)
        override suspend fun rollbackChannels(revision: Long?) = onRollback(revision)
    }

    @Test
    fun runtimesPageDisplaysCapabilitiesAndMachineReadiness() {
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                RuntimesPage(execution = fakeExecution(), onBack = {})
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("runtime-row-claude").assertIsDisplayed()
        rule.onNodeWithText("Claude Code").assertIsDisplayed()
        rule.onNodeWithText("Ready on 1 of 2").assertIsDisplayed()
        rule.onNodeWithText("Speaks: Anthropic Messages").assertIsDisplayed()
        rule.onNodeWithText("Studio").assertIsDisplayed()
        rule.onNodeWithText("Desk · offline").assertIsDisplayed()
    }

    @Test
    fun channelsScreenListsChannelMetadataAndHandlesConflictInEditor() {
        var rolledBackTo: Long? = -1L
        val api = fakeExecution(
            onSave = { _, _ -> ExecutionChannelMutation.Conflict },
            onRollback = { rev ->
                rolledBackTo = rev
                ExecutionChannelRollback.RolledBack(3L)
            },
        )
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                ExecutionChannelsScreen(
                    execution = api,
                    machines = listOf(Machine(id = "m1", name = "Studio", online = true)),
                    onBack = {},
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("channel-row-gw").assertIsDisplayed()
        rule.onNodeWithText("Shared Gateway").assertIsDisplayed()
        rule.onNodeWithText("Key saved").assertIsDisplayed()
        rule.onNodeWithText("Headers saved").assertIsDisplayed()
        rule.onNodeWithText("Claude Code · claude-gw").assertIsDisplayed()

        rule.onNodeWithText("Go back here").performClick()
        rule.waitForIdle()
        assertEquals(1L, rolledBackTo)

        rule.onNodeWithTag("channel-edit-gw").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("channel-save").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("channel-editor-error").assertIsDisplayed()
        rule.onNodeWithText("Close and see the latest").assertIsDisplayed()
    }

    @Test
    fun providerDetailPageShowsReadOnlyAliasNoticeAndHidesDelete() {
        var openedChannel: String? = null
        val alias = HubLauncher(
            name = "claude-gw",
            source = "persona",
            baseUrl = "https://gw.example",
            channel = "gw",
            hasKey = true,
        )
        val providers = object : ProviderSetup {
            override suspend fun presets(): List<ProviderPreset> = emptyList()
            override suspend fun add(provider: NewProvider) = Unit
            override suspend fun launcher(name: String): HubLauncher = alias
        }
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                ProviderDetailPage(
                    providers = providers,
                    name = "claude-gw",
                    machines = emptyList(),
                    onBack = {},
                    onEditInChannels = { openedChannel = it },
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("provider-channel-alias-note").assertIsDisplayed()
        rule.onNodeWithText("Edit in Channels").performClick()
        assertEquals("gw", openedChannel)
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasText("Delete provider")).fetchSemanticsNodes().size)
    }
}
