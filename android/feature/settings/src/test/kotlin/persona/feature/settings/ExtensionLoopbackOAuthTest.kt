package persona.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import persona.core.contracts.api.BindField
import persona.core.contracts.api.BindPrompt
import persona.core.contracts.api.ExtensionAuth
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

class ExtensionLoopbackOAuthTest {

    private data class HttpResult(
        val status: Int,
        val csp: String?,
        val noSniff: String?,
        val frameOptions: String?,
        val cacheControl: String?,
        val body: String,
    )

    private fun httpGet(url: String): HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5_000
            readTimeout = 5_000
            instanceFollowRedirects = false
        }
        return try {
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
            HttpResult(
                status = status,
                csp = conn.getHeaderField("Content-Security-Policy"),
                noSniff = conn.getHeaderField("X-Content-Type-Options"),
                frameOptions = conn.getHeaderField("X-Frame-Options"),
                cacheControl = conn.getHeaderField("Cache-Control"),
                body = body,
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun loopbackAuth() = ExtensionAuth(
        title = "Example OAuth",
        flows = listOf(ExtensionAuth.FlowLoopbackOAuth, ExtensionAuth.FlowSteps),
        state = ExtensionAuth.SignedOut,
    )

    @Test
    fun normalLoopbackFlowCompletesVerifiesCspAndReleasesPort() = runBlocking {
        val stepCalls = mutableListOf<Triple<String, Map<String, String>, String?>>()
        var openedUrl: String? = null
        var boundServer: ServerSocket? = null
        val browserOpened = CompletableDeferred<String>()

        val job = async(Dispatchers.Default) {
            ExtensionLoopbackOAuth.run(
                auth = loopbackAuth(),
                authStep = { step, values, callbackUrl ->
                    stepCalls.add(Triple(step, values, callbackUrl))
                    if (step.isEmpty()) {
                        BindPrompt(
                            step = "oauth",
                            kind = "loopback_oauth",
                            url = "https://accounts.example.com/authorize?redirect_uri=$callbackUrl&state=csrf-token-ok",
                            state = "csrf-token-ok",
                        )
                    } else {
                        assertEquals("oauth", step)
                        assertEquals("auth-code-999", values["code"])
                        assertEquals("csrf-token-ok", values["state"])
                        assertNull(callbackUrl)
                        BindPrompt(done = true, account = "me@example.com")
                    }
                },
                onPrompt = {},
                openBrowser = { url ->
                    openedUrl = url
                    browserOpened.complete(url)
                },
                timeoutMs = 10_000L,
                onServerBound = { boundServer = it },
            )
        }

        browserOpened.await()
        val cbUrl = stepCalls.first().third!!
        assertTrue("expected 127.0.0.1 callback url: $cbUrl", cbUrl.startsWith("http://127.0.0.1:") && cbUrl.endsWith("/callback"))
        assertTrue(openedUrl!!.startsWith("https://accounts.example.com/authorize"))

        // Browser favicon request is answered 404 with strict CSP without aborting the OAuth flow.
        val baseOrigin = cbUrl.removeSuffix("/callback")
        val favicon = httpGet("$baseOrigin/favicon.ico")
        assertEquals(404, favicon.status)
        assertEquals(ExtensionLoopbackOAuth.CSP_HEADER, favicon.csp)

        // Real callback with matching state and code succeeds with strict CSP and zero input reflection.
        val res = httpGet("$cbUrl?code=auth-code-999&state=csrf-token-ok")
        assertEquals(200, res.status)
        assertEquals(ExtensionLoopbackOAuth.CSP_HEADER, res.csp)
        assertEquals("nosniff", res.noSniff)
        assertEquals("DENY", res.frameOptions)
        assertEquals("no-store", res.cacheControl)
        assertFalse("response must not reflect authorization code", res.body.contains("auth-code-999"))
        assertFalse("response must not reflect state", res.body.contains("csrf-token-ok"))

        val outcome = job.await()
        assertTrue("expected Completed, got $outcome", outcome is ExtensionLoopbackOAuth.Outcome.Completed)
        val completed = outcome as ExtensionLoopbackOAuth.Outcome.Completed
        assertTrue(completed.prompt.done)
        assertEquals("me@example.com", completed.prompt.account)
        assertEquals(2, stepCalls.size)
        assertTrue("ServerSocket must be closed after completion", boundServer!!.isClosed)
    }

    @Test
    fun stateMismatchIsRejectedWithStaticCspAndNeverSubmitsCode() = runBlocking {
        val stepCalls = mutableListOf<Triple<String, Map<String, String>, String?>>()
        var boundServer: ServerSocket? = null
        val browserOpened = CompletableDeferred<Unit>()

        val job = async(Dispatchers.Default) {
            ExtensionLoopbackOAuth.run(
                auth = loopbackAuth(),
                authStep = { step, values, callbackUrl ->
                    stepCalls.add(Triple(step, values, callbackUrl))
                    BindPrompt(
                        step = "oauth",
                        kind = "loopback_oauth",
                        url = "https://accounts.example.com/authorize",
                        state = "expected-state",
                    )
                },
                onPrompt = {},
                openBrowser = { browserOpened.complete(Unit) },
                timeoutMs = 10_000L,
                onServerBound = { boundServer = it },
            )
        }

        browserOpened.await()
        val cbUrl = stepCalls.first().third!!
        val res = httpGet("$cbUrl?code=stolen-code&state=%3Cscript%3Eevil%3C/script%3E")
        assertEquals(400, res.status)
        assertEquals(ExtensionLoopbackOAuth.CSP_HEADER, res.csp)
        assertFalse(res.body.contains("<script>"))
        assertFalse(res.body.contains("stolen-code"))

        assertEquals(ExtensionLoopbackOAuth.Outcome.StateMismatch, job.await())
        assertEquals("second authStep must not be called on state mismatch", 1, stepCalls.size)
        assertTrue("ServerSocket must be closed after state mismatch", boundServer!!.isClosed)
    }

    @Test
    fun providerErrorCallbackReturnsProviderErrorWithZeroReflection() = runBlocking {
        val stepCalls = mutableListOf<Triple<String, Map<String, String>, String?>>()
        var boundServer: ServerSocket? = null
        val browserOpened = CompletableDeferred<Unit>()

        val job = async(Dispatchers.Default) {
            ExtensionLoopbackOAuth.run(
                auth = loopbackAuth(),
                authStep = { step, values, callbackUrl ->
                    stepCalls.add(Triple(step, values, callbackUrl))
                    BindPrompt(
                        step = "oauth",
                        kind = "loopback_oauth",
                        url = "https://accounts.example.com/authorize",
                        state = "state-err",
                    )
                },
                onPrompt = {},
                openBrowser = { browserOpened.complete(Unit) },
                timeoutMs = 10_000L,
                onServerBound = { boundServer = it },
            )
        }

        browserOpened.await()
        val cbUrl = stepCalls.first().third!!
        val res = httpGet("$cbUrl?error=access_denied&error_description=%3Cimg+onerror%3Dalert(1)%3E&state=state-err")
        assertEquals(400, res.status)
        assertEquals(ExtensionLoopbackOAuth.CSP_HEADER, res.csp)
        assertFalse(res.body.contains("access_denied"))
        assertFalse(res.body.contains("onerror"))

        assertEquals(ExtensionLoopbackOAuth.Outcome.ProviderError, job.await())
        assertEquals(1, stepCalls.size)
        assertTrue("ServerSocket must be closed after error callback", boundServer!!.isClosed)
    }

    @Test
    fun cancellationClosesServerSocketWithoutPortLeak() = runBlocking {
        var boundServer: ServerSocket? = null
        val browserOpened = CompletableDeferred<Unit>()
        var cancelledCaught = false

        val job = launch(Dispatchers.Default) {
            try {
                ExtensionLoopbackOAuth.run(
                    auth = loopbackAuth(),
                    authStep = { _, _, _ ->
                        BindPrompt(
                            step = "oauth",
                            kind = "loopback_oauth",
                            url = "https://accounts.example.com/authorize",
                            state = "state-cancel",
                        )
                    },
                    onPrompt = {},
                    openBrowser = { browserOpened.complete(Unit) },
                    timeoutMs = 60_000L,
                    onServerBound = { boundServer = it },
                )
            } catch (_: CancellationException) {
                cancelledCaught = true
                throw CancellationException("propagated")
            }
        }

        browserOpened.await()
        assertFalse("ServerSocket should be open while awaiting callback", boundServer!!.isClosed)
        job.cancel()
        job.join()
        assertTrue("CancellationException must propagate", cancelledCaught)
        assertTrue("ServerSocket must be closed immediately on cancel", boundServer!!.isClosed)
    }

    @Test
    fun timeoutClosesServerSocketWithoutPortLeak() = runBlocking {
        var boundServer: ServerSocket? = null
        val outcome = ExtensionLoopbackOAuth.run(
            auth = loopbackAuth(),
            authStep = { _, _, _ ->
                BindPrompt(
                    step = "oauth",
                    kind = "loopback_oauth",
                    url = "https://accounts.example.com/authorize",
                    state = "state-timeout",
                )
            },
            onPrompt = {},
            openBrowser = {},
            timeoutMs = 150L,
            onServerBound = { boundServer = it },
        )
        assertEquals(ExtensionLoopbackOAuth.Outcome.TimedOut, outcome)
        assertTrue("ServerSocket must be closed after timeout", boundServer!!.isClosed)
    }

    @Test
    fun legacyExtensionWithoutLoopbackFlowFallsBackWithoutBindingSocket() = runBlocking {
        var socketBound = false
        var authStepCalled = false
        val legacyAuth = ExtensionAuth(title = "Legacy", flows = null, state = ExtensionAuth.SignedOut)
        val outcome = ExtensionLoopbackOAuth.run(
            auth = legacyAuth,
            authStep = { _, _, _ ->
                authStepCalled = true
                BindPrompt(step = "code", fields = listOf(BindField("code", "Code")))
            },
            onPrompt = {},
            openBrowser = {},
            onServerBound = { socketBound = true },
        )
        assertEquals(ExtensionLoopbackOAuth.Outcome.FallbackToSteps, outcome)
        assertFalse("must not bind socket for legacy extension", socketBound)
        assertFalse("must let caller run normal steps without callback_url", authStepCalled)
    }

    @Test
    fun extensionReturningFallbackFieldsPromptClosesServerSocketImmediately() = runBlocking {
        var boundServer: ServerSocket? = null
        var browserOpened = false
        val fallbackPrompt = BindPrompt(
            step = "manual",
            url = "https://accounts.example.com/authorize",
            fields = listOf(BindField("code", "Code")),
        )
        val outcome = ExtensionLoopbackOAuth.run(
            auth = loopbackAuth(),
            authStep = { _, _, _ -> fallbackPrompt },
            onPrompt = {},
            openBrowser = { browserOpened = true },
            onServerBound = { boundServer = it },
        )
        assertEquals(ExtensionLoopbackOAuth.Outcome.PromptReturned(fallbackPrompt), outcome)
        assertFalse(browserOpened)
        assertTrue("ServerSocket must be closed when extension falls back to fields", boundServer!!.isClosed)
    }

    @Test
    fun unsafeUrlOrMissingStateReturnsInvalidPromptAndClosesSocket() = runBlocking {
        for (bad in listOf(
            BindPrompt(step = "oauth", kind = "loopback_oauth", url = "http://example.com/auth", state = "s1"),
            BindPrompt(step = "oauth", kind = "loopback_oauth", url = "https://accounts.example.com/auth", state = ""),
        )) {
            var boundServer: ServerSocket? = null
            var browserOpened = false
            val outcome = ExtensionLoopbackOAuth.run(
                auth = loopbackAuth(),
                authStep = { _, _, _ -> bad },
                onPrompt = {},
                openBrowser = { browserOpened = true },
                onServerBound = { boundServer = it },
            )
            assertEquals(ExtensionLoopbackOAuth.Outcome.InvalidPrompt, outcome)
            assertFalse(browserOpened)
            assertTrue(boundServer!!.isClosed)
        }
    }
}
