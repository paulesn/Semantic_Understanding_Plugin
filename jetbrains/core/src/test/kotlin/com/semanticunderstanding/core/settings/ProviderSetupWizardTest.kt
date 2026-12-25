package com.semanticunderstanding.core.settings

import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import com.semanticunderstanding.core.testing.FakeLlmServer
import com.semanticunderstanding.core.testing.SlowPasswordSafe
import com.semanticunderstanding.core.testing.StallingServer
import java.awt.Component
import javax.swing.JButton
import javax.swing.JTextField

/** Drives the wizard dialog against a local server, without showing it. */
class ProviderSetupWizardTest : BasePlatformTestCase() {

    private val settings get() = SemanticUnderstandingSettings.getInstance()
    private val server = FakeLlmServer()

    override fun setUp() {
        super.setUp()
        settings.loadState(SemanticUnderstandingSettings.State())
        LlmCredentialStore.saveApiKey(OPENAI, "old-key")
    }

    override fun tearDown() {
        try {
            server.close()
            settings.loadState(SemanticUnderstandingSettings.State())
            listOf(OPENAI, server.url).forEach { LlmCredentialStore.saveApiKey(it, "") }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testSetsUpAnEndpointAndStoresItOnFinish() {
        server.reply("/v1/models", """{"data":[{"id":"llama3"},{"id":"qwen3-coder"}]}""")
        server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":"OK"}}]}""")
        val wizard = openWizard()

        wizard.update { withPreset(ProviderPreset.CUSTOM) }
        wizard.doOKAction()
        wizard.doOKAction()
        assertEquals("stays on the incomplete step", ProviderSetupStep.CONNECTION, wizard.state.step)

        wizard.update { withBaseUrl("${server.url}/v1").withApiKey("new-key") }
        wizard.doOKAction()
        assertEquals(ProviderSetupStep.MODEL, wizard.state.step)
        waitUntil(wizard) { it.discovery is SetupTask.Succeeded }
        assertEquals("llama3", wizard.state.modelName)

        wizard.update { withModel("qwen3-coder") }
        wizard.doOKAction()
        waitUntil(wizard) { it.connectionTest is SetupTask.Succeeded }
        assertEquals("nothing is stored before finishing", "", settings.modelName)

        wizard.doOKAction()
        assertTrue(wizard.isOK)
        assertEquals(LlmProviderType.OPENAI_COMPATIBLE, settings.providerType)
        assertEquals("${server.url}/v1", settings.baseUrl)
        assertEquals("qwen3-coder", settings.modelName)
        assertEquals("new-key", LlmCredentialStore.getApiKey(server.url))
        assertEquals("keys of other servers are kept", "old-key", LlmCredentialStore.getApiKey(OPENAI))
        assertTrue(settings.isModelConfigured())
    }

    fun testFallsBackToManualModelEntryAndAllowsFinishingAfterAFailedTest() {
        server.reply("/v1/models", """{"error":{"message":"invalid x-api-key"}}""", status = 401)
        server.reply("/v1/messages", """{"error":{"message":"invalid x-api-key"}}""", status = 401)
        val wizard = openWizard()

        wizard.update { withPreset(ProviderPreset.ANTHROPIC).withBaseUrl(server.url).withApiKey("wrong") }
        repeat(2) { wizard.doOKAction() }
        waitUntil(wizard) { it.discovery == SetupTask.Failed("HTTP 401: invalid x-api-key") }
        assertEquals("claude-haiku-5-5", wizard.state.modelName)

        wizard.doOKAction()
        waitUntil(wizard) { it.connectionTest == SetupTask.Failed("HTTP 401: invalid x-api-key") }
        wizard.doOKAction()
        assertTrue(wizard.isOK)
        assertEquals("claude-haiku-5-5", settings.modelName)
    }

    fun testCancellingKeepsTheStoredConnection() {
        val wizard = openWizard()
        wizard.update { withPreset(ProviderPreset.GEMINI) }
        wizard.doCancelAction()
        assertFalse(wizard.isOK)
        assertEquals("", settings.baseUrl)
        assertEquals("old-key", LlmCredentialStore.getApiKey(OPENAI))
    }

    fun testClosingEndsRunningRequests() {
        StallingServer().use { stalling ->
            val wizard = openWizard()
            wizard.update { withPreset(ProviderPreset.CUSTOM).withBaseUrl(stalling.url).copy(step = ProviderSetupStep.MODEL) }
            PlatformTestUtil.waitWithEventsDispatching("No request", stalling::hasRequest, 10)
            wizard.doCancelAction()
            assertTrue("The server is still working for nobody", stalling.awaitDisconnection(millis = 1000))
        }
    }

    fun testShowsTheKeyStoredForTheChosenServer() {
        val wizard = openWizard()
        wizard.update { withPreset(ProviderPreset.OPENAI) }
        assertEquals("not needed yet", SetupTask.Pending, wizard.state.keyLookup)
        wizard.doOKAction()
        waitUntil(wizard) { it.apiKey == "old-key" }
        assertEquals("old-key", String(keyField(wizard).password))

        urlField(wizard).text = "${server.url}/v1"
        assertEquals("", String(keyField(wizard).password))
        waitUntil(wizard) { it.keyLookup is SetupTask.Succeeded }
        server.reply("/v1/models", """{"data":[{"id":"llama3"}]}""")
        wizard.doOKAction()
        waitUntil(wizard) { it.discovery is SetupTask.Succeeded }
        assertNull(server.requests.single().header("Authorization"))

        wizard.update { back() }
        urlField(wizard).text = OPENAI
        waitUntil(wizard) { it.apiKey == "old-key" }
    }

    fun testTheKeyOfOpenCodeIsOnlyOfferedForItsOwnServer() {
        val wizard = openWizard()
        wizard.update { withPreset(ProviderPreset.OPENCODE_GO) }
        wizard.doOKAction()
        val importButton = UIUtil.uiTraverser(root(wizard)).filter(JButton::class.java).single { it.text.startsWith("Import") }
        assertTrue(importButton.isVisible)
        urlField(wizard).text = "${server.url}/v1"
        assertFalse(importButton.isVisible)
    }

    fun testALateKeyReachesNeitherAnEditedFieldNorAnotherServer() {
        LlmCredentialStore.dropCachedKeys()
        val passwordSafe = SlowPasswordSafe(PasswordSafe.instance)
        ApplicationManager.getApplication().replaceService(PasswordSafe::class.java, passwordSafe, testRootDisposable)

        val typing = openWizard()
        typing.update { withPreset(ProviderPreset.OPENAI) }
        typing.doOKAction()
        keyField(typing).text = "typed"
        val moving = openWizard()
        moving.update { withPreset(ProviderPreset.OPENAI) }
        moving.doOKAction()
        moving.doOKAction()
        assertEquals("waits for the key", ProviderSetupStep.CONNECTION, moving.state.step)
        urlField(moving).text = "${server.url}/v1"

        passwordSafe.answer()
        for (wizard in listOf(typing, moving)) waitUntil(wizard) { it.keyLookup is SetupTask.Succeeded }
        assertEquals("typed", typing.state.apiKey)
        assertEquals("", moving.state.apiKey)
    }

    fun testFinishingBeforeTheStoredKeyWasReadKeepsIt() {
        LlmCredentialStore.saveApiKey(server.url, "local-key")
        server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":"OK"}}]}""")
        server.reply("/v1/models", """{"data":[{"id":"llama3"}]}""")
        val wizard = openWizard()
        wizard.update { withPreset(ProviderPreset.CUSTOM).withBaseUrl("${server.url}/v1").withModel("llama3") }
        // Skips the step on which the key would be looked up
        wizard.update { copy(step = ProviderSetupStep.FINISH) }
        wizard.doOKAction()
        assertTrue(wizard.isOK)
        assertEquals("local-key", LlmCredentialStore.getApiKey(server.url))
    }

    private fun urlField(wizard: ProviderSetupWizard): JBTextField = fields(wizard).filterIsInstance<JBTextField>()
        .first { it.emptyText.text.startsWith("https://") }

    private fun keyField(wizard: ProviderSetupWizard): JBPasswordField = fields(wizard).filterIsInstance<JBPasswordField>().single()

    private fun fields(wizard: ProviderSetupWizard): Iterable<JTextField> =
        UIUtil.uiTraverser(root(wizard)).filter(JTextField::class.java)

    private fun root(wizard: ProviderSetupWizard): Component =
        generateSequence<Component>(wizard.preferredFocusedComponent) { it.parent }.last()

    private fun openWizard(): ProviderSetupWizard {
        val wizard = ProviderSetupWizard(project, null, ProviderSetupState(), probeLocalServers = false)
        Disposer.register(testRootDisposable, wizard.disposable)
        return wizard
    }

    private fun waitUntil(wizard: ProviderSetupWizard, condition: (ProviderSetupState) -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching({ "Unexpected state ${wizard.state}" }, { condition(wizard.state) }, 10)

    private companion object {
        const val OPENAI = "https://api.openai.com/v1"
    }
}
