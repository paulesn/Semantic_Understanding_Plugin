package com.semanticunderstanding.core.settings

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.llm.LlmClient
import com.semanticunderstanding.core.llm.LlmConfig
import com.semanticunderstanding.core.split.SplitCommentController
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel

/**
 * Settings UI registered under `Settings | Tools | Semantic Understanding`.
 *
 * Provides one-click OpenCode Go setup (auto-filled endpoint, CLI/env key import, live
 * model catalog fetching, and console link), as well as local/cloud LLM configuration.
 */
class SemanticUnderstandingConfigurable : SearchableConfigurable {

    private val providerCombo = JComboBox(LlmProviderType.entries.toTypedArray())
    private val baseUrlField = JBTextField()
    private val modelComboModel = DefaultComboBoxModel<String>()
    private val modelCombo = JComboBox(modelComboModel).apply { isEditable = true }
    private val fetchModelsButton = JButton("Fetch Models")
    private val apiKeyField = JBPasswordField()
    private val importOpenCodeKeyButton = JButton("Import from OpenCode CLI / Env")
    private val openCodeConsoleLink = ActionLink("Get OpenCode Go Key") {
        BrowserUtil.browse("https://opencode.ai/zen")
    }
    private val openCodeQuickRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
    private val includeRegionsCheckbox = JBCheckBox("Recognize region / endregion comments as virtual semantic blocks")
    private val annotationDisplayCombo = JComboBox(AnnotationDisplayMode.entries.toTypedArray())
    private val maxCardLinesSpinner = JSpinner(SpinnerNumberModel(1, 1, 10, 1))
    private val splitIncludeStandaloneCheckbox = JBCheckBox("Include standalone // comment lines in Split-View Comment Pane")
    private val splitShowIconCheckbox = JBCheckBox("Show subtle 💬 indicator on folded comments in main editor (uncheck to hide completely)")
    private val testButton = JButton("Test Connection")
    private val testStatusLabel = JBLabel("")

    private var lastLoadedApiKey: String = ""
    private var rootPanel: JPanel? = null

    override fun getId(): String = CONFIGURABLE_ID

    override fun getDisplayName(): String = "Semantic Understanding"

    override fun createComponent(): JComponent {
        providerCombo.addActionListener {
            onProviderChanged()
        }

        importOpenCodeKeyButton.addActionListener {
            importOpenCodeKey()
        }

        fetchModelsButton.addActionListener {
            runFetchModels()
        }

        testButton.addActionListener {
            runConnectionTest()
        }

        openCodeQuickRow.add(importOpenCodeKeyButton)
        openCodeQuickRow.add(openCodeConsoleLink)

        val modelRow = JPanel(BorderLayout(6, 0)).apply {
            add(modelCombo, BorderLayout.CENTER)
            add(fetchModelsButton, BorderLayout.EAST)
        }

        val testRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(testButton)
            add(testStatusLabel)
        }

        val apiHint = JBLabel("Optional for local endpoints (Ollama, LM Studio). Stored securely in PasswordSafe.").apply {
            foreground = JBColor.GRAY
            font = JBUI.Fonts.smallFont()
        }

        val maxLinesRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(maxCardLinesSpinner)
            add(
                JBLabel("Header cards (functions, classes, structs) add +1 line for the declaration header.").apply {
                    foreground = JBColor.GRAY
                    font = JBUI.Fonts.smallFont()
                }
            )
        }

        val form = FormBuilder.createFormBuilder()
            .addLabeledComponent("Provider:", providerCombo)
            .addComponentToRightColumn(openCodeQuickRow)
            .addLabeledComponent("Base URL:", baseUrlField)
            .addLabeledComponent("Model ID:", modelRow)
            .addLabeledComponent("API Key:", apiKeyField)
            .addComponentToRightColumn(apiHint)
            .addComponentToRightColumn(testRow)
            .addSeparator(12)
            .addLabeledComponent("Card annotations:", annotationDisplayCombo)
            .addLabeledComponent("Max card comment lines:", maxLinesRow)
            .addComponent(includeRegionsCheckbox)
            .addSeparator(12)
            .addComponent(splitShowIconCheckbox)
            .addComponent(splitIncludeStandaloneCheckbox)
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
        val selectedAnnotationMode = annotationDisplayCombo.selectedItem as? AnnotationDisplayMode ?: AnnotationDisplayMode.ICONS
        val selectedMaxLines = (maxCardLinesSpinner.value as? Number)?.toInt() ?: 1
        val currentKey = String(apiKeyField.password).trim()
        return selectedProvider != settings.providerType ||
            baseUrlField.text.trim() != settings.baseUrl ||
            currentModelText() != settings.modelName ||
            currentKey != lastLoadedApiKey ||
            includeRegionsCheckbox.isSelected != settings.includeRegions ||
            selectedAnnotationMode != settings.annotationDisplayMode ||
            selectedMaxLines != settings.maxCardSummaryLines ||
            splitIncludeStandaloneCheckbox.isSelected != settings.splitViewIncludeStandaloneComments ||
            splitShowIconCheckbox.isSelected != settings.splitViewShowCommentIcon
    }

    override fun apply() {
        val settings = SemanticUnderstandingSettings.getInstance()
        settings.providerType = providerCombo.selectedItem as? LlmProviderType ?: LlmProviderType.OPENAI_COMPATIBLE
        settings.baseUrl = baseUrlField.text.trim()
        settings.modelName = currentModelText()
        settings.includeRegions = includeRegionsCheckbox.isSelected
        settings.annotationDisplayMode =
            annotationDisplayCombo.selectedItem as? AnnotationDisplayMode ?: AnnotationDisplayMode.ICONS
        settings.maxCardSummaryLines = (maxCardLinesSpinner.value as? Number)?.toInt() ?: 1
        settings.splitViewIncludeStandaloneComments = splitIncludeStandaloneCheckbox.isSelected
        settings.splitViewShowCommentIcon = splitShowIconCheckbox.isSelected

        val newKey = String(apiKeyField.password).trim()
        LlmCredentialStore.saveApiKey(newKey)
        lastLoadedApiKey = newKey

        EditorFactory.getInstance().allEditors.forEach { editor ->
            SplitCommentController.refreshIfActive(editor)
            SemanticFoldingController.refreshCollapsedCards(editor)
            if (!editor.isDisposed) {
                editor.contentComponent.repaint()
            }
        }
    }

    override fun reset() {
        val settings = SemanticUnderstandingSettings.getInstance()
        providerCombo.selectedItem = settings.providerType
        baseUrlField.text = settings.baseUrl.ifBlank { settings.providerType.defaultBaseUrl }
        setModelText(settings.modelName)
        includeRegionsCheckbox.isSelected = settings.includeRegions
        annotationDisplayCombo.selectedItem = settings.annotationDisplayMode
        maxCardLinesSpinner.value = settings.maxCardSummaryLines
        splitIncludeStandaloneCheckbox.isSelected = settings.splitViewIncludeStandaloneComments
        splitShowIconCheckbox.isSelected = settings.splitViewShowCommentIcon

        lastLoadedApiKey = LlmCredentialStore.getApiKey().orEmpty()
        apiKeyField.text = lastLoadedApiKey
        testStatusLabel.text = ""
        testStatusLabel.toolTipText = null
        updateProviderControlsVisibility()
    }

    private fun onProviderChanged() {
        val selected = providerCombo.selectedItem as? LlmProviderType ?: return
        val currentUrl = baseUrlField.text.trim()
        val isDefaultOrEmpty = currentUrl.isEmpty() ||
            LlmProviderType.entries.any { it.defaultBaseUrl == currentUrl }
        if (isDefaultOrEmpty) {
            baseUrlField.text = selected.defaultBaseUrl
        }
        if (currentModelText().isEmpty()) {
            setModelText(selected.exampleModel)
        }
        updateProviderControlsVisibility()
    }

    private fun updateProviderControlsVisibility() {
        val selected = providerCombo.selectedItem as? LlmProviderType ?: LlmProviderType.OPENAI_COMPATIBLE
        openCodeQuickRow.isVisible = selected == LlmProviderType.OPENCODE_GO
        fetchModelsButton.isVisible = selected == LlmProviderType.OPENCODE_GO ||
            selected == LlmProviderType.OPENAI_COMPATIBLE
    }

    private fun importOpenCodeKey() {
        val detected = OpenCodeAuthDetector.detect()
        if (detected != null) {
            apiKeyField.text = detected.apiKey
            testStatusLabel.foreground = JBColor(0x1E7E34, 0x62C462)
            testStatusLabel.text = "Imported key from ${detected.sourceDescription}."
            testStatusLabel.toolTipText = null
        } else {
            testStatusLabel.foreground = JBColor.RED
            testStatusLabel.text = "No OpenCode key found in env or CLI auth.json. Use 'Get OpenCode Go Key'."
            testStatusLabel.toolTipText = null
        }
    }

    private fun runFetchModels() {
        val provider = providerCombo.selectedItem as? LlmProviderType ?: LlmProviderType.OPENAI_COMPATIBLE
        val url = baseUrlField.text.trim()
        val apiKey = String(apiKeyField.password).trim().ifEmpty { null }
        if (url.isEmpty()) {
            testStatusLabel.foreground = JBColor.RED
            testStatusLabel.text = "Enter a Base URL first."
            return
        }

        fetchModelsButton.isEnabled = false
        testStatusLabel.foreground = JBColor.GRAY
        testStatusLabel.text = "Fetching models..."
        testStatusLabel.toolTipText = null
        val modalityState = ModalityState.stateForComponent(fetchModelsButton)

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = LlmClient.fetchModels(
                LlmConfig(
                    providerType = provider,
                    baseUrl = url,
                    modelName = currentModelText(),
                    apiKey = apiKey,
                )
            )
            ApplicationManager.getApplication().invokeLater({
                fetchModelsButton.isEnabled = true
                result.fold(
                    onSuccess = { models ->
                        val previous = currentModelText()
                        modelComboModel.removeAllElements()
                        models.forEach { modelComboModel.addElement(it) }
                        if (previous.isNotEmpty() && previous in models) {
                            setModelText(previous)
                        } else if (models.isNotEmpty()) {
                            setModelText(models.first())
                        }
                        testStatusLabel.foreground = JBColor(0x1E7E34, 0x62C462)
                        testStatusLabel.text = "Loaded ${models.size} models."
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

    private fun runConnectionTest() {
        val provider = providerCombo.selectedItem as? LlmProviderType ?: LlmProviderType.OPENAI_COMPATIBLE
        val url = baseUrlField.text.trim()
        val model = currentModelText()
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
        val modalityState = ModalityState.stateForComponent(testButton)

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

    private fun currentModelText(): String =
        (modelCombo.editor.item?.toString() ?: modelCombo.selectedItem?.toString()).orEmpty().trim()

    private fun setModelText(value: String) {
        modelCombo.selectedItem = value
        modelCombo.editor.item = value
    }

    companion object {
        const val CONFIGURABLE_ID = "com.semanticunderstanding.settings"
    }
}
