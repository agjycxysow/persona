package persona.feature.settings

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation3.runtime.NavKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.Machine
import persona.core.contracts.ServerEvent
import persona.core.contracts.Session
import persona.core.contracts.api.AppUpdate
import persona.core.contracts.api.AppUpdates
import persona.core.contracts.api.AssistantManagerChoice
import persona.core.contracts.api.AssistantRepository
import persona.core.contracts.api.AssistantSnapshot
import persona.core.contracts.api.BindPrompt
import persona.core.contracts.api.ChannelChange
import persona.core.contracts.api.ChannelDetail
import persona.core.contracts.api.ChannelManagement
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.CurrentAssistant
import persona.core.contracts.api.ExtensionAuth
import persona.core.contracts.api.ExtensionListing
import persona.core.contracts.api.ExtensionUpgrade
import persona.core.contracts.api.HubChannel
import persona.core.contracts.api.HubConnection
import persona.core.contracts.api.HubConnector
import persona.core.contracts.api.HubExtension
import persona.core.contracts.api.HubSent
import persona.core.contracts.api.LarkStatus
import persona.core.contracts.api.MailAccount
import persona.core.contracts.api.PairingRequest
import persona.core.contracts.api.PairingService
import persona.core.contracts.api.SUBSCRIPTIONS_UI
import persona.core.contracts.api.SentItem
import persona.core.contracts.api.SentPage
import persona.core.contracts.api.SessionsRepository
import persona.core.contracts.api.SubscriptionSummaryLine
import persona.core.designsystem.AppStyle
import persona.core.designsystem.AppStyleStore
import persona.core.designsystem.LocalAppStyleStore
import persona.core.designsystem.LocalLarkFeatures
import persona.core.designsystem.LocalMailAccess
import persona.core.designsystem.MailAccess
import persona.core.designsystem.PersonaTheme
import persona.core.contracts.LarkFeatures
import persona.core.navigation.ChannelRoute
import persona.core.navigation.ConnectorRoute
import persona.core.navigation.ExtensionCatalogRoute
import persona.core.navigation.ExtensionMarketRoute
import persona.core.navigation.ExtensionRoute
import persona.core.navigation.ExtensionUiRoute
import persona.core.navigation.SettingsPage
import persona.core.navigation.SettingsPageRoute
import java.util.Locale

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h2400dp-xhdpi")
class IntegrationsUnifiedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @After fun reset() = AssistantManagerChoice.reset()

    private class FakeAssistantRepo(initial: AssistantSnapshot) : AssistantRepository {
        val state = MutableStateFlow(initial)
        override val assistant: StateFlow<AssistantSnapshot> = state
        var refreshes = 0
        override suspend fun refresh() { refreshes++ }
    }

    private class FakeChannels(private val items: List<HubChannel>) : ChannelManagement {
        override val available = MutableStateFlow(true)
        override val conversations = flowOf(emptyList<Session>())
        override suspend fun channels() = items
        override suspend fun channel(id: String) = ChannelDetail(items.first { it.id == id })
        override suspend fun update(id: String, change: ChannelChange) = channel(id)
        override suspend fun bind(id: String, step: String?, values: Map<String, String>?) = BindPrompt(done = true)
        override suspend fun unbind(id: String) = channel(id)
        override suspend fun test(id: String) = Unit
    }

    private class FakeConnectors(
        private val hubConnectors: List<HubConnector>,
        private val accounts: List<MailAccount> = emptyList(),
        private val lark: LarkStatus = LarkStatus(),
    ) : ConnectorsApiStub() {
        override suspend fun connectors(all: Boolean) = hubConnectors
        override suspend fun mailAccounts() = accounts
        override suspend fun larkStatus() = lark
    }

    private class FakeExtensions(
        private val items: List<HubExtension>,
        private val markets: Boolean = true,
        private val inboxSources: Boolean = true,
        private val subscriptions: List<SubscriptionSummaryLine> = emptyList(),
    ) : ExtensionApiStub() {
        override val inboxSourcesAvailable = MutableStateFlow(inboxSources)
        override val subscriptionsAvailable = MutableStateFlow(subscriptions.isNotEmpty())
        override suspend fun subscriptionSummary() = subscriptions
        override suspend fun listing() = ExtensionListing(items, canInstall = true, markets = markets)
        override suspend fun extensions() = items
    }

    private class FakeSent : HubSent {
        override suspend fun page(before: Long?, limit: Int?, connector: String?): SentPage = SentPage(emptyList(), null)
        override suspend fun recall(id: Long): SentItem? = null
    }

    private fun baseServices(
        assistant: AssistantRepository? = null,
        channels: ChannelManagement? = null,
        connectors: ConnectorsApiStub? = null,
        extensions: ExtensionApiStub? = null,
        sent: HubSent? = null,
        demo: Boolean = false,
    ) = SettingsServices(
        pairing = object : PairingService {
            override val isPaired = MutableStateFlow(true)
            override suspend fun pair(request: PairingRequest) = Unit
            override suspend fun unpair() = Unit
        },
        connection = object : HubConnection {
            override val state = MutableStateFlow(ConnectionState.Online)
            override val events = MutableSharedFlow<ServerEvent>()
            override fun reconnect() = Unit
            override fun send(message: JsonObject) = false
        },
        sessions = object : SessionsRepository {
            override val machines = MutableStateFlow(emptyList<Machine>())
            override val sessions = MutableStateFlow(emptyList<Session>())
            override suspend fun refresh() = Unit
        },
        updates = object : AppUpdates { override suspend fun check(): AppUpdate? = null },
        demo = demo,
        channels = channels,
        connectors = connectors,
        extensions = extensions,
        sent = sent,
        assistant = assistant,
    )

    @Test fun resolveIntegrationsV2HonorsModernTrueFalseOlderHubAndManagerMatch() {
        assertFalse(resolveIntegrationsV2(null, "assistant"))
        assertFalse(resolveIntegrationsV2(AssistantSnapshot(managerId = "assistant", integrationsV2 = null), "assistant"))
        assertFalse(resolveIntegrationsV2(AssistantSnapshot(managerId = "assistant", integrationsV2 = false), "assistant"))
        assertTrue(resolveIntegrationsV2(AssistantSnapshot(managerId = "assistant", integrationsV2 = true), "assistant"))
        assertFalse(resolveIntegrationsV2(AssistantSnapshot(managerId = "assistant", integrationsV2 = true), "work"))
        assertFalse(resolveIntegrationsV2(AssistantSnapshot(managerId = "assistant", integrationsV2 = true), "assistant", demo = true))
    }

    @Test fun catalogDeduplicatesMultiCapabilityExtensionsAndSeparatesFaultsFromCalmUnconfigured() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val snapshot = buildIntegrationCatalog(
            res = res,
            input = IntegrationCatalogInput(
                channels = listOf(
                    HubChannel("persona-app", "Persona Apps", "app", "builtin", installed = true, enabled = true, state = "connected"),
                    HubChannel("feishu-bot", "Feishu Bot", "im", "builtin", installed = true, enabled = true, state = "error", error = "Token expired"),
                    HubChannel("larkx-im", "Lark Gateway", "im", "plugin", extension = "larkx", installed = true, enabled = true, state = "connected"),
                    HubChannel("wechat-market", "WeChat", "im", "market", extension = "wechat", market = "official", state = "not_installed"),
                ),
                extensions = listOf(
                    HubExtension(
                        id = "larkx",
                        name = "Lark Suite",
                        kind = "connectors",
                        status = "running",
                        source = "installed",
                        enabled = true,
                        contributes = mapOf("channels" to listOf("larkx-im"), "connectors" to listOf("larkx")),
                    ),
                    HubExtension(
                        id = "notion-sync",
                        name = "Notion",
                        kind = "connectors",
                        status = "needs_setup",
                        source = "installed",
                        enabled = true,
                        contributes = mapOf("connectors" to listOf("notion")),
                    ),
                    HubExtension(
                        id = "voice-pack",
                        name = "Voice Pack",
                        kind = "voice",
                        status = "running",
                        source = "installed",
                        enabled = true,
                        upgrade = ExtensionUpgrade(id = "voice-pack", market = "official", state = "needs_permission"),
                    ),
                    HubExtension(
                        id = "theme-nord",
                        name = "Nord Theme",
                        kind = "themes",
                        status = "running",
                        source = "installed",
                        enabled = true,
                        contributes = mapOf("themes" to listOf("nord")),
                    ),
                    HubExtension(
                        id = "other-ext",
                        name = "Work Only",
                        kind = "tools",
                        status = "running",
                        source = "installed",
                        enabled = true,
                        manager = "work",
                    ),
                ),
                connectors = listOf(
                    HubConnector(id = "larkx", name = "Lark Connector", status = "ok", enabled = true),
                    HubConnector(id = "github", name = "GitHub", status = "not_configured", enabled = false),
                ),
                mailAccounts = listOf(MailAccount(id = "m1", email = "user@example.com", status = "error", error = "IMAP timeout")),
                mailAccess = MailAccess.Live,
                larkChats = false,
                phonePermissionsOn = 0,
                assistant = CurrentAssistant(),
                owner = null,
            ),
        )

        // larkx channel + larkx connector + larkx extension collapse into ONE deduplicated item.
        val larkItems = snapshot.items.filter { it.title == "Lark Suite" || it.title == "Lark Gateway" || it.title == "Lark Connector" }
        assertEquals(1, larkItems.size)
        val lark = larkItems.single()
        assertEquals(setOf(IntegrationCapability.Channels, IntegrationCapability.Data), lark.capabilities)
        assertEquals(IntegrationGroup.InUse, lark.group)
        assertEquals(IntegrationDestination.Extension("larkx", null), lark.destination)

        // Other assistant's extension is filtered out.
        assertTrue(snapshot.items.none { it.title == "Work Only" })

        // Needs attention contains only real operational faults (Feishu Bot error, Mail error, Voice Pack needs_permission).
        val attentionTitles = snapshot.filteredItems(IntegrationFilter.Attention).map { it.title }.toSet()
        assertEquals(setOf("Feishu Bot", "Mail", "Voice Pack"), attentionTitles)
        assertEquals(3, snapshot.attentionCount)

        // Unconfigured optional items (Notion needs_setup, GitHub not_configured, Phone 0 permissions, Persona Apps, WeChat market)
        // stay calm in Off & built-in, NEVER in Needs attention.
        val availableTitles = snapshot.sections(IntegrationFilter.All)
            .first { it.group == IntegrationGroup.Available }
            .items.map { it.title }.toSet()
        assertTrue("Notion" in availableTitles)
        assertTrue("GitHub" in availableTitles)
        assertTrue("Persona Apps" in availableTitles)
        assertTrue("WeChat" in availableTitles)
        assertFalse("Notion" in attentionTitles)
        assertFalse("GitHub" in attentionTitles)

        // Capability filters match accurately.
        assertTrue("Lark Suite" in snapshot.filteredItems(IntegrationFilter.Channels).map { it.title })
        assertTrue("Lark Suite" in snapshot.filteredItems(IntegrationFilter.Data).map { it.title })
        assertTrue("Nord Theme" in snapshot.filteredItems(IntegrationFilter.Tools).map { it.title })
        assertEquals(IntegrationDestination.MarketExtension("official", "wechat", null),
            snapshot.items.first { it.title == "WeChat" }.destination)
    }

    @Test fun settingsHomeCollapsesFourEntriesWhenEnabledAndRollsBackLiveWhenDisabled() {
        val repo = FakeAssistantRepo(AssistantSnapshot(managerId = "assistant", integrationsV2 = true))
        val services = baseServices(assistant = repo)
        val opened = mutableListOf<SettingsPage>()
        val navigated = mutableListOf<NavKey>()
        val store = AppStyleStore(rule.activity)

        rule.setContent {
            CompositionLocalProvider(LocalAppStyleStore provides store) {
                PersonaTheme(reduceMotion = true) {
                    SettingsHomePage(
                        services = services, query = "", onQuery = {},
                        extensionsAvailable = true, inboxSources = true, extensionSummary = "2 active",
                        channelsAvailable = true, channelList = emptyList(), knowledgeSelectionAvailable = false,
                        connection = ConnectionState.Online, translationValue = null, hubUpdateStatus = null,
                        updateValue = null, selected = null,
                        onOpen = { opened += it }, onNavigate = { navigated += it },
                        onClose = null, onDemo = null, onExitDemo = null, footer = {},
                    )
                }
            }
        }
        rule.waitForIdle()

        // Unified mode: 4 legacy entries collapse into Integrations & Extensions.
        rule.onNodeWithText("Integrations & Extensions").assertExists()
        listOf("Connectors", "Inbox Sources", "Extensions", "Channels").forEach { label ->
            assertEquals("Expected $label collapsed under integrations_v2=true", 0, rule.onAllNodesWithText(label).fetchSemanticsNodes().size)
        }
        assertTrue("SettingsHomePage should trigger assistant refresh", repo.refreshes >= 1)

        rule.onNodeWithText("Integrations & Extensions").performClick()
        assertEquals(listOf(SettingsPage.Integrations), opened)

        // Live rollback to integrations_v2=false immediately restores all four legacy rows.
        repo.state.value = AssistantSnapshot(managerId = "assistant", integrationsV2 = false)
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Integrations & Extensions").fetchSemanticsNodes().size)
        listOf("Connectors", "Inbox Sources", "Extensions", "Channels").forEach { label ->
            assertEquals("Expected $label restored under integrations_v2=false", 1, rule.onAllNodesWithText(label).fetchSemanticsNodes().size)
        }

        // Older hub omitting integrations_v2 (null) keeps legacy layout.
        repo.state.value = AssistantSnapshot(managerId = "assistant", integrationsV2 = null)
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Integrations & Extensions").fetchSemanticsNodes().size)
        rule.onNodeWithText("Connectors").assertExists()
    }

    @Test fun settingsHomeTwoPaneHighlightAndSearchWorkInUnifiedMode() {
        val integrationsRow = SettingsPageRoute(SettingsPage.Integrations)
        listOf(
            SettingsPageRoute(SettingsPage.Integrations),
            SettingsPageRoute(SettingsPage.Connectors),
            SettingsPageRoute(SettingsPage.Channels),
            SettingsPageRoute(SettingsPage.Extensions),
            SettingsPageRoute(SettingsPage.Mail),
            SettingsPageRoute(SettingsPage.Sent),
            ChannelRoute("wechat"),
            ConnectorRoute("github"),
            ExtensionRoute("larkx"),
            ExtensionMarketRoute,
            ExtensionCatalogRoute("official", "wechat"),
            ExtensionUiRoute(SUBSCRIPTIONS_UI, "pages", "Inbox Sources"),
        ).forEach { child ->
            assertTrue("$child should highlight Integrations in two-pane mode", settingsHomeEntrySelected(integrationsRow, child, searching = false))
        }
        assertFalse(settingsHomeEntrySelected(integrationsRow, SettingsPageRoute(SettingsPage.Appearance), searching = false))
        assertFalse(settingsHomeEntrySelected(integrationsRow, ChannelRoute("wechat"), searching = true))

        // Search under integrations_v2=true finds both unified Integrations & Extensions and direct child routes.
        var query by mutableStateOf("")
        val opened = mutableListOf<SettingsPage>()
        val navigated = mutableListOf<NavKey>()
        val repo = FakeAssistantRepo(AssistantSnapshot(managerId = "assistant", integrationsV2 = true))
        val services = baseServices(assistant = repo)
        rule.setContent {
            PersonaTheme(reduceMotion = true) {
                SettingsHomePage(
                    services = services, query = query, onQuery = { query = it },
                    extensionsAvailable = true, inboxSources = true, extensionSummary = null,
                    channelsAvailable = true, channelList = emptyList(), knowledgeSelectionAvailable = false,
                    connection = ConnectionState.Online, translationValue = null, hubUpdateStatus = null,
                    updateValue = null, selected = null,
                    onOpen = { opened += it }, onNavigate = { navigated += it },
                    onClose = null, onDemo = null, onExitDemo = null, footer = {},
                )
            }
        }
        for (term in listOf("channels", "extensions", "connectors", "inbox sources", "market")) {
            query = term
            rule.waitForIdle()
            assertTrue("Query '$term' should match Integrations & Extensions",
                rule.onAllNodesWithText("Integrations & Extensions").fetchSemanticsNodes().isNotEmpty())
        }
        query = "market"
        rule.waitForIdle()
        rule.onNodeWithText("Extension market").performClick()
        assertEquals(listOf<NavKey>(ExtensionMarketRoute), navigated)
    }

    @Test fun unifiedIntegrationsPageRendersGroupsFiltersAndDrillsIntoExistingScreens() {
        val channels = FakeChannels(
            listOf(
                HubChannel("feishu-bot", "Feishu Bot", "im", "builtin", installed = true, enabled = true, state = "error", error = "Auth expired"),
                HubChannel("wechat", "WeChat", "im", "market", extension = "wechat-ext", market = "official", state = "not_installed"),
            ),
        )
        val connectors = FakeConnectors(
            hubConnectors = listOf(HubConnector(id = "github", name = "GitHub", status = "ok", account = "octocat", enabled = true)),
        )
        val extensions = FakeExtensions(
            items = listOf(
                HubExtension(id = "theme-nord", name = "Nord Theme", kind = "themes", status = "running", source = "installed", enabled = true),
            ),
            markets = true,
            inboxSources = true,
            subscriptions = listOf(SubscriptionSummaryLine(connector = "github", on = 2, failing = 0)),
        )
        val services = baseServices(
            channels = channels,
            connectors = connectors,
            extensions = extensions,
            sent = FakeSent(),
        )
        val openedDestinations = mutableListOf<IntegrationDestination>()
        val navigated = mutableListOf<NavKey>()
        val openedPages = mutableListOf<SettingsPage>()

        rule.setContent {
            CompositionLocalProvider(
                LocalMailAccess provides MailAccess.StoredOnly,
                LocalLarkFeatures provides LarkFeatures(chats = false, moments = false),
            ) {
                PersonaTheme(reduceMotion = true) {
                    IntegrationsPage(
                        services = services,
                        mine = services,
                        assistant = CurrentAssistant(),
                        owner = null,
                        channelService = channels,
                        mailAccess = MailAccess.StoredOnly,
                        channelsAvailable = true,
                        extensionsAvailable = true,
                        inboxSources = true,
                        phonePermissionsOn = 0,
                        connection = ConnectionState.Online,
                        slots = null,
                        slotsState = ExtensionSlotsState(),
                        slotCards = emptyList(),
                        detailKey = null,
                        onBack = {},
                        onOpenDestination = { openedDestinations += it },
                        onNavigate = { navigated += it },
                        onOpenPage = { openedPages += it },
                    )
                }
            }
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Feishu Bot").fetchSemanticsNodes().isNotEmpty() }

        // Groups and quick shortcuts appear.
        assertTrue(rule.onAllNodesWithText("Needs attention").fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithText("In use").assertExists()
        rule.onNodeWithText("Off & built-in").assertExists()
        rule.onNodeWithText("Inbox Sources").assertExists()
        rule.onNodeWithText("Extension market").assertExists()
        rule.onNodeWithText("Records sent as you").assertExists()

        // Drill-downs dispatch exact existing routes.
        rule.onNodeWithText("Feishu Bot").performClick()
        rule.onNodeWithText("GitHub").performClick()
        rule.onNodeWithText("Nord Theme").performClick()
        rule.onNodeWithText("WeChat").performClick()
        assertEquals(
            listOf(
                IntegrationDestination.Channel("feishu-bot"),
                IntegrationDestination.Connector("github", null),
                IntegrationDestination.Extension("theme-nord", null),
                IntegrationDestination.MarketExtension("official", "wechat-ext", null),
            ),
            openedDestinations,
        )

        rule.onNodeWithText("Inbox Sources").performClick()
        rule.onNodeWithText("Extension market").performClick()
        assertEquals(
            listOf<NavKey>(
                ExtensionUiRoute(SUBSCRIPTIONS_UI, "pages", "Inbox Sources"),
                ExtensionMarketRoute,
            ),
            navigated,
        )

        rule.onNodeWithText("Records sent as you").performClick()
        assertEquals(listOf(SettingsPage.Sent), openedPages)

        // Capability filtering narrows the list cleanly.
        rule.onNodeWithText("Tools & appearance").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Nord Theme").assertExists()
        assertEquals(0, rule.onAllNodesWithText("GitHub").fetchSemanticsNodes().size)
    }

    @Test fun unifiedIntegrationsPageRendersAcrossAllThreeStylesLightAndDark() {
        var style by mutableStateOf(AppStyle.Glass)
        var dark by mutableStateOf(false)
        val services = baseServices(demo = true)
        rule.setContent {
            PersonaTheme(darkTheme = dark, reduceMotion = true, style = style) {
                IntegrationsPage(
                    services = services,
                    mine = services,
                    assistant = CurrentAssistant(),
                    owner = null,
                    channelService = null,
                    mailAccess = MailAccess.StoredOnly,
                    channelsAvailable = false,
                    extensionsAvailable = false,
                    inboxSources = false,
                    phonePermissionsOn = 0,
                    connection = ConnectionState.Online,
                    slots = null,
                    slotsState = ExtensionSlotsState(),
                    slotCards = emptyList(),
                    detailKey = null,
                    onBack = {},
                    onOpenDestination = {},
                    onNavigate = {},
                    onOpenPage = {},
                )
            }
        }
        for (s in AppStyle.entries) {
            for (d in listOf(false, true)) {
                style = s
                dark = d
                rule.waitForIdle()
                rule.onNodeWithText("Integrations & Extensions").assertExists()
            }
        }
    }

    @Test fun triLocaleIntegrationResourcesMatchAcrossEnZhJa() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (lang in listOf("en", "zh-CN", "ja")) {
            val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(lang)) }
            val res = context.createConfigurationContext(config).resources
            val title = res.getString(R.string.settings_home_integrations)
            val detail = res.getString(R.string.settings_home_integrations_detail)
            val aliases = res.getString(R.string.settings_search_integrations_aliases) + " " +
                settingsFormerEntryAliases(res, SettingsPage.Integrations)
            assertTrue("$lang title non-blank", title.isNotBlank())
            assertTrue("$lang detail non-blank", detail.isNotBlank())
            assertTrue("$lang channels search", settingsSearchMatches(res.getString(R.string.settings_src_channels_title), title, detail, aliases))
            assertTrue("$lang connectors search", settingsSearchMatches(res.getString(R.string.settings_section_connectors), title, detail, aliases))
            assertTrue("$lang extensions search", settingsSearchMatches(res.getString(R.string.settings_section_extensions), title, detail, aliases))
            assertTrue("$lang inbox sources search", settingsSearchMatches(res.getString(R.string.settings_inbox_sources), title, detail, aliases))
            assertTrue("$lang market search", settingsSearchMatches(res.getString(R.string.settings_ext_market), title, detail, aliases))
        }
    }
}
