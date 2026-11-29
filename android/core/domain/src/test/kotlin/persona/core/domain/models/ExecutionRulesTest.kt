package persona.core.domain.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.api.ChannelBinding
import persona.core.contracts.api.ChannelConfig
import persona.core.contracts.api.ChannelModel
import persona.core.contracts.api.ChannelSupply
import persona.core.contracts.api.CombinationVerdict
import persona.core.contracts.api.ExecutionCatalog
import persona.core.contracts.api.ExecutionSpec
import persona.core.contracts.api.LauncherAlias
import persona.core.contracts.api.MachineReadiness
import persona.core.contracts.api.RuntimeCapability

class ExecutionRulesTest {
    private val sampleCatalog = ExecutionCatalog(
        runtimes = listOf(
            RuntimeCapability("claude", protocols = listOf("anthropic_messages"), efforts = listOf("low", "medium", "high")),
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
            MachineReadiness("m2", name = "Linux", online = false, known = true, runtimes = listOf("claude"), channels = listOf("native:claude")),
        ),
        aliases = listOf(
            LauncherAlias("claude", ExecutionSpec(runtime = "claude", channel = "native:claude", model = "sonnet", effort = "high")),
            LauncherAlias("claude-gw", ExecutionSpec(runtime = "claude", channel = "gw", model = "sonnet", effort = "high")),
            LauncherAlias("codex-gw", ExecutionSpec(runtime = "codex", channel = "gw", model = "gpt-5", effort = "medium")),
        ),
        combinations = listOf(
            CombinationVerdict(
                spec = ExecutionSpec("claude", "native:claude", "sonnet", "high"),
                level = CombinationVerdict.LEVEL_ALLOWED,
                tier = CombinationVerdict.TIER_NATIVE,
                launcher = "claude",
                recommended = true,
            ),
            // Duplicate (sonnet, high) should be deduplicated
            CombinationVerdict(
                spec = ExecutionSpec("claude", "gw", "sonnet", "high"),
                level = CombinationVerdict.LEVEL_ALLOWED,
                tier = CombinationVerdict.TIER_NATIVE,
                launcher = "claude-gw",
                recommended = true,
            ),
            // Experimental bridge must be excluded from recommended picks
            CombinationVerdict(
                spec = ExecutionSpec("claude", "gw", "gemini-exp", "high"),
                level = CombinationVerdict.LEVEL_NOTICE,
                tier = CombinationVerdict.TIER_BRIDGED_EXPERIMENTAL,
                launcher = "claude-gw",
                recommended = true,
            ),
            // Blocked verdict must be excluded
            CombinationVerdict(
                spec = ExecutionSpec("codex", "gw", "blocked-model", "high"),
                level = CombinationVerdict.LEVEL_BLOCKED,
                launcher = "codex-gw",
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

    @Test
    fun recommendedPicksFiltersBlockedAndExperimentalAndDeduplicates() {
        val picks = ExecutionRules.recommendedPicks(sampleCatalog)
        assertEquals(2, picks.size)
        assertEquals("sonnet", picks[0].model)
        assertEquals("claude", picks[0].launcher)
        assertEquals("gpt-5", picks[1].model)
        assertEquals(listOf("sonnet", "gpt-5"), ExecutionRules.pickModels(picks))
        assertEquals(listOf("high"), ExecutionRules.pickEfforts(picks, "sonnet"))
        assertEquals("claude", ExecutionRules.choosePick(picks, "sonnet", "low")?.launcher)
    }

    @Test
    fun narrowSpecCascadesInvalidDownstreamDimensions() {
        val initial = ExecutionSpec(runtime = "claude", channel = "native:claude", model = "sonnet", effort = "low")
        // Switching runtime to codex drops native:claude channel (not valid for codex), keeps/clears incompatible effort
        val afterRuntime = ExecutionRules.narrowSpec(
            catalog = sampleCatalog,
            machine = "m1",
            spec = initial,
            runtimeChanged = true,
            runtime = "codex",
        )
        assertEquals("codex", afterRuntime.runtime)
        assertNull(afterRuntime.channel)
        assertNull(afterRuntime.effort) // codex supports medium/high, not low

        // Selecting channel gw on m1 with codex and invalid model clears model
        val afterChannel = ExecutionRules.narrowSpec(
            catalog = sampleCatalog,
            machine = "m1",
            spec = ExecutionSpec(runtime = "codex", channel = "gw", model = "unknown-model", effort = "medium"),
            channelChanged = true,
            channel = "gw",
        )
        assertNull(afterChannel.model)
        assertEquals("medium", afterChannel.effort)
    }

    @Test
    fun readinessAliasesAndChannelValidationWorkDeterministically() {
        val claudeReady = ExecutionRules.runtimeReadiness(sampleCatalog, "claude")
        assertEquals(1, claudeReady.online.size)
        assertEquals(1, claudeReady.offline.size)
        assertEquals(2, claudeReady.total)

        assertEquals("codex-gw", ExecutionRules.aliasFor(sampleCatalog, ExecutionSpec(runtime = "codex", channel = "gw")))
        assertEquals("Claude Sonnet", ExecutionRules.modelDisplayName(sampleCatalog, "sonnet"))
        assertEquals("Claude Code", ExecutionRules.runtimeLabel("claude"))
        assertEquals("Anthropic Messages", ExecutionRules.protocolLabel("anthropic_messages"))

        val valid = ChannelConfig(
            name = "team-gw_1",
            baseUrl = "https://gw.example",
            endpoints = listOf("anthropic_messages"),
            bindings = listOf(ChannelBinding(runtime = "claude", alias = "claude-gw")),
        )
        assertNull(ExecutionRules.validateChannelDraft(valid))
        assertEquals(ChannelDraftProblem.InvalidName, ExecutionRules.validateChannelDraft(valid.copy(name = "bad name!")))
        assertEquals(ChannelDraftProblem.MissingBaseUrl, ExecutionRules.validateChannelDraft(valid.copy(baseUrl = "  ")))
        assertEquals(ChannelDraftProblem.MissingEndpoints, ExecutionRules.validateChannelDraft(valid.copy(endpoints = emptyList())))
        assertEquals(ChannelDraftProblem.InvalidBindings, ExecutionRules.validateChannelDraft(valid.copy(bindings = listOf(ChannelBinding("claude", "")))))
        assertTrue(ExecutionRules.sameSpec(ExecutionSpec(" claude ", " ", "sonnet", null), ExecutionSpec("claude", null, "sonnet", "")))
    }
}
