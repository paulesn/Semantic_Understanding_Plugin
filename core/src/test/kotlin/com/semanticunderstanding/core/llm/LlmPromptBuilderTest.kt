package com.semanticunderstanding.core.llm

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [BlockContextExtractor] and [LlmPromptBuilder].
 */
class LlmPromptBuilderTest {

    @Test
    fun `extracts block and surrounding context with clamped bounds`() {
        val lines = listOf(
            "fn outer() {",
            "    let x = 1;",
            "    if x > 0 {",
            "        println!(\"{}\", x);",
            "    }",
            "    let done = true;",
            "}",
        )

        val ctx = BlockContextExtractor.extractFromLines(
            lines = lines,
            startLine = 2,
            endLine = 4,
            kind = SemanticBlockKind.CONTROL_FLOW,
            template = CommentTemplate.LINE_COMMENT,
            linesBefore = 10,
            linesAfter = 10,
        )

        assertEquals("    ", ctx.indent)
        assertEquals("fn outer() {\n    let x = 1;", ctx.beforeContext)
        assertEquals("    if x > 0 {\n        println!(\"{}\", x);\n    }", ctx.blockCode)
        assertEquals("    let done = true;\n}", ctx.afterContext)
    }

    @Test
    fun `formats raw LLM response by stripping fences and comment prefixes`() {
        val raw = """
            ```rust
            /// Validates incoming QASM file list
            // Exits early when no files match the directory scan.
            - Logs the missing directory path to stderr.
            ```
        """.trimIndent()

        val formatted = LlmPromptBuilder.formatGeneratedComments(
            rawResponse = raw,
            indent = "    ",
            template = CommentTemplate.DOC_COMMENT,
        )

        assertEquals(
            "    /// Validates incoming QASM file list\n" +
                "    /// Exits early when no files match the directory scan.\n" +
                "    /// Logs the missing directory path to stderr.\n",
            formatted,
        )
    }

    @Test
    fun `prompt uses language display name and markdown fence tag`() {
        val ctx = BlockContext(
            blockCode = "with open(path) as f:\n    return f.read()",
            beforeContext = "path = resolve_path()",
            afterContext = "",
            blockKind = SemanticBlockKind.RESOURCE,
            commentTemplate = CommentTemplate.HASH_COMMENT,
            indent = "    ",
            languageDisplayName = "Python",
            markdownFenceTag = "python",
        )

        val prompt = LlmPromptBuilder.buildPrompt(ctx)
        assertTrue(prompt.systemPrompt.contains("Python code blocks"))
        assertTrue(prompt.userPrompt.contains("Summarize the following Python RESOURCE block."))
        assertTrue(prompt.userPrompt.contains("```python"))

        val formatted = LlmPromptBuilder.formatGeneratedComments(
            rawResponse = "# Reads file contents safely\n# Closes descriptor automatically.",
            indent = "    ",
            template = CommentTemplate.HASH_COMMENT,
            commentSyntax = CommentSyntax.HASH_STYLE,
        )
        assertEquals(
            "    # Reads file contents safely\n" +
                "    # Closes descriptor automatically.\n",
            formatted,
        )
    }

    @Test
    fun `prompt includes target block and surrounding context`() {
        val ctx = BlockContext(
            blockCode = "if items.is_empty() {\n    return;\n}",
            beforeContext = "let items = load();",
            afterContext = "process(items);",
            blockKind = SemanticBlockKind.CONTROL_FLOW,
            commentTemplate = CommentTemplate.LINE_COMMENT,
            indent = "    ",
        )

        val prompt = LlmPromptBuilder.buildPrompt(ctx)
        assertTrue(prompt.systemPrompt.contains("Line 1"))
        assertTrue(prompt.userPrompt.contains("Context before block:"))
        assertTrue(prompt.userPrompt.contains("if items.is_empty()"))
        assertTrue(prompt.userPrompt.contains("Context after block:"))
    }
}
