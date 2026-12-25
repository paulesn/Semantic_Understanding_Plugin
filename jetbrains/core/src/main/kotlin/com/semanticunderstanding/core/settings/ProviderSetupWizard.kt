package com.semanticunderstanding.core.settings

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.semanticunderstanding.core.llm.LlmClient
import com.semanticunderstanding.core.ui.ModelAvailability
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import javax.swing.Action
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.text.JTextComponent

/**
 * Guided dialog connecting the plugin to a local or cloud LLM provider: choose a provider, enter the connection,
 * choose one of the models offered by the endpoint, and test the result.
 *
 * The dialog renders [ProviderSetupState] and runs the background work each step needs. Settings and API key are
 * stored when the user finishes the last step. Use [show] to open it.
 *
 * Every API key belongs to one server: whenever the user turns to another one, the key stored for it is shown.
 *
 * @param probeLocalServers Whether to look for running local servers in order to mark them on the first page.
 */
class ProviderSetupWizard internal constructor(
    project: Project?,
    parent: JComponent?,
    initialState: ProviderSetupState,
    probeLocalServers: Boolean = true,
) : DialogWrapper(project, parent, true, IdeModalityType.IDE) {

    internal var state: ProviderSetupState = initialState
        private set

    private val pages: Map<ProviderSetupStep, Page> = mapOf(
        ProviderSetupStep.PROVIDER to ProviderPage(),
        ProviderSetupStep.CONNECTION to ConnectionPage(),
        ProviderSetupStep.MODEL to ModelPage(),
        ProviderSetupStep.FINISH to FinishPage(),
    )
    private val pageLayout = CardLayout()
    private val pagePanel = JPanel(pageLayout)
    private val heading = JBLabel().apply { font = JBUI.Fonts.label().asBold() }

    /** Cancelled when the wizard is closed. */
    private val background = EmptyProgressIndicator()

    /** Set while components are updated from [state], when their change events carry no user input. */
    private var isRendering = false

    private val backAction = object : DialogWrapperAction("Back") {
        override fun doAction(e: ActionEvent) = update { back() }
    }

    init {
        title = "Set Up Model Connection"
        pages.forEach { (step, page) -> pagePanel.add(page.component, step.name) }
        init()
        render()
        if (probeLocalServers) probeLocalServers()
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(12))).apply {
        add(heading, BorderLayout.NORTH)
        add(pagePanel, BorderLayout.CENTER)
        preferredSize = JBUI.size(560, 430)
    }

    override fun createActions(): Array<Action> = arrayOf(backAction, okAction, cancelAction)

    override fun getDimensionServiceKey(): String = "com.semanticunderstanding.ProviderSetupWizard"

    override fun getPreferredFocusedComponent(): JComponent = pages.getValue(state.step).focusTarget

    /** Continues with the next step, or stores the connection on the last one. */
    public override fun doOKAction() {
        val error = state.validationError()
        when {
            error != null -> setErrorText(error, pages.getValue(state.step).focusTarget)
            state.isLastStep -> {
                save()
                super.doOKAction()
            }
            else -> update { next() }
        }
    }

    /** Applies [transition] to [state], shows the result, and starts the background work it requires. */
    internal fun update(transition: ProviderSetupState.() -> ProviderSetupState) {
        val previous = state
        state = previous.transition()
        if (state == previous) return
        render()
        if (state.step != previous.step) pages.getValue(state.step).focusTarget.requestFocusInWindow()
        when {
            state.step == ProviderSetupStep.CONNECTION && state.keyLookup == SetupTask.Pending -> lookUpKey()
            state.step == ProviderSetupStep.MODEL && state.discovery == SetupTask.Pending -> discoverModels()
            state.step == ProviderSetupStep.FINISH && state.connectionTest == SetupTask.Pending -> testConnection()
        }
    }

    private fun render() {
        isRendering = true
        try {
            pages.getValue(state.step).render()
        } finally {
            isRendering = false
        }
        heading.text = "Step ${state.step.ordinal + 1} of ${ProviderSetupStep.entries.size}: ${state.step.title}"
        pageLayout.show(pagePanel, state.step.name)
        backAction.isEnabled = !state.isFirstStep
        setOKButtonText(if (state.isLastStep) "Finish" else "Next")
        setErrorText(null)
    }

    private fun probeLocalServers() {
        val page = pages.getValue(ProviderSetupStep.PROVIDER) as ProviderPage
        for (preset in ProviderPreset.entries.filter { it.isLocal }) {
            page.statusOf(preset).showInfo("looking for it...")
            inBackground({ LlmClient.isServerRunning(preset.baseUrl) }) { isRunning ->
                if (isRunning) page.statusOf(preset).showSuccess("running") else page.statusOf(preset).showInfo("not detected")
            }
        }
    }

    private fun lookUpKey() {
        val origin = state.keyOrigin ?: return
        update { keyLookupStarted() }
        inBackground({ LlmCredentialStore.getApiKey(origin) }) { key -> update { keyLookupFinished(origin, key) } }
    }

    private fun discoverModels() {
        val config = state.config
        update { discoveryStarted() }
        inBackground({ LlmClient.fetchModels(config) }) { result -> update { discoveryFinished(config, result) } }
    }

    private fun testConnection() {
        val config = state.config
        update { testStarted() }
        inBackground({ LlmClient.testConnection(config) }) { result -> update { testFinished(config, result) } }
    }

    private fun <T> inBackground(work: () -> T, onDone: (T) -> Unit) = runInBackground(pagePanel, background, work, onDone)

    override fun dispose() {
        background.cancel()
        super.dispose()
    }

    private fun save() {
        val config = state.config
        val settings = SemanticUnderstandingSettings.getInstance()
        settings.providerType = config.providerType
        settings.baseUrl = config.baseUrl
        settings.modelName = config.modelName
        // An empty field only means that there is no key once the stored one has been looked up
        if (config.apiKey != null || state.keyLookup is SetupTask.Succeeded) {
            LlmCredentialStore.saveApiKey(config.baseUrl, config.apiKey.orEmpty())
        }
    }

    private fun JTextComponent.onUserInput(action: () -> Unit) {
        document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                if (!isRendering) action()
            }
        })
    }

    /** One step of the wizard. [render] brings the components in line with [state]. */
    private abstract inner class Page {
        abstract val component: JComponent
        abstract val focusTarget: JComponent
        abstract fun render()
    }

    private inner class ProviderPage : Page() {
        private val buttons = ProviderPreset.entries.associateWith { preset ->
            JBRadioButton(preset.displayName).apply { addActionListener { update { withPreset(preset) } } }
        }
        private val statusLabels = ProviderPreset.entries.associateWith { StatusLabel() }

        override val component: JComponent = panel {
            buttonsGroup {
                for ((preset, button) in buttons) {
                    row {
                        cell(button).comment(preset.description, maxLineLength = 90)
                        cell(statusOf(preset))
                    }
                }
            }
        }
        override val focusTarget: JComponent get() = buttons.getValue(state.preset)

        fun statusOf(preset: ProviderPreset): StatusLabel = statusLabels.getValue(preset)

        override fun render() {
            buttons.getValue(state.preset).isSelected = true
        }
    }

    private inner class ConnectionPage : Page() {
        private val urlField = JBTextField().apply { emptyText.text = "https://llm.example.com/v1" }
        private val keyField = JBPasswordField()
        private val keyHint = JBLabel().apply { foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND }
        private val helpLink = ActionLink("") { state.preset.helpUrl?.let(BrowserUtil::browse) }
        private val importButton = JButton("Import from OpenCode CLI / Environment").apply {
            addActionListener { importOpenCodeKey() }
        }
        private val importStatus = StatusLabel()

        override val component: JComponent = panel {
            row("Base URL:") { cell(urlField).align(AlignX.FILL) }
            row("API key:") { cell(keyField).align(AlignX.FILL) }
            row("") { cell(keyHint) }
            row("") {
                cell(helpLink)
                cell(importButton)
            }
            row("") { cell(importStatus) }
        }
        override val focusTarget: JComponent
            get() = if (state.baseUrl.isNotBlank() && state.needsApiKey) keyField else urlField

        init {
            urlField.onUserInput { update { withBaseUrl(urlField.text) } }
            keyField.onUserInput { update { withApiKey(String(keyField.password)) } }
        }

        override fun render() {
            if (urlField.text != state.baseUrl) urlField.text = state.baseUrl
            if (String(keyField.password) != state.apiKey) keyField.text = state.apiKey
            keyHint.text = if (state.needsApiKey) "Stored in the IDE's password safe." else "Not needed for a server on this machine."
            helpLink.isVisible = state.preset.helpUrl != null
            helpLink.text = if (state.preset.isLocal) "Get ${state.preset.displayName}" else "Get an API key"
            importButton.isVisible = state.preset == ProviderPreset.OPENCODE_GO && OpenCodeAuthDetector.isKeyFor(state.baseUrl)
            if (!importButton.isVisible) importStatus.clear()
        }

        private fun importOpenCodeKey() {
            val origin = state.keyOrigin
            inBackground({ OpenCodeAuthDetector.detect() }) { detected ->
                if (state.keyOrigin != origin) return@inBackground
                if (detected == null) {
                    importStatus.showError("No key found. Sign in with the OpenCode CLI, or get a key and paste it above.")
                } else {
                    update { withApiKey(detected.apiKey) }
                    importStatus.showSuccess("Imported from ${detected.sourceDescription}.")
                }
            }
        }
    }

    private inner class ModelPage : Page() {
        private val status = StatusLabel()
        private val retryLink = ActionLink("Try Again") { discoverModels() }
        private val filterField = SearchTextField(false).apply { textEditor.emptyText.text = "Filter models" }
        private val listModel = CollectionListModel<String>()
        private val modelList = JBList(listModel).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            emptyText.text = "No models to show"
        }
        private val modelField = JBTextField()

        override val component: JComponent = panel {
            row {
                cell(status)
                cell(retryLink)
            }
            row { cell(filterField).align(AlignX.FILL) }
            row { cell(JBScrollPane(modelList)).align(Align.FILL) }.resizableRow()
            row("Model ID:") { cell(modelField).align(AlignX.FILL).comment("Choose a model above, or enter any other ID.") }
        }
        override val focusTarget: JComponent get() = modelField

        init {
            filterField.textEditor.onUserInput { renderModels() }
            modelField.onUserInput { update { withModel(modelField.text) } }
            modelList.addListSelectionListener {
                val selected = modelList.selectedValue
                if (!isRendering && selected != null) update { withModel(selected) }
            }
            object : DoubleClickListener() {
                override fun onDoubleClick(event: MouseEvent): Boolean {
                    if (modelList.selectedValue == null) return false
                    doOKAction()
                    return true
                }
            }.installOn(modelList)
        }

        override fun render() {
            when (val discovery = state.discovery) {
                SetupTask.Pending -> status.clear()
                SetupTask.Running -> status.showInfo("Loading the models offered by ${state.preset.displayName}...")
                is SetupTask.Succeeded -> status.showSuccess("Found ${modelCount(discovery.value)}.")
                is SetupTask.Failed -> status.showError("Cannot list the models. ${discovery.reason}")
            }
            retryLink.isVisible = state.discovery is SetupTask.Failed
            // Discovery preselects a model when it finishes, which would discard anything typed meanwhile.
            modelField.isEnabled = state.discovery != SetupTask.Running
            if (modelField.text != state.modelName) modelField.text = state.modelName
            renderModels()
        }

        private fun renderModels() {
            val wasRendering = isRendering
            isRendering = true
            val models = ProviderSetupState.filterModels(state.models, filterField.text)
            if (listModel.items != models) listModel.replaceAll(models)
            if (state.modelName in models) {
                modelList.setSelectedValue(state.modelName, true)
            } else {
                modelList.clearSelection()
            }
            isRendering = wasRendering
        }
    }

    private inner class FinishPage : Page() {
        private val providerLabel = JBLabel()
        private val urlLabel = JBLabel()
        private val modelLabel = JBLabel()
        private val keyLabel = JBLabel()
        private val status = StatusLabel()
        private val failureHint = JBLabel("You can go back to correct the setup, or finish anyway.")
        private val retryLink = ActionLink("Test Again") { testConnection() }

        override val component: JComponent = panel {
            row("Provider:") { cell(providerLabel).align(AlignX.FILL) }
            row("Base URL:") { cell(urlLabel).align(AlignX.FILL) }
            row("Model:") { cell(modelLabel).align(AlignX.FILL) }
            row("API key:") { cell(keyLabel).align(AlignX.FILL) }
            separator()
            row { cell(status) }
            row { cell(failureHint) }
            row { cell(retryLink) }
        }
        override val focusTarget: JComponent get() = getButton(okAction) ?: retryLink

        override fun render() {
            val config = state.config
            providerLabel.text = state.preset.displayName
            urlLabel.text = config.baseUrl
            modelLabel.text = config.modelName
            keyLabel.text = if (config.apiKey == null) "None" else "Stored in the IDE's password safe"
            when (val test = state.connectionTest) {
                SetupTask.Pending -> status.clear()
                SetupTask.Running -> status.showInfo("Sending a test request. A local server may take a while to load the model...")
                is SetupTask.Succeeded -> status.showSuccess("Connected. The model answered the test request.")
                is SetupTask.Failed -> status.showError(test.reason)
            }
            failureHint.isVisible = state.connectionTest is SetupTask.Failed
            retryLink.isVisible = state.connectionTest != SetupTask.Running
        }
    }

    companion object {
        /**
         * Opens the wizard, prefilled with the current connection if there is one.
         *
         * @param parent Component the dialog belongs to, e.g. the settings page; may be `null`.
         * @return `true` if the user finished the wizard and the new connection was stored.
         */
        fun show(project: Project?, parent: JComponent?): Boolean {
            val settings = SemanticUnderstandingSettings.getInstance()
            val state = ProviderSetupState.initial(settings.providerType, settings.baseUrl, settings.modelName)
            if (!ProviderSetupWizard(project, parent, state).showAndGet()) return false
            // Cards offer to generate descriptions as soon as there is a model
            ModelAvailability.refresh()
            return true
        }
    }
}
