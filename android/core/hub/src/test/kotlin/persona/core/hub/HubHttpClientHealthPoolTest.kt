package persona.core.hub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HubHttpClientHealthPoolTest {
    @Test fun defaultHealthKeepAliveIsShorterThanHubIdleTimeout() {
        assertTrue(
            "health keep-alive should stay well below the hub's 120 s IdleTimeout",
            HubHttpClient.HEALTH_KEEP_ALIVE_MILLIS in 1_000L..60_000L,
        )
    }

    @Test fun healthProbeDoesNotPopulateMainConnectionPoolAndEvictsAfterKeepAlive() = runBlocking {
        LoopbackHub(hubId = "test-hub").use { hub ->
            HubHttpClient("test-hub", null, "test", healthKeepAliveMillis = 200L).use { http ->
                val health = http.health(hub.endpoint("lan"))
                assertEquals("test-hub", health.hubId)
                assertEquals("main pool should stay free of health-probe sockets", 0, http.client.connectionPool.connectionCount())
                eventually(millis = 3_000) { http.healthConnectionPool.connectionCount() == 0 }
            }
        }
    }

    @Test fun evictConnectionsClearsHealthPool() = runBlocking {
        LoopbackHub(hubId = "test-hub").use { hub ->
            HubHttpClient("test-hub", null, "test", healthKeepAliveMillis = 30_000L).use { http ->
                val health = http.health(hub.endpoint("lan"))
                assertEquals("test-hub", health.hubId)
                assertEquals(0, http.client.connectionPool.connectionCount())
                assertEquals(1, http.healthConnectionPool.connectionCount())

                http.evictConnections()
                eventually(millis = 3_000) { http.healthConnectionPool.connectionCount() == 0 }
            }
        }
    }
}
