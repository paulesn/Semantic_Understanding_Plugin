package com.semanticunderstanding.core.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import java.net.URI

/**
 * Supported LLM API wire formats for generating semantic block descriptions.
 */
enum class LlmProviderType(
    val displayName: String,
    val defaultBaseUrl: String,
    val exampleModel: String,
) {
    OPENCODE_GO(
        displayName = "OpenCode Go",
        defaultBaseUrl = "https://opencode.ai/zen/go/v1",
        exampleModel = "deepseek-v4.1-flash",
    ),
    OPENAI_COMPATIBLE(
        displayName = "OpenAI-Compatible / Local (Ollama, LM Studio)",
        defaultBaseUrl = "http://localhost:11434/v1",
        exampleModel = "qwen2.5-coder:7b",
    ),
    ANTHROPIC(
        displayName = "Anthropic (Claude)",
        defaultBaseUrl = "https://api.anthropic.com",
        exampleModel = "claude-haiku-5-5",
    ),
    GEMINI(
        displayName = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
        exampleModel = "gemini-3.5-flash-lite",
    );

    override fun toString(): String = displayName

    companion object {
        /**
         * Resolves a [LlmProviderType] from its persisted enum name, defaulting to [OPENAI_COMPATIBLE].
         */
        fun fromName(name: String?): LlmProviderType =
            entries.firstOrNull { it.name == name } ?: OPENAI_COMPATIBLE
    }
}

/**
 * Controls how annotations/attributes (`#[...]`, `@...`) are displayed on collapsed semantic cards.
 */
enum class AnnotationDisplayMode(val displayName: String) {
    ICONS("Icons"),
    TEXT_BADGES("Text badges"),
    HIDDEN("Hidden");

    override fun toString(): String = displayName

    companion object {
        /**
         * Resolves an [AnnotationDisplayMode] from its persisted enum name, defaulting to [ICONS].
         */
        fun fromName(name: String?): AnnotationDisplayMode =
            entries.firstOrNull { it.name == name } ?: ICONS
    }
}

/**
 * Application-level persisted settings for the Semantic Understanding plugin.
 *
 * Non-secret configuration is stored in `semantic-understanding.xml`; API keys are stored
 * separately in IntelliJ's [com.intellij.ide.passwordSafe.PasswordSafe] via [LlmCredentialStore].
 */
@Service(Service.Level.APP)
@State(
    name = "SemanticUnderstandingSettings",
    storages = [Storage("semantic-understanding.xml")],
)
class SemanticUnderstandingSettings : PersistentStateComponent<SemanticUnderstandingSettings.State> {

    /**
     * Serializable settings state persisted by the IntelliJ Platform.
     */
    data class State(
        var providerTypeName: String = LlmProviderType.OPENAI_COMPATIBLE.name,
        var baseUrl: String = "",
        var modelName: String = "",
        var includeRegions: Boolean = true,
        var contextLinesBefore: Int = 25,
        var contextLinesAfter: Int = 10,
        var splitViewIncludeStandaloneComments: Boolean = false,
        var splitViewShowCommentIcon: Boolean = true,
        var annotationDisplayModeName: String = AnnotationDisplayMode.ICONS.name,
        var maxCardSummaryLines: Int = 1,
        var showExitPoints: Boolean = true,
        var showSuspensionPoints: Boolean = true,
        var fadeUnrelatedEnabled: Boolean = false,
        var fadeOnHover: Boolean = true,
        var fadeOpacityPercent: Int = 35,
        var cardAccentOverrides: MutableMap<String, String> = mutableMapOf(),
    )

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    /**
     * Warms up the API key cache so that the first click on "Generate" does not have to wait for the key.
     * Skipped while no model is configured: opening the system keychain may prompt the user for a password.
     */
    override fun initializeComponent() {
        LlmCredentialStore.assignLegacyKey(baseUrl)
        if (baseUrl.isNotEmpty() && modelName.isNotEmpty()) {
            LlmCredentialStore.loadApiKeyInBackground(baseUrl)
        }
    }

    var providerType: LlmProviderType
        get() = LlmProviderType.fromName(myState.providerTypeName)
        set(value) {
            myState.providerTypeName = value.name
        }

    var baseUrl: String
        get() = myState.baseUrl
        set(value) {
            myState.baseUrl = value.trim()
        }

    var modelName: String
        get() = myState.modelName
        set(value) {
            myState.modelName = value.trim()
        }

    var includeRegions: Boolean
        get() = myState.includeRegions
        set(value) {
            myState.includeRegions = value
        }

    var contextLinesBefore: Int
        get() = myState.contextLinesBefore
        set(value) {
            myState.contextLinesBefore = value.coerceIn(0, 200)
        }

    var contextLinesAfter: Int
        get() = myState.contextLinesAfter
        set(value) {
            myState.contextLinesAfter = value.coerceIn(0, 200)
        }

    var splitViewIncludeStandaloneComments: Boolean
        get() = myState.splitViewIncludeStandaloneComments
        set(value) {
            myState.splitViewIncludeStandaloneComments = value
        }

    var splitViewShowCommentIcon: Boolean
        get() = myState.splitViewShowCommentIcon
        set(value) {
            myState.splitViewShowCommentIcon = value
        }

    var annotationDisplayMode: AnnotationDisplayMode
        get() = AnnotationDisplayMode.fromName(myState.annotationDisplayModeName)
        set(value) {
            myState.annotationDisplayModeName = value.name
        }

    /**
     * Maximum number of comment lines displayed inside a collapsed semantic card (default `1`).
     * Structural header cards add `+1` line on top of this maximum for the declaration header.
     */
    var maxCardSummaryLines: Int
        get() = myState.maxCardSummaryLines.coerceIn(1, 10)
        set(value) {
            myState.maxCardSummaryLines = value.coerceIn(1, 10)
        }

    /** Whether exit-point gutter markers (`return`, `throw`, `?`, ...) are shown. */
    var showExitPoints: Boolean
        get() = myState.showExitPoints
        set(value) {
            myState.showExitPoints = value
        }

    /** Whether suspension points (`await`, `yield`) are included among the exit-point gutter markers. */
    var showSuspensionPoints: Boolean
        get() = myState.showSuspensionPoints
        set(value) {
            myState.showSuspensionPoints = value
        }

    /** Whether "Fade Unrelated Code" mode is currently active. */
    var fadeUnrelatedEnabled: Boolean
        get() = myState.fadeUnrelatedEnabled
        set(value) {
            myState.fadeUnrelatedEnabled = value
        }

    /** Whether hovering a symbol (in addition to placing the caret on it) drives the fade mode. */
    var fadeOnHover: Boolean
        get() = myState.fadeOnHover
        set(value) {
            myState.fadeOnHover = value
        }

    /** Remaining text contrast of faded lines, in percent (lower means dimmer). */
    var fadeOpacityPercent: Int
        get() = myState.fadeOpacityPercent.coerceIn(MIN_FADE_OPACITY, MAX_FADE_OPACITY)
        set(value) {
            myState.fadeOpacityPercent = value.coerceIn(MIN_FADE_OPACITY, MAX_FADE_OPACITY)
        }

    /**
     * User-chosen card accent colors keyed by [com.semanticunderstanding.core.ui.CardPaletteGroup] name, as
     * `RRGGBB` hex strings. Groups without an entry keep the built-in palette.
     */
    var cardAccentOverrides: Map<String, String>
        get() = myState.cardAccentOverrides.toMap()
        set(value) {
            myState.cardAccentOverrides = value.toMutableMap()
        }

    /**
     * Returns the fold placeholder shown in the main editor for comments extracted
     * into the Split-View Comment Pane (`" 💬"` by default, or `""` when hidden).
     */
    fun splitViewFoldPlaceholder(): String = if (splitViewShowCommentIcon) " 💬" else ""

    /**
     * Returns `true` when enough connection settings are configured to call an LLM.
     * The credential store is only consulted when the outcome depends on it, see [LlmCredentialStore.hasApiKey].
     */
    fun isModelConfigured(): Boolean =
        isModelConfigured(baseUrl = baseUrl, modelName = modelName, hasApiKey = false) ||
            (isModelConfigured(baseUrl = baseUrl, modelName = modelName, hasApiKey = true) && LlmCredentialStore.hasApiKey(baseUrl))

    companion object {
        const val MIN_FADE_OPACITY = 10
        const val MAX_FADE_OPACITY = 90

        /**
         * Returns the application-level [SemanticUnderstandingSettings] instance.
         */
        fun getInstance(): SemanticUnderstandingSettings =
            ApplicationManager.getApplication().getService(SemanticUnderstandingSettings::class.java)

        /**
         * Pure check determining whether [baseUrl], [modelName], and [hasApiKey] form a usable LLM config.
         * Localhost endpoints (e.g. Ollama / LM Studio) do not require an API key.
         */
        fun isModelConfigured(baseUrl: String, modelName: String, hasApiKey: Boolean): Boolean {
            val trimmedUrl = baseUrl.trim()
            val trimmedModel = modelName.trim()
            if (trimmedUrl.isEmpty() || trimmedModel.isEmpty()) return false
            return isLocalEndpoint(trimmedUrl) || hasApiKey
        }

        /**
         * Returns `true` if [url] points to a local loopback host (`localhost`, `127.0.0.1`, `::1`, `0.0.0.0`).
         */
        fun isLocalEndpoint(url: String): Boolean {
            return try {
                val host = URI(url.trim()).host?.lowercase()?.removeSurrounding("[", "]") ?: return false
                host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0"
            } catch (_: Exception) {
                false
            }
        }
    }
}
