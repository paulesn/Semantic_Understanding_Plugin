package com.semanticunderstanding.rustrover.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe

/**
 * Stores and retrieves the LLM API key securely using IntelliJ's [PasswordSafe].
 *
 * API keys are never persisted in XML configuration files or project directories.
 */
object LlmCredentialStore {

    private const val SUBSYSTEM = "SemanticUnderstanding"
    private const val KEY_NAME = "LlmApiKey"

    private fun attributes(): CredentialAttributes =
        CredentialAttributes(generateServiceName(SUBSYSTEM, KEY_NAME))

    /**
     * Retrieves the stored API key, or `null` if none is configured.
     */
    fun getApiKey(): String? =
        PasswordSafe.instance.getPassword(attributes())?.takeIf { it.isNotBlank() }

    /**
     * Returns `true` if a non-blank API key is stored in [PasswordSafe].
     */
    fun hasApiKey(): Boolean = getApiKey() != null

    /**
     * Saves [apiKey] in [PasswordSafe], or clears the stored entry if [apiKey] is blank.
     */
    fun saveApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        val credentials = if (trimmed.isEmpty()) null else Credentials(KEY_NAME, trimmed)
        PasswordSafe.instance.set(attributes(), credentials)
    }
}
