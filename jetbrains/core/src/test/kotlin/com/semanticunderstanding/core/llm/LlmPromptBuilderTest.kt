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

    @Test
    fun `removes delimiters of any comment style from the response`() {
        assertEquals(
            listOf("Loads the config.", "Falls back to defaults."),
            LlmPromptBuilder.cleanResponse("\"\"\"Loads the config.\n\nFalls back to defaults.\"\"\"", CommentSyntax.HASH_STYLE),
        )
        assertEquals(
            listOf("Navigation header"),
            LlmPromptBuilder.cleanResponse("{/* @step: Navigation header */}", CommentSyntax.JSX_STYLE),
        )
        assertEquals(
            listOf("Parses input."),
            LlmPromptBuilder.cleanResponse("/** Parses input. */", CommentSyntax.C_STYLE),
        )
    }

    @Test
    fun `leaves out lines that would mean something to the plugin or to tools`() {
        fun clean(response: String, syntax: CommentSyntax) = LlmPromptBuilder.cleanResponse(response, syntax)
        val expected = listOf("Load data", "From disk.")
        // Models imitate the markers in the code around the block
        assertEquals(expected, clean("// @step(io): Load data\n// @desc: From disk.\n// @end", CommentSyntax.C_STYLE))
        assertEquals(expected, clean("Load data\n- @end\nregion Other\n#endregion\nFrom disk.", CommentSyntax.C_STYLE))
        assertEquals(emptyList<String>(), clean("@ts-nocheck\nLoad data // eslint-disable-line", CommentSyntax.JS_STYLE))
        assertEquals(listOf("Load data"), clean("Load data\n# type: ignore", CommentSyntax.HASH_STYLE))
    }

    @Test
    fun `removes control characters`() {
        assertEquals(
            listOf("Load data\tfrom [1mdisk"),
            LlmPromptBuilder.cleanResponse("\u202eLoad\u0000 data\u2066\tfrom \u001b[1mdisk", CommentSyntax.C_STYLE),
        )
    }

    @Test
    fun `every line break ends a line of the answer`() {
        for (lineBreak in listOf("\n", "\r", "\r\n", "\u0085", "\u2028", "\u2029")) {
            assertEquals(
                listOf("Sum up.", "injected();"),
                LlmPromptBuilder.cleanResponse("Sum up.${lineBreak}injected();", CommentSyntax.C_STYLE),
            )
        }
    }

    @Test
    fun `formats generated docstrings and JSX comments`() {
        assertEquals(
            "    \"\"\"Loads the config.\n\n    Falls back to defaults.\n    \"\"\"\n",
            LlmPromptBuilder.formatGeneratedComments(
                rawResponse = "Loads the config.\nFalls back to defaults.",
                indent = "    ",
                template = CommentTemplate.DOCSTRING,
                commentSyntax = CommentSyntax.HASH_STYLE,
            ),
        )
        assertEquals(
            "  {/* Shows the menu */}\n",
            LlmPromptBuilder.formatGeneratedComments(
                rawResponse = "// Shows the menu",
                indent = "  ",
                template = CommentTemplate.JSX_COMMENT,
                commentSyntax = CommentSyntax.JS_STYLE,
            ),
        )
    }

    @Test
    fun `line comments in hash languages never use slashes`() {
        val formatted = LlmPromptBuilder.formatGeneratedComments(
            rawResponse = "// Retries failed uploads",
            indent = "",
            template = CommentTemplate.LINE_COMMENT,
            commentSyntax = CommentSyntax.HASH_STYLE.copy(stripPrefixes = listOf("#", "//")),
        )
        assertEquals("# Retries failed uploads\n", formatted)
    }

    @Test
    fun `falls back to a neutral language name`() {
        val ctx = BlockContextExtractor.extractFromLines(listOf("a", "b"), 0, 1, SemanticBlockKind.STEP, CommentTemplate.LINE_COMMENT)
        val prompt = LlmPromptBuilder.buildPrompt(ctx)
        assertTrue(prompt.systemPrompt.contains("for source code blocks"))
        assertTrue(prompt.userPrompt.contains("```\na\nb\n```"))
    }
}
