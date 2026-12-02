package persona.core.contracts

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import persona.core.contracts.api.AgentsDisplayGrouping
import persona.core.contracts.api.AgentsDisplayRowStyle
import persona.core.contracts.api.AgentsDisplaySettings
import persona.core.contracts.api.AgentsDisplaySort
import persona.core.contracts.api.SessionListPage
import persona.core.contracts.api.SpaceOrderRef

class AgentsDisplaySettingsContractTest {
    @Test fun decodesClosedWireEnumsNormalizesUnknownsAtBoundaryAndSupportsOlderHubs() {
        val full = JsonCodec.decodeFromString<AgentsDisplaySettings>(
            """{"show_botmux":true,"configured":true,"use_herdr_tab_name":true,"sort_by_activity":true,"show_filter":false,"botmux_owner_union_id":"","grouping":"todo","sort":"updated","row_style":"cards"}""",
        )
        assertTrue(full.showBotmux)
        assertTrue(full.configured)
        assertEquals(true, full.useHerdrTabName)
        assertEquals(true, full.sortByActivity)
        assertEquals(AgentsDisplayGrouping.Todo, full.grouping)
        assertEquals(AgentsDisplaySort.Updated, full.sort)
        assertEquals(AgentsDisplayRowStyle.Cards, full.rowStyle)
        assertTrue(full.groupingSupported)
        assertTrue(full.sortSupported)
        assertTrue(full.rowStyleSupported)
        assertEquals(full, JsonCodec.decodeFromString<AgentsDisplaySettings>(JsonCodec.encodeToString(full)))

        // Every closed wire value decodes to its enum constant and round-trips via wire.
        for (g in AgentsDisplayGrouping.entries) assertEquals(g, AgentsDisplayGrouping.fromWire(g.wire))
        for (s in AgentsDisplaySort.entries) assertEquals(s, AgentsDisplaySort.fromWire(s.wire))
        for (r in AgentsDisplayRowStyle.entries) assertEquals(r, AgentsDisplayRowStyle.fromWire(r.wire))

        // Empty "" and unknown future words normalize to null at the contract boundary while keeping *Supported=true.
        val fresh = JsonCodec.decodeFromString<AgentsDisplaySettings>(
            """{"show_botmux":true,"configured":false,"use_herdr_tab_name":false,"sort_by_activity":false,"grouping":"","sort":"","row_style":""}""",
        )
        assertNull(fresh.grouping)
        assertNull(fresh.sort)
        assertNull(fresh.rowStyle)
        assertTrue(fresh.groupingSupported)
        assertTrue(fresh.sortSupported)
        assertTrue(fresh.rowStyleSupported)
        assertEquals(false, fresh.sortByActivity)
        assertEquals(fresh, JsonCodec.decodeFromString<AgentsDisplaySettings>(JsonCodec.encodeToString(fresh)))

        val future = JsonCodec.decodeFromString<AgentsDisplaySettings>(
            """{"show_botmux":true,"configured":true,"sort_by_activity":true,"grouping":"future_group","sort":"alphabetical","row_style":"grid"}""",
        )
        assertNull(future.grouping)
        assertNull(future.sort)
        assertNull(future.rowStyle)
        assertTrue(future.groupingSupported)
        assertTrue(future.sortSupported)
        assertTrue(future.rowStyleSupported)
        assertEquals(true, future.sortByActivity)

        // Older hubs omitting the fields decode to null with *Supported=false.
        val older = JsonCodec.decodeFromString<AgentsDisplaySettings>(
            """{"show_botmux":false,"configured":true}""",
        )
        assertFalse(older.showBotmux)
        assertNull(older.useHerdrTabName)
        assertNull(older.sortByActivity)
        assertNull(older.grouping)
        assertNull(older.sort)
        assertNull(older.rowStyle)
        assertFalse(older.groupingSupported)
        assertFalse(older.sortSupported)
        assertFalse(older.rowStyleSupported)

        // Malformed non-string wire values never crash decoding.
        val malformed = JsonCodec.decodeFromString<AgentsDisplaySettings>(
            """{"show_botmux":true,"configured":true,"grouping":42,"sort":null,"row_style":[]}""",
        )
        assertNull(malformed.grouping)
        assertNull(malformed.sort)
        assertNull(malformed.rowStyle)
        assertFalse(malformed.groupingSupported)
        assertFalse(malformed.sortSupported)
        assertFalse(malformed.rowStyleSupported)
    }

    @Test fun decodesSessionListPageSpaceOrderAndToleratesUnexpectedShapes() {
        val valid = JsonCodec.decodeFromString<SessionListPage>(
            """{"sessions":[],"remove":[],"has_more":false,"revision":"r1","total":0,"space_order":[{"machine_id":"box","id":"c"},{"machine_id":"box","id":""}]}""",
        )
        assertEquals(listOf(SpaceOrderRef("box", "c"), SpaceOrderRef("box", "")), valid.spaceOrder)

        val empty = JsonCodec.decodeFromString<SessionListPage>(
            """{"sessions":[],"remove":[],"has_more":false,"revision":"r1","total":0,"space_order":[]}""",
        )
        assertEquals(emptyList<SpaceOrderRef>(), empty.spaceOrder)

        val absent = JsonCodec.decodeFromString<SessionListPage>(
            """{"sessions":[],"remove":[],"has_more":false,"revision":"r1","total":0}""",
        )
        assertNull(absent.spaceOrder)

        val malformedObject = JsonCodec.decodeFromString<SessionListPage>(
            """{"sessions":[],"remove":[],"has_more":false,"revision":"r1","total":0,"space_order":{"box":"c"}}""",
        )
        assertEquals("r1", malformedObject.revision)
        assertNull(malformedObject.spaceOrder)

        val malformedElement = JsonCodec.decodeFromString<SessionListPage>(
            """{"sessions":[],"remove":[],"has_more":false,"revision":"r1","total":0,"space_order":[{"machine_id":42,"id":"c"}]}""",
        )
        assertEquals("r1", malformedElement.revision)
        assertNull(malformedElement.spaceOrder)
    }

    @Test fun decodesSessionsListSpaceOrderHintTolerantly() {
        assertEquals(
            SessionsListEvent("r1", spaceOrder = true),
            ServerEvent.decode("""{"type":"sessions_list","revision":"r1","space_order":true}"""),
        )
        assertEquals(
            SessionsListEvent("r1", spaceOrder = false),
            ServerEvent.decode("""{"type":"sessions_list","revision":"r1","space_order":false}"""),
        )
        assertEquals(
            SessionsListEvent("r1", spaceOrder = false),
            ServerEvent.decode("""{"type":"sessions_list","revision":"r1"}"""),
        )
        assertEquals(
            SessionsListEvent("r1", spaceOrder = false),
            ServerEvent.decode("""{"type":"sessions_list","revision":"r1","space_order":"yes"}"""),
        )
        val encoded = JsonCodec.encodeToString<ServerEvent>(SessionsListEvent("r2", spaceOrder = true))
        assertEquals(SessionsListEvent("r2", spaceOrder = true), ServerEvent.decode(encoded))
    }
}
