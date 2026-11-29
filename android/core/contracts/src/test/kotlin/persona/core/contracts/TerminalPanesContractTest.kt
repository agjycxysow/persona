package persona.core.contracts

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.api.PaneAbilities
import persona.core.contracts.api.PaneHost
import persona.core.contracts.api.PanesResponse

class TerminalPanesContractTest {
    @Test fun decodesFullPartialEmptyAndLegacyAbilities() {
        val raw = """
            {
              "hosts": [
                {
                  "kind": "herdr",
                  "stream": true,
                  "control": true,
                  "new_tab": true,
                  "worktree": true,
                  "abilities": {
                    "rename": true,
                    "close_pane": true,
                    "split": true,
                    "close_tab": true,
                    "git": true,
                    "run_here": true
                  }
                },
                {
                  "kind": "orca",
                  "new_tab": true,
                  "worktree": true,
                  "abilities": {
                    "rename": true,
                    "split": true,
                    "close_tab": true
                  }
                },
                {
                  "kind": "herdr",
                  "abilities": {}
                },
                {
                  "kind": "orca",
                  "new_tab": true
                },
                {
                  "kind": "tern",
                  "abilities": null
                }
              ]
            }
        """.trimIndent()

        val decoded = JsonCodec.decodeFromString<PanesResponse>(raw)
        assertEquals(5, decoded.hosts.size)

        val full = decoded.hosts[0]
        assertTrue(full.worktree)
        assertEquals(
            PaneAbilities(rename = true, closePane = true, split = true, closeTab = true, git = true, runHere = true),
            full.abilities,
        )

        val partial = decoded.hosts[1]
        assertTrue(partial.worktree)
        assertEquals(
            PaneAbilities(rename = true, closePane = false, split = true, closeTab = true, git = false, runHere = false),
            partial.abilities,
        )

        val emptyObject = decoded.hosts[2]
        assertNotNull("empty {} must decode as non-null all-false PaneAbilities", emptyObject.abilities)
        assertEquals(PaneAbilities(), emptyObject.abilities)
        assertFalse(emptyObject.worktree)

        val legacyOmitted = decoded.hosts[3]
        assertNull("older node omitting abilities must decode as null", legacyOmitted.abilities)

        val explicitNull = decoded.hosts[4]
        assertNull("explicit null abilities must decode as null", explicitNull.abilities)
    }

    @Test fun roundTripsSnakeCaseWireFieldNames() {
        val host = PaneHost(
            kind = "orca",
            newTab = true,
            worktree = true,
            abilities = PaneAbilities(
                rename = true,
                closePane = true,
                split = false,
                closeTab = true,
                git = false,
                runHere = true,
            ),
        )
        val encoded = JsonCodec.encodeToString(PanesResponse(listOf(host)))
        assertTrue(encoded.contains("\"close_pane\":true"))
        assertTrue(encoded.contains("\"close_tab\":true"))
        assertTrue(encoded.contains("\"run_here\":true"))
        assertTrue(encoded.contains("\"worktree\":true"))
        assertEquals(PanesResponse(listOf(host)), JsonCodec.decodeFromString<PanesResponse>(encoded))
    }
}
