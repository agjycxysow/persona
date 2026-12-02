package persona.core.domain.counts

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.CountsViewFeature
import persona.core.contracts.CountsWireJson
import persona.core.contracts.api.HubManager
import persona.core.contracts.api.ManagerRoster
import persona.core.contracts.generated.CountsEpoch
import persona.core.contracts.generated.CountsView
import persona.core.contracts.generated.CountsViewCount
import persona.core.contracts.generated.CountsViewCounts
import persona.core.contracts.generated.CountsViewTotals

class CountsViewReducerTest {
    private data class KeptRow(val hub: String, val manager: String, val view: CountsView)

    private fun parseKeptRows(obj: JsonObject): List<KeptRow> =
        obj.getValue("kept").jsonArray.map { row ->
            val r = row.jsonObject
            KeptRow(
                hub = r.getValue("hub").jsonPrimitive.content,
                manager = r.getValue("manager").jsonPrimitive.content,
                view = CountsWireJson.decodeFromJsonElement(CountsView.serializer(), r.getValue("view")),
            )
        }

    private fun toMap(rows: List<KeptRow>): KeptCountsViews {
        val out = LinkedHashMap<String, MutableMap<String, CountsView>>()
        for (row in rows) {
            out.getOrPut(row.hub) { LinkedHashMap() }[row.manager] = row.view
        }
        return out
    }

    private fun toSortedRows(kept: KeptCountsViews): List<KeptRow> =
        kept.entries.flatMap { (hub, managers) ->
            managers.entries.map { (manager, view) -> KeptRow(hub, manager, view) }
        }.sortedWith(compareBy({ it.hub }, { it.manager }))

    private fun parseEvent(whenObj: JsonObject): CountsViewEvent {
        val hub = whenObj.getValue("hub").jsonPrimitive.content
        return when (val name = whenObj.getValue("event").jsonPrimitive.content) {
            "arrived" -> CountsViewEvent.Arrived(
                hub = hub,
                manager = whenObj.getValue("manager").jsonPrimitive.content,
                view = CountsWireJson.decodeFromJsonElement(CountsView.serializer(), whenObj.getValue("view")),
            )
            "arrivedEmpty" -> CountsViewEvent.ArrivedEmpty(hub, whenObj.getValue("manager").jsonPrimitive.content)
            "wentOffline" -> CountsViewEvent.WentOffline(hub, whenObj.getValue("manager").jsonPrimitive.content)
            "leftRoster" -> CountsViewEvent.LeftRoster(hub, whenObj.getValue("manager").jsonPrimitive.content)
            "unavailable" -> CountsViewEvent.Unavailable(hub, whenObj.getValue("manager").jsonPrimitive.content)
            "restarted" -> CountsViewEvent.Restarted(hub)
            "signedOut" -> CountsViewEvent.SignedOut(hub)
            "unsupported" -> CountsViewEvent.Unsupported(hub)
            else -> error("Unexpected fixture event: $name")
        }
    }

    @Test fun replaysEverySharedViewsJsonCaseIncludingTotals() {
        val root = File(System.getProperty("persona.repo.root"))
        val fixture = Json.parseToJsonElement(File(root, "spec/fixtures/counts/views.json").readText()).jsonObject
        val cases = fixture.getValue("cases").jsonArray
        assertTrue("views.json must have cases", cases.isNotEmpty())
        for (entry in cases) {
            val c = entry.jsonObject
            val name = c.getValue("name").jsonPrimitive.content
            val given = toMap(parseKeptRows(c.getValue("given").jsonObject))
            val event = parseEvent(c.getValue("when").jsonObject)
            val thenObj = c.getValue("then").jsonObject
            val expectedKept = parseKeptRows(thenObj).sortedWith(compareBy({ it.hub }, { it.manager }))
            val expectedTotals = thenObj.getValue("totals").jsonObject

            val actual = reduceCountsViews(given, event)
            assertEquals("kept views mismatch for $name", expectedKept, toSortedRows(actual))
            val actualTotals = CountsWireJson.encodeToJsonElement(CountsViewTotals.serializer(), sumKeptCountsTotals(actual))
            assertEquals("totals mismatch for $name", expectedTotals, actualTotals)
        }
    }

    private fun view(
        agents: Int? = 0,
        todos: Int? = null,
        persona: Int? = null,
        rev: Int = 1,
        epoch: String = "epoch",
    ): CountsView = CountsView(
        epoch = CountsEpoch(epoch),
        rev = rev,
        asOf = 1_795_593_605_000L,
        build = "1.0.0",
        counts = CountsViewCounts(
            agentsNeedsYou = agents?.let { CountsViewCount(n = it, more = it.takeIf { n -> n > 0 }) },
            todosNeedsYou = todos?.let { CountsViewCount(n = it, more = it.takeIf { n -> n > 0 }) },
            personaCards = persona?.let { CountsViewCount(n = it, more = it.takeIf { n -> n > 0 }) },
        ),
        totals = CountsViewTotals(
            agentsNeedsYou = agents,
            todosNeedsYou = todos,
            personaCards = persona,
        ),
    )

    @Test fun dropsUnavailableManagerAndUnsupportedHubWithoutTreatingNullAsZero() {
        val hub = "hub-a"
        val initial = mapOf(hub to mapOf("assistant" to view(agents = 2), "m-two" to view(agents = 3)))
        assertSame(initial, reduceCountsViews(initial, CountsViewEvent.ArrivedEmpty(hub, "assistant")))
        assertEquals(
            mapOf(hub to mapOf("m-two" to view(agents = 3))),
            reduceCountsViews(initial, CountsViewEvent.Unavailable(hub, "assistant")),
        )
        assertEquals(emptyMap<String, Map<String, CountsView>>(), reduceCountsViews(initial, CountsViewEvent.Unsupported(hub)))
    }

    @Test fun resolvesCanonicalCountsAcrossSingleAndMultiAssistantScopesWithFallback() {
        val hub = "hub-a"
        val features = setOf(CountsViewFeature)
        val roster = ManagerRoster(
            managers = listOf(
                HubManager("assistant", "Personal", online = true, isDefault = true, countsView = true),
                HubManager("m-two", "Work", online = true, countsView = true),
                HubManager("m-offline", "Laptop", online = false, countsView = null),
                HubManager("m-installing", "New", online = false, installing = "2026-12-01T10:00:00Z"),
            ),
            defaultId = "assistant",
        )
        val kept = mapOf(
            hub to mapOf(
                "assistant" to view(agents = 2, todos = 4, persona = 1),
                "m-two" to view(agents = 3, todos = 0, persona = 0),
                "m-offline" to view(agents = 5, todos = null, persona = 2),
            ),
        )

        // Unscoped sums every installed manager (offline with kept view included, installing excluded).
        assertEquals(10, agentsNeedsYouCount(kept, hub, features, roster))
        assertEquals(3, personaCardsCount(kept, hub, features, roster))
        // Offline manager omits todos_needs_you -> unscoped todos falls back as one number, scoped managers still resolve.
        assertNull(todosNeedsYouCount(kept, hub, features, roster))
        assertEquals(4, todosNeedsYouCount(kept, hub, features, roster, "assistant"))
        assertEquals(0, todosNeedsYouCount(kept, hub, features, roster, "m-two"))
        assertNull(todosNeedsYouCount(kept, hub, features, roster, "m-offline"))

        // Scoped single-manager counts.
        assertEquals(2, agentsNeedsYouCount(kept, hub, features, roster, "assistant"))
        assertEquals(3, agentsNeedsYouCount(kept, hub, features, roster, "m-two"))
        assertEquals(5, agentsNeedsYouCount(kept, hub, features, roster, "m-offline"))
        assertEquals(0, personaCardsCount(kept, hub, features, roster, "m-two"))

        // Old hub / missing roster / incapable online manager / missing kept view all select fallback (null).
        assertNull(agentsNeedsYouCount(kept, hub, emptySet(), roster))
        assertNull(agentsNeedsYouCount(kept, hub, features, null))
        val oldRoster = roster.copy(managers = roster.managers.map { if (it.id == "m-two") it.copy(countsView = null) else it })
        assertNull(agentsNeedsYouCount(kept, hub, features, oldRoster))
        assertNull(agentsNeedsYouCount(kept, hub, features, oldRoster, "m-two"))
        assertEquals(2, agentsNeedsYouCount(kept, hub, features, oldRoster, "assistant"))

        val partialKept = mapOf(hub to mapOf("assistant" to view(agents = 2)))
        assertNull(agentsNeedsYouCount(partialKept, hub, features, roster))
        assertEquals(2, agentsNeedsYouCount(partialKept, hub, features, roster, "assistant"))
    }

    @Test fun rosterReconciliationDropsRemovedAndIncapableOnlineManagersWhileKeepingOffline() {
        val hub = "hub-a"
        val initial = mapOf(
            hub to mapOf(
                "assistant" to view(agents = 2),
                "m-old" to view(agents = 3),
                "m-offline" to view(agents = 4),
                "m-gone" to view(agents = 5),
            ),
            "hub-b" to mapOf("assistant" to view(agents = 1)),
        )
        val roster = ManagerRoster(
            managers = listOf(
                HubManager("assistant", "Personal", online = true, isDefault = true, countsView = true),
                HubManager("m-old", "Old", online = true, countsView = null),
                HubManager("m-offline", "Offline", online = false, countsView = null),
            ),
            defaultId = "assistant",
        )
        val reconciled = reconcileCountsViewsWithRoster(initial, hub, setOf(CountsViewFeature), roster)
        assertEquals(setOf("assistant", "m-offline"), reconciled[hub]?.keys)
        assertEquals(setOf("assistant"), reconciled["hub-b"]?.keys)
    }
}
