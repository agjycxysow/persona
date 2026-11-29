package persona.core.contracts.api

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.JsonCodec
import persona.core.contracts.ModelPick

class ExecutionConfigContractTest {
    @Test
    fun decodesCatalogAndVerdictIgnoringFutureFields() {
        val raw = """
            {
              "runtimes": [
                {"runtime":"claude","protocols":["anthropic_messages"],"effort_via":"cli_flag","efforts":["low","high"],"live_switch":["model","effort"],"managed":true,"future_flag":true}
              ],
              "channels": [
                {
                  "name":"gw","display_name":"Gateway","kind":"managed","runtimes":["claude"],
                  "endpoints":["anthropic_messages"],
                  "models":[{"canonical":"sonnet","name":"Sonnet","efforts":["low","high"],"default_effort":"high","context_window":200000}],
                  "aliases":["claude-gw"],
                  "model_policy":"fixed"
                }
              ],
              "machines": [
                {"machine":"m1","name":"Laptop","online":true,"known":true,"runtimes":["claude"],"channels":["gw"]}
              ],
              "aliases": [
                {"launcher":"claude-gw","spec":{"runtime":"claude","channel":"gw","model":"sonnet","effort":"high"}}
              ],
              "combinations": [
                {
                  "spec":{"runtime":"claude","channel":"gw","model":"sonnet","effort":"high"},
                  "level":"notice","tier":"bridged_experimental","protocol":"anthropic_messages",
                  "launcher":"claude-gw","recommended":false,
                  "reasons":[{"code":"bridged_experimental","dimension":"channel","text":"Experimental bridge"}],
                  "alternatives":[{"runtime":"claude","channel":"native:claude","model":"sonnet"}]
                }
              ]
            }
        """.trimIndent()
        val catalog = JsonCodec.decodeFromString<ExecutionCatalog>(raw)
        assertEquals(1, catalog.runtimes.size)
        assertEquals("claude", catalog.runtimes[0].runtime)
        assertEquals(listOf("model", "effort"), catalog.runtimes[0].liveSwitch)
        assertEquals("Gateway", catalog.channels[0].displayName)
        assertEquals(200000, catalog.channels[0].models[0].contextWindow)
        assertEquals(1, catalog.combinations.size)
        val verdict = catalog.combinations[0]
        assertTrue(verdict.isNotice)
        assertFalse(verdict.isBlocked)
        assertTrue(verdict.isBridgedExperimental)
        assertEquals(1, verdict.alternatives.size)
        assertEquals("native:claude", verdict.alternatives[0].channel)
    }

    @Test
    fun channelConfigWriteJsonOmitsReadOnlyFieldsAndBlankSecrets() {
        val channel = ChannelConfig(
            name = " gw ",
            displayName = "Gateway",
            baseUrl = "https://gw.example",
            apiKey = "   ",
            hasKey = true,
            keySource = "manual",
            keyFpShort = "abcd1234",
            headers = "",
            hasHeaders = true,
            endpoints = listOf("anthropic_messages"),
            bindings = listOf(ChannelBinding(runtime = "claude", alias = "claude-gw")),
            rev = "r1",
            updated = "2026-11-29T00:00:00Z",
        )
        val body = channel.toWriteJson(revision = 7L)
        assertEquals("gw", body["name"]?.jsonPrimitive?.content)
        assertEquals("7", body["revision"]?.jsonPrimitive?.content)
        assertNull(body["api_key"])
        assertNull(body["headers"])
        assertNull(body["has_key"])
        assertNull(body["has_headers"])
        assertNull(body["key_source"])
        assertNull(body["key_fp_short"])
        assertNull(body["rev"])
        assertNull(body["updated"])
        assertEquals(1, body["bindings"]?.jsonArray?.size)

        val withSecrets = channel.copy(apiKey = "sk-test", headers = "X-Test: 1").toWriteJson(revision = 8L)
        assertEquals("sk-test", withSecrets["api_key"]?.jsonPrimitive?.content)
        assertEquals("X-Test: 1", withSecrets["headers"]?.jsonPrimitive?.content)
    }

    @Test
    fun modelPickAndProfileTierRoundTripRuntimeAndChannel() {
        val pick = JsonCodec.decodeFromString<ModelPick>(
            """{"launcher":"claude-gw","model":"sonnet","effort":"high","runtime":"claude","channel":"gw"}""",
        )
        assertEquals("claude", pick.runtime)
        assertEquals("gw", pick.channel)
        assertEquals("ModelPick(launcher=team, model=sonnet, effort=null)", ModelPick("team", "sonnet", null).toString())
        assertEquals(
            "ModelPick(launcher=claude-gw, model=sonnet, effort=high, runtime=claude, channel=gw)",
            pick.toString(),
        )

        val tier = ModelProfileTier(launcher = "claude-gw", model = "sonnet", runtime = "claude", channel = "gw")
        val json = tier.toJson()
        assertEquals("claude", json["runtime"]?.jsonPrimitive?.content)
        assertEquals("gw", json["channel"]?.jsonPrimitive?.content)

        val alias = JsonCodec.decodeFromString<HubLauncher>(
            """{"name":"claude-gw","source":"persona","channel":"gw"}""",
        )
        assertTrue(alias.isChannelAlias)
        assertEquals("gw", alias.channel)
    }
}
