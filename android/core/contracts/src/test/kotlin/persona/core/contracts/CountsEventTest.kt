package persona.core.contracts

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.api.HubManager
import persona.core.contracts.api.ManagerRoster
import persona.core.contracts.generated.CountsEpoch
import persona.core.contracts.generated.CountsView
import persona.core.contracts.generated.CountsViewCount
import persona.core.contracts.generated.CountsViewCounts
import persona.core.contracts.generated.CountsViewTotals

class CountsEventTest {
    @Test fun parsesEveryViewSampleThroughStrictValidator() {
        val root = File(System.getProperty("persona.repo.root"))
        val cases = Json.parseToJsonElement(File(root, "spec/fixtures/counts/view_samples.json").readText())
            .jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val viewEl = case.jsonObject.getValue("expected").jsonObject.getValue("view")
            val parsed = parseCountsView(viewEl)
            assertEquals(case.jsonObject.getValue("name").toString(), CountsWireJson.decodeFromJsonElement(CountsView.serializer(), viewEl), parsed)
        }
    }

    @Test fun decodesAndEncodesCountsEventWithViewAndNull() {
        val frame = """{"type":"counts","manager":"assistant","view":{"epoch":"b7e1c2a9","rev":0,"as_of":1795593605000,"build":"1.0.0","counts":{"agents_needs_you":{"n":0},"todos_needs_you":{"n":2,"more":2},"persona_cards":{"n":1}},"totals":{"agents_needs_you":0,"todos_needs_you":2,"persona_cards":1}}}"""
        val decoded = ServerEvent.decode(frame) as CountsEvent
        assertEquals("assistant", decoded.manager)
        val view = decoded.view!!
        assertEquals(CountsEpoch("b7e1c2a9"), view.epoch)
        assertEquals(0, view.rev)
        assertEquals(0, view.counts.agentsNeedsYou?.n)
        assertEquals(2, view.counts.todosNeedsYou?.n)
        assertEquals(1, view.counts.personaCards?.n)

        val encoded = JsonCodec.encodeToString(ServerEventSerializer, decoded)
        assertEquals(decoded, ServerEvent.decode(encoded))

        val emptyFrame = """{"type":"counts","manager":"m-laptop","view":null}"""
        val empty = ServerEvent.decode(emptyFrame) as CountsEvent
        assertEquals("m-laptop", empty.manager)
        assertNull(empty.view)
        assertEquals(empty, ServerEvent.decode(JsonCodec.encodeToString(ServerEventSerializer, empty)))
    }

    @Test fun dropsMalformedCountsFramesAndViews() {
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"","view":null}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","view":null}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"assistant"}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"assistant","view":{}}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"assistant","view":{"epoch":"","rev":1,"as_of":1,"build":"1.0","counts":{}}}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"assistant","view":{"epoch":"e1","rev":-1,"as_of":1,"build":"1.0","counts":{}}}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"assistant","view":{"epoch":"e1","rev":1,"as_of":1,"build":"1.0","counts":{"agents_needs_you":{"n":-1}}}}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"assistant","view":{"epoch":"e1","rev":1,"as_of":1,"build":"1.0","counts":{"todos_needs_you":{"n":"2"}}}}"""))
        assertNull(ServerEvent.decode("""{"type":"counts","manager":"assistant","view":{"epoch":"e1","rev":1,"as_of":1,"build":"1.0","counts":{"persona_cards":null}}}"""))
        assertNull(parseCountsView("null"))
    }

    @Test fun ignoresUnknownFutureCountIds() {
        val frame = """{"type":"counts","manager":"assistant","view":{"epoch":"e1","rev":1,"as_of":1,"build":"1.0","counts":{"agents_needs_you":{"n":2},"future_inbox":{"n":9}}}}"""
        val decoded = ServerEvent.decode(frame) as CountsEvent
        assertEquals(2, decoded.view?.counts?.agentsNeedsYou?.n)
        assertNull(decoded.view?.counts?.todosNeedsYou)
        assertNull(decoded.view?.counts?.personaCards)
    }

    @Test fun decodesHubManagerCountsViewFlag() {
        val roster = JsonCodec.decodeFromString<ManagerRoster>(
            """{"default":"assistant","managers":[{"id":"assistant","name":"Personal","online":true,"counts_view":true},{"id":"m-old","name":"Old","online":true},{"id":"m-off","name":"Offline","online":false}]}""",
        )
        assertEquals(true, roster.manager("assistant")?.countsView)
        assertNull(roster.manager("m-old")?.countsView)
        assertNull(roster.manager("m-off")?.countsView)
        assertEquals(HubManager("m-old", "Old", online = true), roster.manager("m-old"))
    }

    @Test fun countsWireJsonPreservesZeroDefaultsForRoundTrip() {
        val zero = CountsView(
            epoch = CountsEpoch("e0"),
            rev = 0,
            asOf = 0L,
            build = "",
            counts = CountsViewCounts(agentsNeedsYou = CountsViewCount(n = 0)),
            totals = CountsViewTotals(agentsNeedsYou = 0),
        )
        val encoded = CountsWireJson.encodeToString(CountsView.serializer(), zero)
        assertEquals(zero, parseCountsView(encoded))
    }
}
