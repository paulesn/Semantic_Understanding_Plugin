package com.semanticunderstanding.rustrover.llm

import com.semanticunderstanding.rustrover.blocks.CommentTemplate

/**
 * System and user prompt messages sent to an LLM provider.
 */
data class PromptMessages(
    val systemPrompt: String,
    val userPrompt: String,
)

/**
 * Builds concise prompts for generating Rust semantic block descriptions and formats
 * raw LLM responses into clean, indented Rust comments.
 */
object LlmPromptBuilder {

    private const val MAX_COMMENT_LINES = 4

    /**
     * Constructs system and user prompts for summarizing [context].
     */
    fun buildPrompt(context: BlockContext): PromptMessages {
        val systemPrompt = """
            You write concise, understanding-first descriptions for Rust code blocks.
            Output rules:
            - Line 1: A single concise imperative summary (max 70 characters) explaining the block's intent.
            - Lines 2-3 (optional): 1 to 2 brief sentences with important details, edge cases, or side effects.
            - Output plain text ONLY. Do NOT include markdown code fences, bullet points, or `///` / `//` comment prefixes.
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("Summarize the following Rust ${context.blockKind.label} block.")
            if (context.beforeContext.isNotBlank()) {
                appendLine()
                appendLine("Context before block:")
                appendLine("```rust")
                appendLine(context.beforeContext)
                appendLine("```")
            }
            appendLine()
            appendLine("Target block to describe:")
            appendLine("```rust")
            appendLine(context.blockCode)
            appendLine("```")
            if (context.afterContext.isNotBlank()) {
                appendLine()
                appendLine("Context after block:")
                appendLine("```rust")
                appendLine(context.afterContext)
                appendLine("```")
            }
        }.trim()

        return PromptMessages(systemPrompt = systemPrompt, userPrompt = userPrompt)
    }

    /**
     * Sanitizes [rawResponse] (stripping markdown fences and accidental comment prefixes)
     * and formats it as indented Rust comment lines using [template], ending with `\n`.
     *
     * Returns an empty string if no usable text remains.
     */
    fun formatGeneratedComments(
        rawResponse: String,
        indent: String,
        template: CommentTemplate,
    ): String {
        val cleanedLines = rawResponse
            .replace("\r\n", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .map { line ->
                line
                    .removePrefix("///")
                    .removePrefix("//!")
                    .removePrefix("//")
                    .removePrefix("- ")
                    .removePrefix("* ")
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .take(MAX_COMMENT_LINES)

        if (cleanedLines.isEmpty()) return ""
        return cleanedLines.joinToString(separator = "\n", postfix = "\n") { line ->
            "$indent${template.prefix}$line"
        }
    }
}
