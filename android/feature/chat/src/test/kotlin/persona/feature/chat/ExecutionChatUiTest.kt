package persona.feature.chat

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.ModelPick
import persona.core.contracts.Session
import persona.core.contracts.SessionKey
import persona.core.contracts.api.AgentLauncher
import persona.core.contracts.api.AgentModel
import persona.core.contracts.api.AssistantConfig
import persona.core.contracts.api.AssistantLaunchers
import persona.core.contracts.api.ChannelCatalogView
import persona.core.contracts.api.LauncherDefault
import persona.core.contracts.api.LauncherModels
import persona.core.contracts.api.ChannelConfig
import persona.core.contracts.api.ChannelModel
import persona.core.contracts.api.ChannelSupply
import persona.core.contracts.api.CombinationReason
import persona.core.contracts.api.CombinationVerdict
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionChannelDelete
import persona.core.contracts.api.ExecutionChannelMutation
import persona.core.contracts.api.ExecutionChannelRollback
import persona.core.contracts.api.ExecutionConfig
import persona.core.contracts.api.ExecutionSpec
import persona.core.contracts.api.LastGoodRestore
import persona.core.contracts.api.LastGoodSpec
import persona.core.contracts.api.LauncherAlias
import persona.core.contracts.api.MachineReadiness
import persona.core.contracts.api.RuntimeCapability
import persona.core.designsystem.AppStyle
import persona.core.designsystem.LocalHubFeatures
import persona.core.designsystem.ModelPillWidth
import persona.core.designsystem.PersonaTheme
import persona.core.domain.models.ExecutionRules
import persona.core.domain.models.PersonaModelPanel

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h900dp-xhdpi")
class ExecutionChatUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val sampleCatalog = ExecutionCatalog(
        runtimes = listOf(
            RuntimeCapability("claude", protocols = listOf("anthropic_messages"), efforts = listOf("low", "high")),
            RuntimeCapability("codex", protocols = listOf("openai_responses"), efforts = listOf("medium", "high")),
        ),
        channels = listOf(
            ChannelSupply(
                name = "native:claude",
                kind = "native",
                runtimes = listOf("claude"),
                models = listOf(ChannelModel("sonnet", name = "Claude Sonnet", efforts = listOf("low", "high"))),
            ),
            ChannelSupply(
                name = "gw",
                displayName = "Shared Gateway",
                kind = "managed",
                runtimes = listOf("claude", "codex"),
                models = listOf(
                    ChannelModel("sonnet", name = "Claude Sonnet", efforts = listOf("low", "high")),
                    ChannelModel("gpt-5", name = "GPT-5", efforts = listOf("medium", "high")),
                ),
            ),
        ),
        machines = listOf(
            MachineReadiness("m1", name = "Mac", online = true, known = true, runtimes = listOf("claude", "codex"), channels = listOf("native:claude", "gw")),
        ),
        aliases = listOf(
            LauncherAlias("claude", ExecutionSpec("claude", "native:claude", "sonnet", "high")),
            LauncherAlias("codex-gw", ExecutionSpec("codex", "gw", "gpt-5", "medium")),
        ),
        combinations = listOf(
            CombinationVerdict(
                spec = ExecutionSpec("claude", "native:claude", "sonnet", "high"),
                level = CombinationVerdict.LEVEL_ALLOWED,
                tier = CombinationVerdict.TIER_NATIVE,
                launcher = "claude",
                recommended = true,
            ),
            CombinationVerdict(
                spec = ExecutionSpec("codex", "gw", "gpt-5", "medium"),
                level = CombinationVerdict.LEVEL_ALLOWED,
                tier = CombinationVerdict.TIER_NATIVE,
                launcher = "codex-gw",
                recommended = true,
            ),
        ),
    )

    private fun fakeExecution(
        onValidate: (ExecutionSpec, String?) -> CombinationVerdict?,
    ): ExecutionConfig = object : ExecutionConfig {
        override suspend fun catalog(machine: String?): ExecutionCatalog = sampleCatalog
        override suspend fun validate(spec: ExecutionSpec, machine: String?): CombinationVerdict? = onValidate(spec, machine)
        override suspend fun channels(): ChannelCatalogView? = null
        override suspend fun saveChannel(config: ChannelConfig, revision: Long?) = ExecutionChannelMutation.Conflict
        override suspend fun deleteChannel(name: String, revision: Long?) = ExecutionChannelDelete.Conflict
        override suspend fun rollbackChannels(revision: Long?) = ExecutionChannelRollback.Conflict
    }

    @Test
    fun verdictNoteHandlesAllowedNoticeBridgeAndBlockedAlternatives() {
        var replaced: ExecutionSpec? = null
        val allowed = CombinationVerdict(level = CombinationVerdict.LEVEL_ALLOWED, recommended = true)
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                VerdictNote(verdict = allowed, catalog = sampleCatalog)
            }
        }
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithTag("verdict-blocked").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithTag("verdict-notice").fetchSemanticsNodes().size)

        val blocked = CombinationVerdict(
            level = CombinationVerdict.LEVEL_BLOCKED,
            reasons = listOf(CombinationReason("no_common_protocol", "channel", "Protocol mismatch")),
            alternatives = listOf(ExecutionSpec("codex", "gw", "gpt-5", "medium")),
        )
        rule.activityRule.scenario.recreate()
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                VerdictNote(verdict = blocked, catalog = sampleCatalog, onReplace = { replaced = it })
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("verdict-blocked").assertIsDisplayed()
        rule.onNodeWithText("Protocol mismatch").assertIsDisplayed()
        rule.onNodeWithTag("verdict-alternative-0").performClick()
        assertEquals("codex", replaced?.runtime)
        assertEquals("gw", replaced?.channel)
    }

    @Test
    fun verdictNoteShowsExperimentalBridgeBadge() {
        val notice = CombinationVerdict(
            level = CombinationVerdict.LEVEL_NOTICE,
            tier = CombinationVerdict.TIER_BRIDGED_EXPERIMENTAL,
            reasons = listOf(CombinationReason("bridged_experimental", "channel", "Runs through experimental bridge")),
        )
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                VerdictNote(verdict = notice, catalog = sampleCatalog)
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("verdict-notice").assertIsDisplayed()
        rule.onNodeWithTag("verdict-bridged-experimental").assertIsDisplayed()
        rule.onNodeWithText("Compatibility bridge (experimental)").assertIsDisplayed()
        rule.onNodeWithText("Runs through experimental bridge").assertIsDisplayed()
    }

    @Test
    fun simpleModelSheetSupportsTwoDimensionsAdvancedRestoreAndMore() {
        var applied: ModelPick? = null
        var moreClicks = 0
        var restoredPick: ModelPick? = null
        val notices = mutableListOf<String>()
        val picks = ExecutionRules.recommendedPicks(sampleCatalog)
        val session = Session(machineId = "m1", sessionId = "s1", launcher = "claude", rev = 1L)
        val api = object : persona.core.contracts.api.AssistantManagement {
            override suspend fun warm() = Unit
            override suspend fun endConversation(session: SessionKey) = Unit
            override suspend fun tasks() = emptyList<persona.core.contracts.api.ScheduledTask>()
            override suspend fun saveTask(task: persona.core.contracts.api.ScheduledTask) = task
            override suspend fun deleteTask(id: String) = Unit
            override suspend fun runTask(id: String) = SessionKey("m1", "s1")
            override suspend fun freshTask(id: String) = persona.core.contracts.api.ScheduledTask(id)
            override suspend fun runs() = emptyList<persona.core.contracts.api.Run>()
            override suspend fun notes() = persona.core.contracts.api.AssistantNotes()
            override suspend fun setNotes(text: String) = Unit
            override suspend fun memory() = emptyList<persona.core.contracts.api.MemoryFile>()
            override suspend fun saveMemory(name: String, content: String) = Unit
            override suspend fun deleteMemory(name: String) = Unit
            override suspend fun lastGoodModel(session: SessionKey) = LastGoodSpec(
                spec = ExecutionSpec("claude", "native:claude", "sonnet", "high"),
                launcher = "claude",
                machine = "m1",
                at = "2026-11-29T00:00:00Z",
            )
            override suspend fun restoreLastGoodModel(session: SessionKey) = LastGoodRestore(
                ok = true,
                modelPick = ModelPick(launcher = "claude", model = "sonnet", effort = "high", runtime = "claude", channel = "native:claude"),
            )
        }
        val exec = fakeExecution { spec, _ ->
            CombinationVerdict(spec = spec, level = CombinationVerdict.LEVEL_ALLOWED, launcher = "codex-gw", recommended = true)
        }
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                SimpleModelSheet(
                    catalog = sampleCatalog,
                    picks = picks,
                    machine = "m1",
                    current = ModelPick(launcher = "claude", model = "sonnet", effort = "high"),
                    keptSession = session,
                    management = api,
                    execution = exec,
                    onApply = { applied = it; true },
                    onRestored = { restoredPick = it },
                    onNotice = { notices += it },
                    onMore = { moreClicks++ },
                    onDismiss = {},
                    debounceMs = 0L,
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("sheet-model").assertIsDisplayed()
        rule.onNodeWithTag("sheet-effort").assertIsDisplayed()
        rule.onNodeWithTag("model-sheet-apply").assertIsNotEnabled()
        rule.onNodeWithTag("sheet-last-good").assertIsDisplayed()

        rule.onNodeWithTag("sheet-advanced").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("route-fields").assertIsDisplayed()

        rule.onNodeWithTag("model-sheet-more").performClick()
        assertEquals(1, moreClicks)

        rule.onNodeWithTag("sheet-restore").performClick()
        rule.waitForIdle()
        assertEquals("claude", restoredPick?.launcher)
        assertTrue(notices.any { it.contains("last working setup", ignoreCase = true) })
    }

    @Test
    fun executionCheckReportsBlockedAndAppliesAlternative() {
        var blockedFlag = false
        var picked: ModelPick? = null
        val exec = fakeExecution { _, _ ->
            CombinationVerdict(
                spec = ExecutionSpec("claude", "native:claude", "gpt-5"),
                level = CombinationVerdict.LEVEL_BLOCKED,
                reasons = listOf(CombinationReason("model_not_offered", "model", "Model not offered on native channel")),
                alternatives = listOf(ExecutionSpec("codex", "gw", "gpt-5", "medium")),
            )
        }
        rule.setContent {
            PersonaTheme(darkTheme = false, reduceMotion = true) {
                ExecutionCheck(
                    execution = exec,
                    machine = "m1",
                    launcher = "claude",
                    model = "gpt-5",
                    onBlocked = { blockedFlag = it },
                    onPick = { picked = it },
                    controlledCatalog = sampleCatalog,
                    debounceMs = 0L,
                )
            }
        }
        rule.waitForIdle()
        assertTrue(blockedFlag)
        rule.onNodeWithTag("verdict-blocked").assertIsDisplayed()
        rule.onNodeWithTag("verdict-alternative-0").performClick()
        assertEquals("codex-gw", picked?.launcher)
        assertEquals("codex", picked?.runtime)
        assertEquals("gw", picked?.channel)
        assertFalse(picked?.model.isNullOrBlank())
    }

    @Test
    fun glassPillSeedsSimpleModelSheetWithCanonicalModelIdWhenChangingEffort() {
        val opusCatalog = ExecutionCatalog(
            runtimes = listOf(
                RuntimeCapability("claude", protocols = listOf("anthropic_messages"), efforts = listOf("medium", "high")),
            ),
            channels = listOf(
                ChannelSupply(
                    name = "native:claude",
                    kind = "native",
                    runtimes = listOf("claude"),
                    models = listOf(
                        ChannelModel("sonnet", name = "Sonnet 4.5", efforts = listOf("medium", "high")),
                        ChannelModel("opus", name = "Opus 5.5", efforts = listOf("medium", "high")),
                    ),
                ),
            ),
            machines = listOf(
                MachineReadiness("m1", name = "Mac", online = true, known = true, runtimes = listOf("claude"), channels = listOf("native:claude")),
            ),
            aliases = listOf(
                LauncherAlias("claude", ExecutionSpec("claude", "native:claude")),
            ),
            combinations = listOf(
                CombinationVerdict(
                    spec = ExecutionSpec("claude", "native:claude", "sonnet", "medium"),
                    level = CombinationVerdict.LEVEL_ALLOWED,
                    tier = CombinationVerdict.TIER_NATIVE,
                    launcher = "claude",
                    recommended = true,
                ),
                CombinationVerdict(
                    spec = ExecutionSpec("claude", "native:claude", "opus", "medium"),
                    level = CombinationVerdict.LEVEL_ALLOWED,
                    tier = CombinationVerdict.TIER_NATIVE,
                    launcher = "claude",
                    recommended = true,
                ),
                CombinationVerdict(
                    spec = ExecutionSpec("claude", "native:claude", "opus", "high"),
                    level = CombinationVerdict.LEVEL_ALLOWED,
                    tier = CombinationVerdict.TIER_NATIVE,
                    launcher = "claude",
                    recommended = true,
                ),
            ),
        )
        var savedPick: ModelPick? = null
        val session = Session(
            machineId = "m1",
            sessionId = "main",
            assistant = true,
            agent = "claude",
            launcher = "claude",
            status = "idle",
            rev = 3L,
        )
        val api = object : persona.core.contracts.api.AssistantManagement {
            override suspend fun config() = AssistantConfig(machineId = "m1", launcher = "claude", main = "main")
            override suspend fun mainAssistantLauncherList(machineId: String, refresh: Boolean) = assistantLauncherList(machineId)
            override suspend fun assistantLauncherList(machineId: String, refresh: Boolean) = assistantLauncherList(machineId)
            override suspend fun assistantLauncherList(machineId: String) = AssistantLaunchers(
                launchers = listOf(AgentLauncher("claude", displayName = "Claude")),
                default = LauncherDefault("claude", "opus", "medium"),
            )
            override suspend fun launcherModels(machineId: String, launcher: String) = LauncherModels(
                "claude",
                listOf(
                    AgentModel("sonnet", "Sonnet 4.5", efforts = listOf("medium", "high")),
                    AgentModel("opus", "Opus 5.5", isDefault = true, efforts = listOf("medium", "high")),
                ),
            )
            override suspend fun setModelPick(session: SessionKey, pick: ModelPick): ModelPick {
                savedPick = pick
                return pick
            }
            override suspend fun clearModelPick(session: SessionKey) = Unit
            override suspend fun warm() = Unit
            override suspend fun endConversation(session: SessionKey) = Unit
            override suspend fun tasks() = emptyList<persona.core.contracts.api.ScheduledTask>()
            override suspend fun saveTask(task: persona.core.contracts.api.ScheduledTask) = task
            override suspend fun deleteTask(id: String) = Unit
            override suspend fun runTask(id: String) = SessionKey("m1", "main")
            override suspend fun freshTask(id: String) = persona.core.contracts.api.ScheduledTask(id)
            override suspend fun runs() = emptyList<persona.core.contracts.api.Run>()
            override suspend fun notes() = persona.core.contracts.api.AssistantNotes()
            override suspend fun setNotes(text: String) = Unit
            override suspend fun memory() = emptyList<persona.core.contracts.api.MemoryFile>()
            override suspend fun saveMemory(name: String, content: String) = Unit
            override suspend fun deleteMemory(name: String) = Unit
        }
        val exec = object : ExecutionConfig {
            override suspend fun catalog(machine: String?): ExecutionCatalog = opusCatalog
            override suspend fun validate(spec: ExecutionSpec, machine: String?): CombinationVerdict =
                CombinationVerdict(spec = spec, level = CombinationVerdict.LEVEL_ALLOWED, launcher = "claude", recommended = true)
            override suspend fun channels(): ChannelCatalogView? = null
            override suspend fun saveChannel(config: ChannelConfig, revision: Long?) = ExecutionChannelMutation.Conflict
            override suspend fun deleteChannel(name: String, revision: Long?) = ExecutionChannelDelete.Conflict
            override suspend fun rollbackChannels(revision: Long?) = ExecutionChannelRollback.Conflict
        }
        rule.setContent {
            CompositionLocalProvider(LocalHubFeatures provides setOf(PersonaModelPanel.MODEL_PICK)) {
                PersonaTheme(darkTheme = false, reduceMotion = true, style = AppStyle.Glass) {
                    Box {
                        PersonaModelPill(
                            session = session,
                            machineId = "m1",
                            management = api,
                            width = ModelPillWidth.Wide,
                            pagePick = null,
                            onPagePick = {},
                            onNotice = {},
                            execution = exec,
                        )
                    }
                }
            }
        }
        // Wait until the pill finishes reading models and displays the friendly label ("Opus 5.5") for canonical id "opus".
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasContentDescription("Opus 5.5", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("model-pill").assertContentDescriptionContains("Opus 5.5", substring = true).performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag("sheet-effort").fetchSemanticsNodes().isNotEmpty()
        }
        // Change only thinking effort ("Medium" -> "High") and apply.
        rule.onNodeWithTag("sheet-effort").performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("High").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("High").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("model-sheet-apply").assertIsEnabled().performClick()
        rule.waitUntil(5_000) { savedPick != null }

        assertEquals("claude", savedPick?.launcher)
        assertEquals("opus", savedPick?.model)
        assertNotEquals("Opus 5.5", savedPick?.model)
        assertEquals("high", savedPick?.effort)
        assertEquals("claude", savedPick?.runtime)
        assertEquals("native:claude", savedPick?.channel)
    }
}
