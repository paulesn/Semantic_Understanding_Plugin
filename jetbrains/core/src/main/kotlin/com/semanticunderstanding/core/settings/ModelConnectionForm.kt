package com.semanticunderstanding.core.settings

import com.intellij.ide.BrowserUtil
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.ui.dsl.builder.COLUMNS_SHORT
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.columns
import com.semanticunderstanding.core.llm.LlmClient
import com.semanticunderstanding.core.llm.LlmConfig
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.event.DocumentEvent

/**
 * "Model connection" section of the settings page: provider, endpoint, model, and API key, plus shortcuts to the
 * [ProviderSetupWizard], model discovery, and a connection test.
 *
 * The API key shown always belongs to the server the Base URL points to. It is replaced as soon as that changes, so
 * that no server ever receives the key of another one.
 */
internal class ModelConnectionForm {

    val providerCombo = ComboBox(LlmProviderType.entries.toTypedArray())
    val baseUrlField = JBTextField()
    val apiKeyField = JBPasswordField()
    val statusLabel = StatusLabel()
    val fetchModelsButton = JButton("Fetch Models").apply { addActionListener { fetchModels() } }
    val testButton = JButton("Test Connection").apply { addActionListener { testConnection() } }

    private val modelComboModel = DefaultComboBoxModel<String>()
    private val modelCombo = ComboBox(modelComboModel).apply { isEditable = true }
    private val wizardButton = JButton("Setup Wizard...").apply { addActionListener { openWizard() } }
    private val importOpenCodeKeyButton = JButton("Import from OpenCode CLI / Env").apply {
        addActionListener { importOpenCodeKey() }
    }
    private val openCodeConsoleLink = ActionLink("Get OpenCode Go Key") {
        ProviderPreset.OPENCODE_GO.helpUrl?.let(BrowserUtil::browse)
    }

    /** Origin the content of [apiKeyField] belongs to. It stays the same while the Base URL is not valid. */
    private var keyOrigin: String? = null

    /** API key found in the credential store for [keyOrigin], or `null` until it has been read. */
    private var storedApiKey: String? = null

    /** Cancelled when the page is closed. */
    private val background = EmptyProgressIndicator()

    init {
        providerCombo.addActionListener { onProviderChanged() }
        baseUrlField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = onBaseUrlChanged()
        })
    }

    /** Model ID currently entered or chosen. */
    var modelName: String
        get() = (modelCombo.editor.item?.toString() ?: modelCombo.selectedItem?.toString()).orEmpty().trim()
        set(value) {
            modelCombo.selectedItem = value
            modelCombo.editor.item = value
        }

    private val provider: LlmProviderType
        get() = providerCombo.item ?: LlmProviderType.OPENAI_COMPATIBLE

    private val baseUrl: String
        get() = baseUrlField.text.trim()

    private val apiKey: String
        get() = String(apiKeyField.password).trim()

    private val currentConfig: LlmConfig
        get() = LlmConfig(
            providerType = provider,
            baseUrl = baseUrl,
            modelName = modelName,
            apiKey = apiKey.takeIf { it.isNotEmpty() && keyOrigin == LlmCredentialStore.originOf(baseUrl) },
        )

    /** Adds this section's rows to [panel]. */
    fun addTo(panel: Panel) = with(panel) {
        row {
            cell(wizardButton).comment(
                "Guides you through connecting Ollama, LM Studio, OpenAI, Anthropic, Gemini, and others.",
                MAX_LINE_LENGTH_WORD_WRAP,
            )
        }
        row("Provider:") { cell(providerCombo) }
        row("") {
            cell(importOpenCodeKeyButton)
            cell(openCodeConsoleLink)
        }
        // Without a fixed number of columns, these fields would ask for the width of their contents.
        row("Base URL:") { cell(baseUrlField).columns(COLUMNS_MEDIUM).align(AlignX.FILL) }
        row("Model ID:") {
            cell(modelCombo).columns(COLUMNS_SHORT).align(AlignX.FILL).resizableColumn()
            cell(fetchModelsButton)
        }
        row("API key:") {
            cell(apiKeyField).columns(COLUMNS_MEDIUM).align(AlignX.FILL).comment(
                "Optional for servers on this machine (Ollama, LM Studio). Stored in the IDE's password safe and only " +
                    "sent to the server it was entered for.",
                MAX_LINE_LENGTH_WORD_WRAP,
            )
        }
        row("") {
            cell(testButton)
            cell(statusLabel)
        }
    }

    /** Whether the section differs from the stored settings. */
    fun isModified(): Boolean {
        val settings = SemanticUnderstandingSettings.getInstance()
        return provider != settings.providerType ||
            baseUrl != storedBaseUrl(settings) ||
            modelName != settings.modelName ||
            apiKey != storedApiKey.orEmpty()
    }

    /**
     * Stores the section's values.
     *
     * @throws ConfigurationException if there is a new API key but no server it belongs to.
     */
    fun apply() {
        val settings = SemanticUnderstandingSettings.getInstance()
        // Leaves the store alone while the key is still being read, when the empty field does not mean "no key"
        val isKeyChanged = apiKey != storedApiKey.orEmpty()
        if (isKeyChanged && LlmCredentialStore.originOf(baseUrl) == null) {
            throw ConfigurationException("An API key can only be stored for a valid Base URL.")
        }
        settings.providerType = provider
        settings.baseUrl = baseUrl
        settings.modelName = modelName
        if (isKeyChanged) {
            LlmCredentialStore.saveApiKey(baseUrl, apiKey)
            storedApiKey = apiKey
        }
    }

    /** Shows the stored settings. The API key follows as soon as it has been read in the background. */
    fun reset() {
        val settings = SemanticUnderstandingSettings.getInstance()
        providerCombo.item = settings.providerType
        baseUrlField.text = storedBaseUrl(settings)
        modelName = settings.modelName
        showStoredKey()
        statusLabel.clear()
        updateOpenCodeControls()
    }

    /** Ends requests that are still running when the page is closed. */
    fun dispose() = background.cancel()

    private fun storedBaseUrl(settings: SemanticUnderstandingSettings): String =
        settings.baseUrl.ifEmpty { settings.providerType.defaultBaseUrl }

    private fun onBaseUrlChanged() {
        updateOpenCodeControls()
        // Not valid for a moment even if the whole text is replaced with a similar one
        val origin = LlmCredentialStore.originOf(baseUrl) ?: return
        if (origin != keyOrigin) showStoredKey()
    }

    /** Replaces the key in the form with the one stored for the current Base URL, once it has been read. */
    private fun showStoredKey() {
        val origin = LlmCredentialStore.originOf(baseUrl)
        keyOrigin = origin
        storedApiKey = null
        apiKeyField.text = ""
        if (origin == null) return
        LlmCredentialStore.loadApiKeyInBackground(origin) { key ->
            // The page is not part of a dialog yet when it is first reset, so its modality is still unknown.
            ApplicationManager.getApplication().invokeLater({ onKeyLoaded(origin, key.orEmpty()) }, ModalityState.any())
        }
    }

    private fun onKeyLoaded(origin: String, key: String) {
        // The user may have turned to another server or applied a new key since
        if (background.isCanceled || origin != keyOrigin || storedApiKey != null) return
        storedApiKey = key
        if (apiKey.isEmpty()) apiKeyField.text = key
    }

    private fun onProviderChanged() {
        if (baseUrl.isEmpty() || ProviderPreset.entries.any { it.baseUrl == baseUrl }) {
            baseUrlField.text = provider.defaultBaseUrl
        }
        if (modelName.isEmpty() || LlmProviderType.entries.any { it.exampleModel == modelName }) {
            modelName = provider.exampleModel
        }
        updateOpenCodeControls()
    }

    private fun updateOpenCodeControls() {
        val isOpenCode = provider == LlmProviderType.OPENCODE_GO
        importOpenCodeKeyButton.isVisible = isOpenCode && OpenCodeAuthDetector.isKeyFor(baseUrl)
        openCodeConsoleLink.isVisible = isOpenCode
    }

    private fun openWizard() {
        val project = CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(wizardButton))
        if (!ProviderSetupWizard.show(project, wizardButton)) return
        reset()
        statusLabel.showSuccess("Connection saved.")
    }

    private fun importOpenCodeKey() {
        val origin = keyOrigin
        inBackground(importOpenCodeKeyButton, { OpenCodeAuthDetector.detect() }) { detected ->
            if (origin != keyOrigin) return@inBackground
            if (detected != null) {
                apiKeyField.text = detected.apiKey
                statusLabel.showSuccess("Imported key from ${detected.sourceDescription}.")
            } else {
                statusLabel.showError("No OpenCode key found in the environment or the CLI's auth.json. Use 'Get OpenCode Go Key'.")
            }
        }
    }

    private fun fetchModels() {
        val config = currentConfig
        if (config.baseUrl.isEmpty()) {
            statusLabel.showError("Enter a Base URL first.")
            return
        }
        statusLabel.showInfo("Fetching models...")
        request(fetchModelsButton, config, LlmClient::fetchModels) { result ->
            result.fold(
                onSuccess = { models ->
                    val preset = ProviderPreset.matching(config.providerType, config.baseUrl)
                    val selected = preset.pickModel(models, current = modelName)
                    modelComboModel.removeAllElements()
                    models.forEach(modelComboModel::addElement)
                    modelName = selected
                    statusLabel.showSuccess("Loaded ${modelCount(models)}.")
                },
                onFailure = ::showFailure,
            )
        }
    }

    private fun testConnection() {
        val config = currentConfig
        if (config.baseUrl.isEmpty() || config.modelName.isEmpty()) {
            statusLabel.showError("Enter both Base URL and Model ID first.")
            return
        }
        statusLabel.showInfo("Testing connection...")
        request(testButton, config, LlmClient::testConnection) { result ->
            result.fold(
                onSuccess = { statusLabel.showSuccess("Connected successfully.") },
                onFailure = ::showFailure,
            )
        }
    }

    private fun showFailure(error: Throwable) = statusLabel.showError(error.message ?: error.javaClass.simpleName)

    /** Runs [send] in the background with [config], whose stored key may not have been read yet. */
    private fun <T> request(
        button: JButton,
        config: LlmConfig,
        send: (LlmConfig) -> Result<T>,
        onDone: (Result<T>) -> Unit,
    ) {
        val isKeyUnread = config.apiKey == null && storedApiKey == null
        val work = {
            send(if (isKeyUnread) config.copy(apiKey = LlmCredentialStore.getApiKey(config.baseUrl)) else config)
        }
        inBackground(button, work, onDone)
    }

    /** Runs [work] in the background with [button] disabled until [onDone] has been notified. */
    private fun <T> inBackground(button: JButton, work: () -> T, onDone: (T) -> Unit) {
        button.isEnabled = false
        runInBackground(button, background, work) { result ->
            button.isEnabled = true
            onDone(result)
        }
    }
}
