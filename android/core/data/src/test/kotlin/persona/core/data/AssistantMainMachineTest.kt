package persona.core.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import persona.core.contracts.SessionKey

/** Main is opened on the computer it is routed to (`main_machine_id`), as on the web and iOS (#19434). */
class AssistantMainMachineTest {
    private fun assistant(machine: String, main: String, routed: String? = null): JsonObject = buildJsonObject {
        put("machine_id", machine)
        put("main", main)
        if (routed != null) put("main_machine_id", routed)
        put("conversations", buildJsonArray { })
    }

    @Test fun mainOnTheDefaultComputer() {
        assertEquals(SessionKey("hub", "m1"), mainSessionOf(assistant("hub", "m1")))
    }

    @Test fun mainRoutedToAnotherComputerOpensThere() {
        assertEquals(SessionKey("route-box", "m1"), mainSessionOf(assistant("hub", "m1", routed = "route-box")))
    }

    @Test fun anEmptyRouteFallsBackToTheDefaultComputer() {
        assertEquals(SessionKey("hub", "m1"), mainSessionOf(assistant("hub", "m1", routed = "")))
    }

    @Test fun noMainIsNoConversation() {
        assertNull(mainSessionOf(assistant("hub", "", routed = "route-box")))
    }
}
