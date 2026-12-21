package com.semanticunderstanding.core.llm

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.lang.CommentSyntax

/**
 * System and user prompt messages sent to an LLM provider.
 */
data class PromptMessages(
    val systemPrompt: String,
    val userPrompt: String,
)

/**
 * Builds concise prompts for generating semantic block descriptions and formats
 * raw LLM responses into clean, indented comments for the target language.
 */
object LlmPromptBuilder {

    private const val MAX_COMMENT_LINES = 4

    /**
     * Constructs system and user prompts for summarizing [context].
     */
    fun buildPrompt(context: BlockContext): PromptMessages {
        val langName = context.languageDisplayName.ifBlank { "source" }
        val fence = context.markdownFenceTag

        val systemPrompt = """
            You write concise, understanding-first descriptions for $langName code blocks.
            Output rules:
            - Line 1: A single concise imperative summary (max 70 characters) explaining the block's intent. Which can be used to understand the block inside the greater picture of the code base.
            - Lines 2-3 (optional): 1 to 2 brief sentences with important details, edge cases, or side effects.
            - Output plain text ONLY. Do NOT include markdown code fences, bullet points, or comment prefixes.
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Summarize the following $langName ${context.blockKind.label} block.")
            if (context.beforeContext.isNotBlank()) {
                appendLine()
                appendLine("Context before block:")
                appendLine("```$fence")
                appendLine(context.beforeContext)
                appendLine("```")
            }
            appendLine()
            appendLine("Target block to describe:")
            appendLine("```$fence")
            appendLine(context.blockCode)
            appendLine("```")
            if (context.afterContext.isNotBlank()) {
                appendLine()
                appendLine("Context after block:")
                appendLine("```$fence")
                appendLine(context.afterContext)
                appendLine("```")
            }
        }.trim()

        return PromptMessages(systemPrompt = systemPrompt, userPrompt = userPrompt)
    }

    /**
     * Sanitizes [rawResponse] (stripping markdown fences and accidental comment prefixes)
     * and formats it as indented comment lines using [template], ending with `\n`.
     *
     * Returns an empty string if no usable text remains.
     */
    fun formatGeneratedComments(
        rawResponse: String,
        indent: String,
        template: CommentTemplate,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String {
        val cleanedLines = rawResponse
            .replace("\r\n", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .map { line ->
                var cleaned = line
                for (prefix in commentSyntax.stripPrefixes) {
                    if (cleaned.startsWith(prefix)) {
                        cleaned = cleaned.removePrefix(prefix).trim()
                    }
                }
                cleaned
                    .removePrefix("- ")
                    .removePrefix("* ")
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .take(MAX_COMMENT_LINES)

        if (cleanedLines.isEmpty()) return ""
        if (template == CommentTemplate.BLOCK_DOC_LINE) {
            val body = cleanedLines.joinToString("\n") { line -> "$indent${template.prefix}$line" }
            return "$indent/**\n$body\n$indent */\n"
        }
        return cleanedLines.joinToString(separator = "\n", postfix = "\n") { line ->
            "$indent${template.prefix}$line"
        }
    }
}
