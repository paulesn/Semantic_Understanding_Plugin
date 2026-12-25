package com.semanticunderstanding.core.settings

import com.semanticunderstanding.core.llm.LlmConfig

/**
 * Pages of the [ProviderSetupWizard] in order.
 */
enum class ProviderSetupStep(val title: String) {
    PROVIDER("Choose a provider"),
    CONNECTION("Connect"),
    MODEL("Choose a model"),
    FINISH("Test and finish"),
}

/**
 * Progress of an operation the wizard runs in the background.
 */
sealed interface SetupTask<out T> {
    /** Not started for the current input. */
    data object Pending : SetupTask<Nothing>

    /** Running in the background. */
    data object Running : SetupTask<Nothing>

    /** Finished with [value]. */
    data class Succeeded<T>(val value: T) : SetupTask<T>

    /** Finished unsuccessfully for the user-readable [reason]. */
    data class Failed(val reason: String) : SetupTask<Nothing>
}

/**
 * Immutable state of the [ProviderSetupWizard]. All transitions and validation live here; the dialog only renders
 * the state and starts the background work it asks for.
 *
 * @property keyOrigin Origin [apiKey] belongs to: that of [baseUrl], or its last valid one while the user is editing it.
 * @property keyLookup Progress of reading the key stored for [keyOrigin].
 * @property discovery Models offered by the endpoint, for the current connection.
 * @property connectionTest Outcome of the test request, for the current connection and model.
 */
data class ProviderSetupState(
    val step: ProviderSetupStep = ProviderSetupStep.PROVIDER,
    val preset: ProviderPreset = ProviderPreset.OLLAMA,
    val baseUrl: String = preset.baseUrl,
    val apiKey: String = "",
    val modelName: String = "",
    val keyOrigin: String? = LlmCredentialStore.originOf(baseUrl),
    val keyLookup: SetupTask<Unit> = SetupTask.Pending,
    val discovery: SetupTask<List<String>> = SetupTask.Pending,
    val connectionTest: SetupTask<Unit> = SetupTask.Pending,
) {
    val isFirstStep: Boolean get() = step.ordinal == 0
    val isLastStep: Boolean get() = step == ProviderSetupStep.entries.last()

    /** Whether the endpoint is unusable without an API key; only servers on this machine are. */
    val needsApiKey: Boolean get() = !SemanticUnderstandingSettings.isLocalEndpoint(baseUrl)

    /** Discovered models, or an empty list while there are none. */
    val models: List<String> get() = (discovery as? SetupTask.Succeeded)?.value.orEmpty()

    /** The configured connection as sent to the endpoint. */
    val config: LlmConfig
        get() = LlmConfig(
            providerType = preset.providerType,
            baseUrl = baseUrl.trim(),
            modelName = modelName.trim(),
            apiKey = apiKey.trim().ifEmpty { null },
        )

    /** Explains what is missing on the current step, or returns `null` if the user may continue. */
    fun validationError(): String? = when (step) {
        ProviderSetupStep.PROVIDER, ProviderSetupStep.FINISH -> null
        ProviderSetupStep.CONNECTION -> when {
            LlmCredentialStore.originOf(baseUrl) == null -> "Enter a Base URL starting with http:// or https://."
            needsApiKey && apiKey.isBlank() && keyLookup == SetupTask.Running ->
                "Still looking for a stored API key. Try again in a moment."
            needsApiKey && apiKey.isBlank() && preset == ProviderPreset.CUSTOM ->
                "Enter an API key. If the server does not check it, any placeholder will do."
            needsApiKey && apiKey.isBlank() -> "Enter your ${preset.displayName} API key."
            else -> null
        }
        ProviderSetupStep.MODEL -> if (modelName.isBlank()) "Choose or enter a model ID." else null
    }

    /** Moves to the next step, or returns the same state if the current one is incomplete or the last. */
    fun next(): ProviderSetupState =
        if (isLastStep || validationError() != null) this else copy(step = ProviderSetupStep.entries[step.ordinal + 1])

    /** Moves to the previous step, or returns the same state on the first one. */
    fun back(): ProviderSetupState =
        if (isFirstStep) this else copy(step = ProviderSetupStep.entries[step.ordinal - 1])

    /** Switches to [newPreset] with its default connection. Re-selecting the current preset keeps all input. */
    fun withPreset(newPreset: ProviderPreset): ProviderSetupState =
        if (newPreset == preset) this else ProviderSetupState(step = step, preset = newPreset)

    /**
     * Changes the Base URL, which invalidates everything learned about the previous one. A key is never taken along to
     * another server: the one stored for the new server has to be looked up instead.
     */
    fun withBaseUrl(newBaseUrl: String): ProviderSetupState {
        if (newBaseUrl == baseUrl) return this
        val changed = copy(baseUrl = newBaseUrl, discovery = SetupTask.Pending, connectionTest = SetupTask.Pending)
        // While being edited, the URL may be invalid for a moment
        val origin = LlmCredentialStore.originOf(newBaseUrl) ?: return changed
        if (origin == keyOrigin) return changed
        return changed.copy(apiKey = "", keyOrigin = origin, keyLookup = SetupTask.Pending)
    }

    /** Changes the API key, which invalidates everything learned with the previous one. */
    fun withApiKey(newApiKey: String): ProviderSetupState =
        if (newApiKey == apiKey) {
            this
        } else {
            copy(apiKey = newApiKey, discovery = SetupTask.Pending, connectionTest = SetupTask.Pending)
        }

    /** Marks the lookup of the stored key as running. */
    fun keyLookupStarted(): ProviderSetupState = copy(keyLookup = SetupTask.Running)

    /**
     * Records the key stored for [origin], if any, unless it belongs to another server by now. It does not replace a
     * key entered in the meantime.
     */
    fun keyLookupFinished(origin: String, storedKey: String?): ProviderSetupState {
        if (origin != keyOrigin || keyLookup != SetupTask.Running) return this
        val finished = copy(keyLookup = SetupTask.Succeeded(Unit))
        return if (apiKey.isEmpty()) finished.withApiKey(storedKey.orEmpty()) else finished
    }

    /** Changes the model, which invalidates the last connection test. */
    fun withModel(newModelName: String): ProviderSetupState =
        if (newModelName == modelName) this else copy(modelName = newModelName, connectionTest = SetupTask.Pending)

    /** Marks model discovery as running. */
    fun discoveryStarted(): ProviderSetupState = copy(discovery = SetupTask.Running)

    /**
     * Records the outcome of discovering the models of [testedConfig] and preselects a model. The result is
     * dropped if the connection has changed in the meantime.
     */
    fun discoveryFinished(testedConfig: LlmConfig, result: Result<List<String>>): ProviderSetupState {
        if (testedConfig.copy(modelName = "") != config.copy(modelName = "")) return this
        return result.fold(
            onSuccess = { models ->
                withModel(preset.pickModel(models, modelName)).copy(discovery = SetupTask.Succeeded(models))
            },
            onFailure = { error ->
                withModel(modelName.ifBlank { preset.defaultModel }).copy(discovery = failed(error))
            },
        )
    }

    /** Marks the connection test as running. */
    fun testStarted(): ProviderSetupState = copy(connectionTest = SetupTask.Running)

    /** Records the outcome of testing [testedConfig], unless the input has changed in the meantime. */
    fun testFinished(testedConfig: LlmConfig, result: Result<Unit>): ProviderSetupState {
        if (testedConfig != config) return this
        return copy(connectionTest = result.fold(onSuccess = { SetupTask.Succeeded(Unit) }, onFailure = ::failed))
    }

    /** Omits [apiKey] so that a logged state never exposes the secret. */
    override fun toString(): String =
        "ProviderSetupState(step=$step, preset=$preset, config=$config, discovery=$discovery, connectionTest=$connectionTest)"

    private fun failed(error: Throwable): SetupTask.Failed =
        SetupTask.Failed(error.message ?: error.javaClass.simpleName)

    companion object {
        /** Returns the initial state, prefilled with an existing connection if one is configured. */
        fun initial(providerType: LlmProviderType, baseUrl: String, modelName: String): ProviderSetupState {
            if (baseUrl.isBlank() || modelName.isBlank()) return ProviderSetupState()
            return ProviderSetupState(
                preset = ProviderPreset.matching(providerType, baseUrl),
                baseUrl = baseUrl,
                modelName = modelName,
            )
        }

        /** Returns the entries of [models] containing every whitespace-separated term of [query], ignoring case. */
        fun filterModels(models: List<String>, query: String): List<String> {
            val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return models.filter { model -> terms.all { it in model.lowercase() } }
        }
    }
}
