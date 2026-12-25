package com.semanticunderstanding.core.settings

import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.ex.ConfigurableCardPanel
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.util.ui.UIUtil
import com.semanticunderstanding.core.testing.FakeLlmServer
import com.semanticunderstanding.core.testing.SlowPasswordSafe
import com.semanticunderstanding.core.testing.StallingServer
import com.semanticunderstanding.core.ui.CardPaletteGroup
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JScrollPane
import javax.swing.SwingUtilities

/** Tests the settings page: every control is stored by apply, restored by reset, and reported as modified. */
class SemanticUnderstandingConfigurableTest : BasePlatformTestCase() {

    private val settings get() = SemanticUnderstandingSettings.getInstance()
    private lateinit var configurable: SemanticUnderstandingConfigurable
    private lateinit var form: SemanticUnderstandingConfigurable.Form

    override fun setUp() {
        super.setUp()
        settings.loadState(SemanticUnderstandingSettings.State())
        LlmCredentialStore.saveApiKey(LOCAL, "stored-key")
        openPage()
    }

    override fun tearDown() {
        try {
            configurable.disposeUIResources()
            settings.loadState(SemanticUnderstandingSettings.State())
            listOf(LOCAL, OPENAI, PROXY).forEach { LlmCredentialStore.saveApiKey(it, "") }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testFreshPageIsUnmodified() {
        assertFalse(configurable.isModified)
        assertEquals("http://localhost:11434/v1", form.connection.baseUrlField.text)
        assertEquals("stored-key", String(form.connection.apiKeyField.password))
    }

    fun testEveryControlIsReportedStoredAndRestored() {
        val changes: List<Pair<String, () -> Unit>> = listOf(
            "provider" to { form.connection.providerCombo.item = LlmProviderType.ANTHROPIC },
            "base URL" to { form.connection.baseUrlField.text = "https://proxy.example.com" },
            "model" to { form.connection.modelName = "claude-opus-5-6" },
            "API key" to { form.connection.apiKeyField.text = "new-key" },
            "context before" to { form.contextBeforeSpinner.number = 40 },
            "context after" to { form.contextAfterSpinner.number = 0 },
            "annotations" to { form.annotationDisplayCombo.item = AnnotationDisplayMode.HIDDEN },
            "card lines" to { form.maxCardLinesSpinner.number = 3 },
            "regions" to { form.includeRegionsCheckbox.isSelected = false },
            "card color" to { form.cardAccents.choose(CardPaletteGroup.ERROR, Color(0xFFCC00)) },
            "comment icon" to { form.splitShowIconCheckbox.isSelected = false },
            "standalone comments" to { form.splitIncludeStandaloneCheckbox.isSelected = true },
            "exit points" to { form.showExitPointsCheckbox.isSelected = false },
            "suspension points" to { form.showSuspensionPointsCheckbox.isSelected = false },
            "fade on hover" to { form.fadeOnHoverCheckbox.isSelected = false },
            "fade opacity" to { form.fadeOpacitySpinner.number = 60 },
        )

        for ((name, change) in changes) {
            change()
            assertTrue("$name is not reported as modified", configurable.isModified)
            configurable.reset()
            assertFalse("$name is not reset", configurable.isModified)
        }

        changes.forEach { (_, change) -> change() }
        configurable.apply()
        assertFalse(configurable.isModified)

        val expected = SemanticUnderstandingSettings.State(
            providerTypeName = "ANTHROPIC",
            baseUrl = "https://proxy.example.com",
            modelName = "claude-opus-5-6",
            includeRegions = false,
            contextLinesBefore = 40,
            contextLinesAfter = 0,
            splitViewIncludeStandaloneComments = true,
            splitViewShowCommentIcon = false,
            annotationDisplayModeName = "HIDDEN",
            maxCardSummaryLines = 3,
            showExitPoints = false,
            showSuspensionPoints = false,
            fadeOnHover = false,
            fadeOpacityPercent = 60,
            cardAccentOverrides = mutableMapOf("ERROR" to "FFCC00"),
        )
        assertEquals(expected, settings.state)
        assertEquals("new-key", LlmCredentialStore.getApiKey(PROXY))
        assertEquals("stored-key", LlmCredentialStore.getApiKey(LOCAL))

        openPage()
        assertFalse(configurable.isModified)
        assertEquals("new-key", String(form.connection.apiKeyField.password))
        assertEquals(60, form.fadeOpacitySpinner.number)
    }

    fun testApplyingWhileTheKeyIsLoadingKeepsIt() {
        configurable.disposeUIResources()
        configurable.createComponent()
        form = checkNotNull(configurable.form)
        form.fadeOpacitySpinner.number = 60
        configurable.apply()
        assertEquals("stored-key", LlmCredentialStore.getApiKey(LOCAL))
        waitForApiKey("stored-key")
        assertFalse(configurable.isModified)
    }

    fun testTheKeyFieldFollowsTheServer() {
        LlmCredentialStore.saveApiKey(OPENAI, "openai-key")
        val connection = form.connection
        connection.baseUrlField.text = "http://localhost:11434/other"
        assertEquals("same server", "stored-key", shownKey())

        connection.baseUrlField.text = OPENAI
        assertEquals("", shownKey())
        waitForApiKey("openai-key")
        connection.providerCombo.item = LlmProviderType.ANTHROPIC
        assertEquals("https://api.anthropic.com", connection.baseUrlField.text)
        assertEquals("", shownKey())
        waitForPendingKeys()

        configurable.apply()
        assertEquals("openai-key", LlmCredentialStore.getApiKey(OPENAI))
        assertNull(LlmCredentialStore.getApiKey("https://api.anthropic.com"))
    }

    fun testNoServerReceivesTheKeyOfAnotherOne() {
        settings.baseUrl = OPENAI
        LlmCredentialStore.saveApiKey(OPENAI, "openai-key")
        openPage()
        FakeLlmServer().use { server ->
            server.reply("/v1/models", """{"data":[{"id":"llama3"}]}""")
            server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":"OK"}}]}""")
            form.connection.baseUrlField.text = "${server.url}/v1"
            form.connection.fetchModelsButton.doClick()
            waitForStatus("Loaded 1 model.")
            form.connection.testButton.doClick()
            waitForStatus("Connected successfully.")
            assertEquals(listOf(null, null), server.requests.map { it.header("Authorization") })
        }
    }

    fun testALateKeyDoesNotReachAnotherServer() {
        LlmCredentialStore.saveApiKey(OPENAI, "openai-key")
        val passwordSafe = slowDownPasswordSafe()
        form.connection.baseUrlField.text = OPENAI
        form.connection.baseUrlField.text = PROXY
        passwordSafe.answer()
        waitForPendingKeys()
        assertEquals("", shownKey())

        form.connection.baseUrlField.text = OPENAI
        waitForApiKey("openai-key")
    }

    fun testALateKeyDoesNotReplaceWhatTheUserHasTyped() {
        LlmCredentialStore.saveApiKey(OPENAI, "openai-key")
        val passwordSafe = slowDownPasswordSafe()
        form.connection.baseUrlField.text = OPENAI
        form.connection.apiKeyField.text = "typed"
        passwordSafe.answer()
        waitForPendingKeys()
        assertEquals("typed", shownKey())
        configurable.apply()
        assertEquals("typed", LlmCredentialStore.getApiKey(OPENAI))
    }

    fun testRequestsWaitForAKeyThatIsStillBeingRead() {
        FakeLlmServer().use { server ->
            server.reply("/v1/models", """{"data":[{"id":"llama3"}]}""")
            LlmCredentialStore.saveApiKey(server.url, "server-key")
            val passwordSafe = slowDownPasswordSafe()
            form.connection.baseUrlField.text = "${server.url}/v1"
            form.connection.fetchModelsButton.doClick()
            passwordSafe.answer()
            waitForStatus("Loaded 1 model.")
            assertEquals("Bearer server-key", server.requests.single().header("Authorization"))
            LlmCredentialStore.saveApiKey(server.url, "")
        }
    }

    fun testAKeyNeedsAServer() {
        form.connection.baseUrlField.text = "localhost:11434"
        configurable.apply()
        assertEquals("nothing happens to the key as long as it is not changed", "stored-key", LlmCredentialStore.getApiKey(LOCAL))

        form.connection.apiKeyField.text = "new-key"
        assertThrows(ConfigurationException::class.java) { configurable.apply() }
        assertEquals("stored-key", LlmCredentialStore.getApiKey(LOCAL))
    }

    fun testButtonsRecoverFromServersThatDoNotAnswer() {
        FakeLlmServer().use { server ->
            server.reply("/v1/models", "{}", status = 500)
            form.connection.baseUrlField.text = "${server.url}/v1"
            form.connection.modelName = "m"
            form.connection.fetchModelsButton.doClick()
            waitForStatus("HTTP 500: The server failed to handle the request. Try again later.")
            assertTrue(form.connection.fetchModelsButton.isEnabled)
            form.connection.testButton.doClick()
            waitForStatus("HTTP 404: unknown path")
            assertTrue(form.connection.testButton.isEnabled)
        }
    }

    fun testClosingThePageEndsRunningRequests() {
        StallingServer().use { stalling ->
            form.connection.baseUrlField.text = stalling.url
            form.connection.fetchModelsButton.doClick()
            PlatformTestUtil.waitWithEventsDispatching("No request", stalling::hasRequest, 10)
            configurable.disposeUIResources()
            assertTrue(stalling.awaitDisconnection(millis = 1000))
        }
    }

    fun testColorsCanBeResetIndividually() {
        form.cardAccents.choose(CardPaletteGroup.ERROR, Color.YELLOW)
        form.cardAccents.choose(CardPaletteGroup.REGION, Color.BLACK)
        configurable.apply()
        assertEquals(mapOf("ERROR" to "FFFF00", "REGION" to "000000"), settings.cardAccentOverrides)

        form.cardAccents.choose(CardPaletteGroup.ERROR, null)
        configurable.apply()
        assertEquals(mapOf("REGION" to "000000"), settings.cardAccentOverrides)
    }

    fun testSuspensionPointsDependOnExitPoints() {
        form.showExitPointsCheckbox.isSelected = false
        assertFalse(form.showSuspensionPointsCheckbox.isEnabled)
        form.showExitPointsCheckbox.isSelected = true
        assertTrue(form.showSuspensionPointsCheckbox.isEnabled)
    }

    fun testChangingTheProviderReplacesOnlyDefaults() {
        form.connection.providerCombo.item = LlmProviderType.ANTHROPIC
        assertEquals("https://api.anthropic.com", form.connection.baseUrlField.text)
        assertEquals("claude-haiku-5-5", form.connection.modelName)

        form.connection.modelName = "claude-opus-5-6"
        form.connection.baseUrlField.text = "https://proxy.example.com"
        form.connection.providerCombo.item = LlmProviderType.GEMINI
        assertEquals("https://proxy.example.com", form.connection.baseUrlField.text)
        assertEquals("claude-opus-5-6", form.connection.modelName)
    }

    fun testTheKeyOfOpenCodeIsOnlyOfferedForItsOwnServer() {
        val importButton = UIUtil.uiTraverser(form.component).filter(JButton::class.java).single { it.text.startsWith("Import") }
        assertFalse(importButton.isVisible)
        form.connection.providerCombo.item = LlmProviderType.OPENCODE_GO
        assertTrue(importButton.isVisible)
        form.connection.baseUrlField.text = PROXY
        assertFalse(importButton.isVisible)
    }

    fun testFetchesModelsAndTestsTheConnection() {
        FakeLlmServer().use { server ->
            server.reply("/v1/models", """{"data":[{"id":"claude-opus-5-6"},{"id":"claude-haiku-5-5"}],"has_more":false}""")
            server.reply("/v1/messages", """{"content":[{"type":"text","text":"OK"}]}""")
            form.connection.providerCombo.item = LlmProviderType.ANTHROPIC
            form.connection.baseUrlField.text = server.url
            form.connection.modelName = ""

            form.connection.fetchModelsButton.doClick()
            assertFalse(form.connection.fetchModelsButton.isEnabled)
            waitForStatus("Loaded 2 models.")
            assertTrue(form.connection.fetchModelsButton.isEnabled)
            assertEquals("claude-haiku-5-5", form.connection.modelName)

            form.connection.testButton.doClick()
            waitForStatus("Connected successfully.")

            server.reply("/v1/messages", """{"error":{"type":"authentication_error","message":"invalid x-api-key"}}""", status = 401)
            form.connection.testButton.doClick()
            waitForStatus("HTTP 401: invalid x-api-key")
        }
    }

    fun testPageFollowsTheWidthOfTheSettingsDialog() {
        // The way the settings dialog embeds a page: with margins, in a scroll pane
        val dialogPage = ConfigurableCardPanel.createConfigurableComponent(configurable) as JScrollPane
        form = checkNotNull(configurable.form)
        for (width in listOf(DEFAULT_PAGE_WIDTH, NARROW_PAGE_WIDTH)) assertFits(dialogPage, width, "initially")

        form.connection.providerCombo.item = LlmProviderType.OPENCODE_GO
        form.connection.baseUrlField.text = "https://" + "gateway.".repeat(20) + "example.com/v1"
        form.connection.modelName = "organization/" + "model-".repeat(30) + "v1"
        form.connection.apiKeyField.text = "k".repeat(300)
        assertFits(dialogPage, DEFAULT_PAGE_WIDTH, "with long values")

        form.connection.statusLabel.showError("HTTP 404: the model is not available, choose another")
        assertFits(dialogPage, DEFAULT_PAGE_WIDTH, "with an error message")
        form.connection.statusLabel.showError("HTTP 400: " + "The model is not available in your region. ".repeat(8))
        assertFits(dialogPage, DEFAULT_PAGE_WIDTH, "with a long error message")
        form.connection.statusLabel.showError("Cannot reach https://" + "unbreakable".repeat(30))
        assertFits(dialogPage, DEFAULT_PAGE_WIDTH, "with an overlong word in an error message")
    }

    private fun assertFits(dialogPage: JScrollPane, width: Int, state: String) {
        dialogPage.setSize(width, 600)
        // Wrapping hints only know their height after a first pass
        repeat(2) { layOut(dialogPage) }

        val page = dialogPage.viewport.view as JComponent
        assertEquals("Page width $state at $width", dialogPage.viewport.width, page.width)
        val clipped = UIUtil.uiTraverser(page).filter(JComponent::class.java)
            .filter { it !== page && it.isShowingIn(page) }
            .map { it to SwingUtilities.convertRectangle(it.parent, it.bounds, page) }
            .filter { (_, bounds) -> bounds.x < 0 || bounds.maxX > page.width || bounds.maxY > page.height }
            .map { (component, bounds) -> "${component.javaClass.simpleName} at $bounds" }
            .toList()
        assertEquals("Components outside of the page $state at $width", emptyList<String>(), clipped)
    }

    private fun JComponent.isShowingIn(page: JComponent): Boolean =
        generateSequence<Component>(this) { it.parent }.takeWhile { it !== page }.all { it.isVisible }

    private fun layOut(container: Container) {
        container.doLayout()
        container.components.filterIsInstance<Container>().forEach(::layOut)
    }

    private fun openPage() {
        configurable = SemanticUnderstandingConfigurable()
        configurable.createComponent()
        form = checkNotNull(configurable.form)
        waitForApiKey(LlmCredentialStore.getApiKey(settings.baseUrl.ifEmpty { LOCAL }).orEmpty())
    }

    private fun waitForApiKey(expected: String) = PlatformTestUtil.waitWithEventsDispatching(
        { "API key was not loaded" },
        { String(form.connection.apiKeyField.password) == expected },
        10,
    )

    /** Makes the store forget its keys and keeps it waiting for them. */
    private fun slowDownPasswordSafe(): SlowPasswordSafe {
        waitForPendingKeys()
        LlmCredentialStore.dropCachedKeys()
        return SlowPasswordSafe(PasswordSafe.instance).also {
            ApplicationManager.getApplication().replaceService(PasswordSafe::class.java, it, testRootDisposable)
        }
    }

    /** Waits until all keys requested or saved so far have been read or written, and shown. */
    private fun waitForPendingKeys() {
        val loaded = AtomicBoolean()
        LlmCredentialStore.loadApiKeyInBackground(PROXY) { loaded.set(true) }
        PlatformTestUtil.waitWithEventsDispatching("Keys were not read", loaded::get, 10)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun shownKey(): String = String(form.connection.apiKeyField.password)

    private fun waitForStatus(expected: String) = PlatformTestUtil.waitWithEventsDispatching(
        { "Expected status '$expected' but was '${form.connection.statusLabel.message}'" },
        { form.connection.statusLabel.message == expected },
        10,
    )

    private companion object {
        const val LOCAL = "http://localhost:11434/v1"
        const val OPENAI = "https://api.openai.com/v1"
        const val PROXY = "https://proxy.example.com"

        /** Slightly less than a page gets in a settings dialog of default size. */
        const val DEFAULT_PAGE_WIDTH = 740
        const val NARROW_PAGE_WIDTH = 600
    }
}
