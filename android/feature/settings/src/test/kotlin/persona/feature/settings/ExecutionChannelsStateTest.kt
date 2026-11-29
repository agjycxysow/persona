package persona.feature.settings

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
import persona.core.contracts.api.RuntimeCapability
import persona.core.domain.models.ChannelDraftProblem

class ExecutionChannelsStateTest {
    private class FakeExecutionConfig : ExecutionConfig {
        var catalogResult: ExecutionCatalog? = ExecutionCatalog(
            runtimes = listOf(RuntimeCapability("claude", protocols = listOf("anthropic_messages"))),
        )
        var channelsResult: ChannelCatalogView? = ChannelCatalogView(
            revision = 4L,
            channels = listOf(
                ChannelConfig(
                    name = "gw",
                    displayName = "Gateway",
                    baseUrl = "https://gw.example",
                    hasKey = true,
                    endpoints = listOf("anthropic_messages"),
                    bindings = listOf(ChannelBinding("claude", "claude-gw")),
                ),
            ),
            rollbacks = listOf(ChannelRevision(3L, "2026-11-29T00:00:00Z", "save", "gw", listOf("gw"))),
        )
        var saveResult: ExecutionChannelMutation = ExecutionChannelMutation.Saved(5L, null)
        var deleteResult: ExecutionChannelDelete = ExecutionChannelDelete.Deleted(6L)
        var rollbackResult: ExecutionChannelRollback = ExecutionChannelRollback.RolledBack(7L)
        var lastSavedConfig: ChannelConfig? = null
        var lastSavedRevision: Long? = null
        var lastDeleted: Pair<String, Long?>? = null
        var lastRollbackRevision: Long? = null
        var channelReads = 0

        override suspend fun catalog(machine: String?): ExecutionCatalog? = catalogResult
        override suspend fun validate(spec: ExecutionSpec, machine: String?): CombinationVerdict? = null
        override suspend fun channels(): ChannelCatalogView? {
            channelReads++
            return channelsResult
        }
        override suspend fun saveChannel(config: ChannelConfig, revision: Long?): ExecutionChannelMutation {
            lastSavedConfig = config
            lastSavedRevision = revision
            return saveResult
        }
        override suspend fun deleteChannel(name: String, revision: Long?): ExecutionChannelDelete {
            lastDeleted = name to revision
            return deleteResult
        }
        override suspend fun rollbackChannels(revision: Long?): ExecutionChannelRollback {
            lastRollbackRevision = revision
            return rollbackResult
        }
    }

    @Test
    fun olderHub404MarksUnsupportedWithoutError() = runTest {
        val fake = FakeExecutionConfig().apply {
            catalogResult = null
            channelsResult = null
        }
        val model = ExecutionChannelsModel(fake)
        model.load()
        assertTrue(model.state.value.channelsUnsupported)
        assertTrue(model.state.value.catalogUnsupported)
        assertNull(model.state.value.channelsError)
        assertNull(model.state.value.catalogError)
    }

    @Test
    fun saveValidatesBeforeRequestAndHandles409Conflict() = runTest {
        val fake = FakeExecutionConfig()
        val model = ExecutionChannelsModel(fake)
        model.load()
        assertEquals(1, fake.channelReads)

        val invalid = model.save(ChannelConfig(name = "bad name", baseUrl = "https://gw.example"))
        assertEquals(ExecutionChannelSaveOutcome.ValidationFailed(ChannelDraftProblem.InvalidName), invalid)
        assertNull(fake.lastSavedConfig)

        val valid = ChannelConfig(
            name = "gw",
            baseUrl = "https://gw.example",
            endpoints = listOf("anthropic_messages"),
            bindings = listOf(ChannelBinding("claude", "claude-gw")),
        )
        fake.saveResult = ExecutionChannelMutation.Conflict
        val conflict = model.save(valid)
        assertEquals(ExecutionChannelSaveOutcome.Conflict, conflict)
        assertTrue(model.state.value.conflict)
        assertEquals(4L, fake.lastSavedRevision)
        assertEquals(2, fake.channelReads)

        fake.saveResult = ExecutionChannelMutation.Saved(5L, valid)
        val saved = model.save(valid)
        assertEquals(ExecutionChannelSaveOutcome.Saved("gw"), saved)
        assertFalse(model.state.value.conflict)
    }

    @Test
    fun deleteAndRollbackForwardRevisionAndReload() = runTest {
        val fake = FakeExecutionConfig()
        val model = ExecutionChannelsModel(fake)
        model.load()

        assertTrue(model.delete("gw"))
        assertEquals("gw" to 4L, fake.lastDeleted)

        assertTrue(model.rollback(3L))
        assertEquals(3L, fake.lastRollbackRevision)

        fake.rollbackResult = ExecutionChannelRollback.Conflict
        assertFalse(model.rollback(null))
        assertTrue(model.state.value.conflict)
    }
}
