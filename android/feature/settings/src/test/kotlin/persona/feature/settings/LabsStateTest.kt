package persona.feature.settings

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.api.ASSISTANT_CONFIGURATION_CONFLICT_CODE
import persona.core.contracts.api.AssistantConfig
import persona.core.contracts.api.AssistantConfigUpdate
import persona.core.contracts.api.HubCodedFailure

class LabsStateTest {
    private class FakeLabsApi(
        private var current: AssistantConfig,
        private val onUpdate: ((AssistantConfigUpdate) -> AssistantConfig)? = null,
    ) : LabsAssistantApi {
        var configCalls = 0
        val updates = mutableListOf<AssistantConfigUpdate>()

        fun setServerConfig(next: AssistantConfig) {
            current = next
        }

        override suspend fun config(): AssistantConfig {
            configCalls++
            return current
        }

        override suspend fun updateConfig(update: AssistantConfigUpdate): AssistantConfig {
            updates += update
            val next = onUpdate?.invoke(update) ?: current.copy(
                integrationsV2 = update.integrationsV2 ?: current.integrationsV2,
                todosV2 = update.todosV2 ?: current.todosV2,
                timelineHighlights = update.timelineHighlights ?: current.timelineHighlights,
                agentsHighlights = update.agentsHighlights ?: current.agentsHighlights,
            )
            current = next
            return next
        }
    }

    private class ConflictError(message: String = "setting changed") : Exception(message), HubCodedFailure {
        override val status: Int = 409
        override val code: String = ASSISTANT_CONFIGURATION_CONFLICT_CODE
    }

    @Test fun togglesEveryFlagWithExpectedCasAndSyncsImmediately() = runTest {
        val api = FakeLabsApi(
            AssistantConfig(
                manager = "assistant",
                integrationsV2 = true,
                todosV2 = true,
                timelineHighlights = false,
                agentsHighlights = false,
            ),
        )
        val synced = mutableListOf<Pair<AssistantConfig, Boolean>>()
        val controller = LabsController("assistant", api, onSynced = { cfg, fromWrite -> synced += cfg to fromWrite })

        controller.load()
        assertEquals(1, api.configCalls)
        assertEquals(1, synced.size)
        assertFalse(synced.last().second)

        controller.toggle(AssistantLabFlag.IntegrationsV2, false)
        assertEquals(AssistantConfigUpdate(integrationsV2 = false, expectedIntegrationsV2 = true), api.updates[0])
        assertEquals(false, controller.state.value.valueOf(AssistantLabFlag.IntegrationsV2))
        assertEquals(LabsNoticeKind.Info, controller.state.value.notice?.kind)
        assertEquals(R.string.settings_labs_saved, controller.state.value.notice?.messageRes)
        assertTrue(synced.last().second)
        assertEquals(false, synced.last().first.integrationsV2)

        controller.toggle(AssistantLabFlag.TodosV2, false)
        assertEquals(AssistantConfigUpdate(todosV2 = false, expectedTodosV2 = true), api.updates[1])
        assertEquals(false, controller.state.value.valueOf(AssistantLabFlag.TodosV2))

        controller.toggle(AssistantLabFlag.TimelineHighlights, true)
        assertEquals(AssistantConfigUpdate(timelineHighlights = true, expectedTimelineHighlights = false), api.updates[2])
        assertEquals(true, controller.state.value.valueOf(AssistantLabFlag.TimelineHighlights))

        controller.toggle(AssistantLabFlag.AgentsHighlights, true)
        assertEquals(AssistantConfigUpdate(agentsHighlights = true, expectedAgentsHighlights = false), api.updates[3])
        assertEquals(true, controller.state.value.valueOf(AssistantLabFlag.AgentsHighlights))
    }

    @Test fun conflict409AutoRefreshesAuthoritativeConfigAndShowsNonSilentNotice() = runTest {
        lateinit var api: FakeLabsApi
        api = FakeLabsApi(
            current = AssistantConfig(
                manager = "assistant",
                integrationsV2 = true,
                todosV2 = true,
                timelineHighlights = false,
                agentsHighlights = false,
            ),
            onUpdate = {
                // Another device already turned integrations_v2 off and agents_highlights on.
                api.setServerConfig(
                    AssistantConfig(
                        manager = "assistant",
                        integrationsV2 = false,
                        todosV2 = true,
                        timelineHighlights = false,
                        agentsHighlights = true,
                    ),
                )
                throw ConflictError("integrations_v2 setting changed")
            },
        )
        val synced = mutableListOf<AssistantConfig>()
        val controller = LabsController("assistant", api, onSynced = { cfg, _ -> synced += cfg })

        controller.load()
        assertEquals(1, api.configCalls)

        controller.toggle(AssistantLabFlag.IntegrationsV2, false)
        // Expected CAS was sent, 409 triggered automatic refresh, latest values synced, error notice surfaced.
        assertEquals(AssistantConfigUpdate(integrationsV2 = false, expectedIntegrationsV2 = true), api.updates.single())
        assertEquals(2, api.configCalls)
        assertEquals(false, controller.state.value.valueOf(AssistantLabFlag.IntegrationsV2))
        assertEquals(true, controller.state.value.valueOf(AssistantLabFlag.AgentsHighlights))
        assertTrue(controller.state.value.savingFlags.isEmpty())
        assertEquals(LabsNoticeKind.Error, controller.state.value.notice?.kind)
        assertEquals(R.string.settings_labs_conflict, controller.state.value.notice?.messageRes)
        assertEquals(true, synced.last().agentsHighlights)
    }

    @Test fun nonConflictFailureKeepsConfirmedValueAndShowsErrorNotice() = runTest {
        val api = FakeLabsApi(
            current = AssistantConfig(manager = "assistant", todosV2 = true),
            onUpdate = { throw IllegalStateException("hub offline") },
        )
        val controller = LabsController("assistant", api)
        controller.load()

        controller.toggle(AssistantLabFlag.TodosV2, false)
        assertEquals(true, controller.state.value.valueOf(AssistantLabFlag.TodosV2))
        assertTrue(controller.state.value.savingFlags.isEmpty())
        assertEquals(LabsNoticeKind.Error, controller.state.value.notice?.kind)
        assertEquals(R.string.settings_labs_save_failed, controller.state.value.notice?.messageRes)
        assertEquals("hub offline", controller.state.value.notice?.detail)
    }

    @Test fun olderHubNullFlagsNeverSendWrites() = runTest {
        val api = FakeLabsApi(AssistantConfig(manager = "assistant"))
        val controller = LabsController("assistant", api)
        controller.load()

        for (flag in AssistantLabFlag.entries) {
            assertNull(controller.state.value.valueOf(flag))
            controller.toggle(flag, true)
            controller.toggle(flag, false)
        }
        assertTrue(api.updates.isEmpty())
    }

    @Test fun demoNullApiPerformsZeroNetworkWork() = runTest {
        val controller = LabsController("assistant", api = null)
        controller.load()
        controller.toggle(AssistantLabFlag.IntegrationsV2, false)
        assertFalse(controller.state.value.loading)
        assertNull(controller.state.value.config)
        assertNull(controller.state.value.notice)
    }
}
