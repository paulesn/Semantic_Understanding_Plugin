package com.semanticunderstanding.rustrover.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.semanticunderstanding.rustrover.llm.LlmClient
import com.semanticunderstanding.rustrover.llm.LlmConfig
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Settings UI registered under `Settings | Tools | Semantic Understanding`.
 *
 * Allows configuring a local or cloud LLM connection (with API keys stored in PasswordSafe),
 * testing connectivity, and toggling `// region` virtual block compatibility.
 */
class SemanticUnderstandingConfigurable : SearchableConfigurable {

    private val providerCombo = JComboBox(LlmProviderType.entries.toTypedArray())
    private val baseUrlField = JBTextField()
    private val modelNameField = JBTextField()
    private val apiKeyField = JBPasswordField()
    private val includeRegionsCheckbox = JBCheckBox("Recognize // region and // endregion as virtual semantic blocks")
    private val testButton = JButton("Test Connection")
    private val testStatusLabel = JBLabel("")

    private var lastLoadedApiKey: String = ""
    private var rootPanel: JPanel? = null

    override fun getId(): String = CONFIGURABLE_ID

    override fun getDisplayName(): String = "Semantic Understanding"

    override fun createComponent(): JComponent {
        providerCombo.addActionListener {
            val selected = providerCombo.selectedItem as? LlmProviderType ?: return@addActionListener
            val currentUrl = baseUrlField.text.trim()
            val isDefaultOrEmpty = currentUrl.isEmpty() ||
                LlmProviderType.entries.any { it.defaultBaseUrl == currentUrl }
            if (isDefaultOrEmpty) {
                baseUrlField.text = selected.defaultBaseUrl
            }
            modelNameField.emptyText.text = "e.g. ${selected.exampleModel}"
        }

        testButton.addActionListener { runConnectionTest() }

        val testRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(testButton)
            add(testStatusLabel)
        }

        val apiHint = JBLabel("Optional for local endpoints (Ollama, LM Studio). Stored securely in PasswordSafe.").apply {
            foreground = JBColor.GRAY
            font = JBUI.Fonts.smallFont()
        }

        val form = FormBuilder.createFormBuilder()
            .addLabeledComponent("Provider:", providerCombo)
            .addLabeledComponent("Base URL:", baseUrlField)
            .addLabeledComponent("Model ID:", modelNameField)
            .addLabeledComponent("API Key:", apiKeyField)
            .addComponentToRightColumn(apiHint)
            .addComponentToRightColumn(testRow)
            .addSeparator(12)
            .addComponent(includeRegionsCheckbox)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        rootPanel = JPanel(BorderLayout()).apply {
            add(form, BorderLayout.NORTH)
        }
        reset()
        return rootPanel!!
    }

    override fun isModified(): Boolean {
        val settings = SemanticUnderstandingSettings.getInstance()
        val selectedProvider = providerCombo.selectedItem as? LlmProviderType ?: LlmProviderType.OPENAI_COMPATIBLE
        val currentKey = String(apiKeyField.password).trim()
        return selectedProvider != settings.providerType ||
            baseUrlField.text.trim() != settings.baseUrl ||
            modelNameField.text.trim() != settings.modelName ||
            currentKey != lastLoadedApiKey ||
            includeRegionsCheckbox.isSelected != settings.includeRegions
    }

    override fun apply() {
        val settings = SemanticUnderstandingSettings.getInstance()
        settings.providerType = providerCombo.selectedItem as? LlmProviderType ?: LlmProviderType.OPENAI_COMPATIBLE
        settings.baseUrl = baseUrlField.text.trim()
        settings.modelName = modelNameField.text.trim()
        settings.includeRegions = includeRegionsCheckbox.isSelected

        val newKey = String(apiKeyField.password).trim()
        LlmCredentialStore.saveApiKey(newKey)
        lastLoadedApiKey = newKey
    }

    override fun reset() {
        val settings = SemanticUnderstandingSettings.getInstance()
        providerCombo.selectedItem = settings.providerType
        baseUrlField.text = settings.baseUrl.ifBlank { settings.providerType.defaultBaseUrl }
        modelNameField.text = settings.modelName
        modelNameField.emptyText.text = "e.g. ${settings.providerType.exampleModel}"
        includeRegionsCheckbox.isSelected = settings.includeRegions

        lastLoadedApiKey = LlmCredentialStore.getApiKey().orEmpty()
        apiKeyField.text = lastLoadedApiKey
        testStatusLabel.text = ""
    }

    private fun runConnectionTest() {
        val provider = providerCombo.selectedItem as? LlmProviderType ?: LlmProviderType.OPENAI_COMPATIBLE
        val url = baseUrlField.text.trim()
        val model = modelNameField.text.trim()
        val apiKey = String(apiKeyField.password).trim().ifEmpty { null }

        if (url.isEmpty() || model.isEmpty()) {
            testStatusLabel.foreground = JBColor.RED
            testStatusLabel.text = "Enter both Base URL and Model ID first."
            return
        }

        testButton.isEnabled = false
        testStatusLabel.foreground = JBColor.GRAY
        testStatusLabel.text = "Testing connection..."
        testStatusLabel.toolTipText = null
        val modalityState = com.intellij.openapi.application.ModalityState.stateForComponent(testButton)

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = LlmClient.testConnection(
                LlmConfig(
                    providerType = provider,
                    baseUrl = url,
                    modelName = model,
                    apiKey = apiKey,
                )
            )
            ApplicationManager.getApplication().invokeLater({
                testButton.isEnabled = true
                result.fold(
                    onSuccess = {
                        testStatusLabel.foreground = JBColor(0x1E7E34, 0x62C462)
                        testStatusLabel.text = "Connected successfully."
                        testStatusLabel.toolTipText = null
                    },
                    onFailure = { err ->
                        val msg = err.message ?: err.javaClass.simpleName
                        testStatusLabel.foreground = JBColor.RED
                        testStatusLabel.text = msg.take(100)
                        testStatusLabel.toolTipText = msg
                    },
                )
            }, modalityState)
        }
    }

    companion object {
        const val CONFIGURABLE_ID = "com.semanticunderstanding.rustrover.settings"
    }
}
