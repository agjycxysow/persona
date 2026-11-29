package persona.platform.shortcuts

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.glance.GlanceId
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import persona.core.contracts.FleetState
import persona.core.contracts.Interaction
import persona.core.contracts.Machine
import persona.core.contracts.Resolution
import persona.core.contracts.ServerEvent
import persona.core.contracts.Session
import persona.core.contracts.api.AssistantRepository
import persona.core.contracts.api.AssistantSnapshot
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.InteractionCenter
import persona.core.contracts.api.PairingRequest
import persona.core.contracts.api.PairingService
import persona.core.contracts.api.SessionsRepository
import persona.platform.notify.FleetFeed
import persona.platform.notify.FleetSource

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ConversationWidgetConfigureRefreshTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val pairingScope = "https://hub.example.test::node-1"

    @After
    fun tearDown() {
        ConversationWidgetPrefs.clearAll(context)
        MainChatWidgetStore.clear(context)
        context.getSharedPreferences("fleet", Context.MODE_PRIVATE).edit().clear().apply()
    }

    private class RuntimeHarness(
        context: Context,
        pairingScope: String,
        val runtimeScope: CoroutineScope,
        hooks: WidgetRefreshHooks,
    ) {
        private val pairedFlow = MutableStateFlow(true)
        private val connectionState = MutableStateFlow(ConnectionState.Online)
        private val pairing = object : PairingService {
            override val isPaired = pairedFlow
            override suspend fun restore() = Unit
            override suspend fun pair(request: PairingRequest) = Unit
            override suspend fun unpair() { pairedFlow.value = false }
        }
        private val connection = object : HubConnection {
            override val state = connectionState
            override val events = MutableSharedFlow<ServerEvent>()
            override fun reconnect() = Unit
            override fun send(message: JsonObject) = true
        }
        private val feed = FleetFeed(context, connection, pairing, object : FleetSource {
            override fun pairing(): String? = if (pairedFlow.value) pairingScope else null
            override suspend fun fetch() = FleetState()
        })
        private val sessions = object : SessionsRepository {
            override val machines = MutableStateFlow<List<Machine>>(emptyList())
            override val sessions = MutableStateFlow<List<Session>>(emptyList())
            override suspend fun refresh() = Unit
        }
        private val assistant = object : AssistantRepository {
            override val assistant = MutableStateFlow(AssistantSnapshot())
            override suspend fun refresh() = Unit
        }
        private val interactions = object : InteractionCenter {
            override val pending = MutableStateFlow<List<Interaction>>(emptyList())
            override suspend fun refresh() = Unit
            override suspend fun resolve(id: String, resolution: Resolution) = Unit
        }

        val runtime = SurfacesRuntime(
            context = context,
            fleet = feed,
            sessions = sessions,
            assistant = assistant,
            interactions = interactions,
            scope = runtimeScope,
            refreshHooks = hooks,
        )

        fun close() {
            runtimeScope.cancel()
            ReflectionHelpers.getField<CoroutineScope>(feed, "scope").cancel()
        }
    }

    @Test
    fun commitConfigurationSurvivesImmediateActivityScopeCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtimeScope = CoroutineScope(SupervisorJob() + dispatcher)
        val activityScope = CoroutineScope(SupervisorJob() + dispatcher)
        val gate = CompletableDeferred<Unit>()
        val updatedMainIds = mutableListOf<Int>()
        var refreshCompleted = false

        val harness = RuntimeHarness(
            context = context,
            pairingScope = pairingScope,
            runtimeScope = runtimeScope,
            hooks = WidgetRefreshHooks(
                resolveWidgetProviderClass = { _, _ -> MainChatWidgetReceiver::class.java.name },
                updateMainChatWidget = { _, id ->
                    updatedMainIds += id
                    gate.await()
                    refreshCompleted = true
                },
                updateAskPersonaWidget = { _, _ -> fail("Should not refresh AskPersonaWidget for MainChatWidget ID") },
            ),
        )
        try {
            val binding = ConversationWidgetBinding(
                pairing = pairingScope,
                machineId = "hub",
                sessionId = "chat-42",
                titleSnapshot = "Release Ops",
                kind = ConversationWidgetKind.Assistant,
            )
            var completedResult: Pair<Int, Intent>? = null
            commitWidgetConfiguration(
                context = context,
                appWidgetId = 77,
                binding = binding,
                activityScope = activityScope,
                refreshConfiguredWidget = harness.runtime::refreshConfiguredWidget,
            ) { code, intent ->
                completedResult = code to intent
            }
            runCurrent()

            assertEquals(binding, ConversationWidgetPrefs.read(context, 77, pairingScope))
            assertEquals(listOf(77), updatedMainIds)
            assertFalse(refreshCompleted)

            // Simulate Activity destruction immediately after selection.
            activityScope.cancel()
            runCurrent()

            // Background SurfacesRuntime job must survive Activity cancellation and finish rendering.
            gate.complete(Unit)
            runCurrent()
            assertTrue("Application-scoped widget refresh must finish after Activity cancellation", refreshCompleted)
            assertNull("Cancelled activityScope should not invoke onComplete", completedResult)
        } finally {
            activityScope.cancel()
            harness.close()
        }
    }

    @Test
    fun commitConfigurationAwaitsRefreshBeforeReturningResultOk() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtimeScope = CoroutineScope(SupervisorJob() + dispatcher)
        val activityScope = CoroutineScope(SupervisorJob() + dispatcher)
        val gate = CompletableDeferred<Unit>()
        var refreshCompleted = false

        val harness = RuntimeHarness(
            context = context,
            pairingScope = pairingScope,
            runtimeScope = runtimeScope,
            hooks = WidgetRefreshHooks(
                resolveWidgetProviderClass = { _, _ -> MainChatWidgetReceiver::class.java.name },
                updateMainChatWidget = { _, _ ->
                    gate.await()
                    refreshCompleted = true
                },
            ),
        )
        try {
            var resultCode: Int? = null
            var resultIntent: Intent? = null
            commitWidgetConfiguration(
                context = context,
                appWidgetId = 88,
                binding = ConversationWidgetBinding.main(pairingScope),
                activityScope = activityScope,
                refreshConfiguredWidget = harness.runtime::refreshConfiguredWidget,
            ) { code, intent ->
                resultCode = code
                resultIntent = intent
            }
            runCurrent()

            assertNull("Activity must wait for initial widget refresh before finishing", resultCode)

            gate.complete(Unit)
            runCurrent()

            assertTrue(refreshCompleted)
            assertEquals(Activity.RESULT_OK, resultCode)
            assertNotNull(resultIntent)
            assertEquals(
                88,
                resultIntent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID),
            )
        } finally {
            activityScope.cancel()
            harness.close()
        }
    }

    @Test
    fun commitConfigurationTimeoutReturnsResultOkWhileBackgroundRefreshContinues() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtimeScope = CoroutineScope(SupervisorJob() + dispatcher)
        val activityScope = CoroutineScope(SupervisorJob() + dispatcher)
        val gate = CompletableDeferred<Unit>()
        var refreshCompleted = false

        val harness = RuntimeHarness(
            context = context,
            pairingScope = pairingScope,
            runtimeScope = runtimeScope,
            hooks = WidgetRefreshHooks(
                resolveWidgetProviderClass = { _, _ -> MainChatWidgetReceiver::class.java.name },
                updateMainChatWidget = { _, _ ->
                    gate.await()
                    refreshCompleted = true
                },
            ),
        )
        try {
            var resultCode: Int? = null
            var resultWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            commitWidgetConfiguration(
                context = context,
                appWidgetId = 99,
                binding = ConversationWidgetBinding.main(pairingScope),
                activityScope = activityScope,
                refreshConfiguredWidget = harness.runtime::refreshConfiguredWidget,
            ) { code, intent ->
                resultCode = code
                resultWidgetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID,
                )
            }
            runCurrent()
            assertNull(resultCode)

            // Exceed the bounded configure wait; Activity must finish with RESULT_OK.
            advanceTimeBy(ConversationWidgetConfigureActivity.CONFIGURE_REFRESH_AWAIT_MILLIS + 1L)
            runCurrent()
            assertEquals(Activity.RESULT_OK, resultCode)
            assertEquals(99, resultWidgetId)
            assertFalse(refreshCompleted)

            // Activity finishes and cancels lifecycleScope, yet background refresh still completes.
            activityScope.cancel()
            gate.complete(Unit)
            runCurrent()
            assertTrue("Background refresh must still complete after timeout and Activity finish", refreshCompleted)
        } finally {
            activityScope.cancel()
            harness.close()
        }
    }

    @Test
    fun refreshConfiguredWidgetRoutesByProviderAndFallsBackToBothWhenUnknown() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtimeScope = CoroutineScope(SupervisorJob() + dispatcher)
        val mainCalls = mutableListOf<Int>()
        val askCalls = mutableListOf<Int>()
        var providerClass: String? = MainChatWidgetReceiver::class.java.name

        val harness = RuntimeHarness(
            context = context,
            pairingScope = pairingScope,
            runtimeScope = runtimeScope,
            hooks = WidgetRefreshHooks(
                resolveWidgetProviderClass = { _, _ -> providerClass },
                updateMainChatWidget = { _, id -> mainCalls += id },
                updateAskPersonaWidget = { _, id -> askCalls += id },
            ),
        )
        try {
            harness.runtime.refreshConfiguredWidget(10).join()
            assertEquals(listOf(10), mainCalls)
            assertTrue(askCalls.isEmpty())

            providerClass = AskPersonaWidgetReceiver::class.java.name
            harness.runtime.refreshConfiguredWidget(20).join()
            assertEquals(listOf(10), mainCalls)
            assertEquals(listOf(20), askCalls)

            providerClass = null
            harness.runtime.refreshConfiguredWidget(30).join()
            assertEquals(listOf(10, 30), mainCalls)
            assertEquals(listOf(20, 30), askCalls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun updateWidgetByIdBypassesHasPlacedGuardAndFallsBackToUpdateAllOnIllegalArgument() = runTest {
        // Robolectric has no placed widgets bound in AppWidgetManager, so hasPlacedAppWidgets is false.
        assertFalse(hasPlacedAppWidgets(context, MainChatWidgetReceiver::class.java))
        assertFalse(hasPlacedAppWidgets(context, AskPersonaWidgetReceiver::class.java))

        val fakeGlanceId = object : GlanceId {}
        var mainByIdTarget: GlanceId? = null
        var mainUpdateAllCount = 0
        MainChatWidget.updateWidgetInternal(
            context = context,
            appWidgetId = 501,
            resolveGlanceId = { _, id ->
                assertEquals(501, id)
                fakeGlanceId
            },
            updateById = { _, glanceId -> mainByIdTarget = glanceId },
            updateAll = { mainUpdateAllCount += 1 },
        )
        assertSame(fakeGlanceId, mainByIdTarget)
        assertEquals(0, mainUpdateAllCount)

        // IllegalArgumentException from getGlanceIdBy falls back to updateAll.
        var mainFallbackCount = 0
        MainChatWidget.updateWidgetInternal(
            context = context,
            appWidgetId = 502,
            resolveGlanceId = { _, _ -> throw IllegalArgumentException("Unmapped widget id") },
            updateById = { _, _ -> fail("Should fall back to updateAll") },
            updateAll = { mainFallbackCount += 1 },
        )
        assertEquals(1, mainFallbackCount)

        var askByIdTarget: GlanceId? = null
        var askUpdateAllCount = 0
        AskPersonaWidget.updateWidgetInternal(
            context = context,
            appWidgetId = 601,
            resolveGlanceId = { _, id ->
                assertEquals(601, id)
                fakeGlanceId
            },
            updateById = { _, glanceId -> askByIdTarget = glanceId },
            updateAll = { askUpdateAllCount += 1 },
        )
        assertSame(fakeGlanceId, askByIdTarget)
        assertEquals(0, askUpdateAllCount)

        var askFallbackCount = 0
        AskPersonaWidget.updateWidgetInternal(
            context = context,
            appWidgetId = 602,
            resolveGlanceId = { _, _ -> throw IllegalArgumentException("Unmapped widget id") },
            updateById = { _, _ -> fail("Should fall back to updateAll") },
            updateAll = { askFallbackCount += 1 },
        )
        assertEquals(1, askFallbackCount)
    }

    @Test
    fun widgetRefreshEntryPointsRethrowCancellationExceptionAndSuppressOtherErrors() = runTest {
        val fakeGlanceId = object : GlanceId {}

        suspend fun assertRethrowsCancellation(block: suspend () -> Unit) {
            try {
                block()
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected.
            }
        }

        assertRethrowsCancellation {
            MainChatWidget.updateWidgetInternal(
                context = context,
                appWidgetId = 1,
                resolveGlanceId = { _, _ -> throw CancellationException("cancelled") },
                updateById = { _, _ -> },
                updateAll = {},
            )
        }
        assertRethrowsCancellation {
            MainChatWidget.updateWidgetInternal(
                context = context,
                appWidgetId = 1,
                resolveGlanceId = { _, _ -> fakeGlanceId },
                updateById = { _, _ -> throw CancellationException("cancelled") },
                updateAll = {},
            )
        }
        assertRethrowsCancellation {
            MainChatWidget.refreshDataInternal(
                context = context,
                hasPlaced = { true },
                updateAll = { throw CancellationException("cancelled") },
            )
        }
        assertRethrowsCancellation {
            MainChatWidget.refreshAppearanceInternal(
                context = context,
                hasPlaced = { true },
                updateAll = { throw CancellationException("cancelled") },
            )
        }
        assertRethrowsCancellation {
            AskPersonaWidget.updateWidgetInternal(
                context = context,
                appWidgetId = 2,
                resolveGlanceId = { _, _ -> fakeGlanceId },
                updateById = { _, _ -> throw CancellationException("cancelled") },
                updateAll = {},
            )
        }
        assertRethrowsCancellation {
            AskPersonaWidget.refreshDataInternal(
                context = context,
                hasPlaced = { true },
                updateAll = { throw CancellationException("cancelled") },
            )
        }
        assertRethrowsCancellation {
            AskPersonaWidget.refreshAppearanceInternal(
                context = context,
                hasPlaced = { true },
                updateAll = { throw CancellationException("cancelled") },
            )
        }
        assertRethrowsCancellation {
            PersonaWidget.refreshDataInternal(
                context = context,
                hasPlaced = { true },
                updateAll = { throw CancellationException("cancelled") },
            )
        }
        assertRethrowsCancellation {
            PersonaWidget.refreshAppearanceInternal(
                context = context,
                hasPlaced = { true },
                updateAll = { throw CancellationException("cancelled") },
            )
        }

        // Non-cancellation failures are caught and logged without crashing callers.
        MainChatWidget.updateWidgetInternal(
            context = context,
            appWidgetId = 3,
            resolveGlanceId = { _, _ -> fakeGlanceId },
            updateById = { _, _ -> throw IllegalStateException("simulated failure") },
            updateAll = {},
        )
        AskPersonaWidget.refreshDataInternal(
            context = context,
            hasPlaced = { true },
            updateAll = { throw IllegalStateException("simulated failure") },
        )
        PersonaWidget.refreshDataInternal(
            context = context,
            hasPlaced = { true },
            updateAll = { throw IllegalStateException("simulated failure") },
        )
    }
}
