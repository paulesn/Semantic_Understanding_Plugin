package com.semanticunderstanding.core.llm

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.DescriptionCommentFormatter
import com.semanticunderstanding.core.lang.ToolDirectives

/**
 * System and user prompt messages sent to an LLM provider.
 */
data class PromptMessages(
    val systemPrompt: String,
    val userPrompt: String,
)

/**
 * Builds concise prompts for generating semantic block descriptions and turns
 * raw LLM responses into clean, indented comments for the target language.
 */
object LlmPromptBuilder {

    private const val MAX_COMMENT_LINES = 4

    /** Everything that some language treats as the end of a line, and hence of a comment. */
    private val LINE_BREAK = Regex("\\r\\n|[\\n\\r\\u0085\\u2028\\u2029]")

    /** Compilers reject files with some of them, and those for the direction of text make code look like something else. */
    private val CONTROL_CHARACTERS = Regex("[\\x00-\\x08\\x0b-\\x1f\\x7f-\\x9f\\u202a-\\u202e\\u2066-\\u2069]")

    private val STEP_PREFIX = Regex("^@(?:step(?:\\([^)]*\\))?|desc)\\s*:\\s*")

    private val COMMENT_SUFFIXES = listOf("*/}", "*/", "\"\"\"", "'''")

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
     * Sanitizes [rawResponse] and formats it as indented comment lines using [template], ending with `\n`.
     *
     * Returns an empty string if no usable text remains.
     */
    fun formatGeneratedComments(
        rawResponse: String,
        indent: String,
        template: CommentTemplate,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String = DescriptionCommentFormatter.format(cleanResponse(rawResponse, commentSyntax), indent, template, commentSyntax)

    /**
     * Reduces a raw model response to at most [MAX_COMMENT_LINES] plain text lines, removing markdown fences,
     * list bullets, and comment delimiters the model added despite being told not to. Lines that would end or begin
     * a comment-delimited block, or instruct a tool, are left out.
     */
    fun cleanResponse(rawResponse: String, commentSyntax: CommentSyntax): List<String> =
        rawResponse
            .split(LINE_BREAK)
            .map { it.replace(CONTROL_CHARACTERS, "").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .map { stripDelimiters(it, commentSyntax) }
            .filter { it.isNotEmpty() && !SemanticBlockParser.isMarker(it) && !ToolDirectives.matches(it) }
            .take(MAX_COMMENT_LINES)

    private fun stripDelimiters(line: String, commentSyntax: CommentSyntax): String {
        var text = line
        for (prefix in commentSyntax.stripPrefixes) {
            text = text.removePrefix(prefix).trim()
        }
        for (suffix in COMMENT_SUFFIXES) {
            text = text.removeSuffix(suffix).trim()
        }
        return text.replace(STEP_PREFIX, "").removePrefix("- ").removePrefix("* ").trim()
    }
}
