package com.semanticunderstanding.core.lang

/**
 * Pure line-based helper for languages using `/** ... */` doc comments (JavaDoc, KDoc, JSDoc)
 * and `@Annotation` decorators (Java, Kotlin, TypeScript).
 */
object BlockDocCommentHelper {

    /**
     * Extracted prose comment lines together with the 0-based line index of the first comment line.
     */
    data class ExtractedComments(
        val lines: List<String>,
        val firstCommentLine: Int?,
    )

    /**
     * Extracts leading `/** ... */` doc comments or `//` line comments associated with a PSI
     * element spanning [elementStartLine]..[endLine].
     *
     * Handles:
     * 1. `/** ... */` doc blocks starting inside [elementStartLine]..[endLine] (in Java and Kotlin
     *    PSI, doc comments and `@Annotations` are children inside declaration text ranges).
     * 2. Immediately preceding `/** ... */` doc blocks above [elementStartLine] (skipping `@Annotations`).
     * 3. Contiguous `//` line comments immediately above [elementStartLine] (excluding `// @` markers).
     */
    fun extractLeadingCommentsFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): ExtractedComments {
        if (elementStartLine !in lines.indices) return ExtractedComments(emptyList(), null)

        // 1. Leading /** ... */ doc comment inside the element's own range
        val maxForward = endLine.coerceAtMost(lines.lastIndex)
        var forwardLine = elementStartLine
        while (forwardLine <= maxForward) {
            val trimmed = lines[forwardLine].trim()
            when {
                trimmed.startsWith("/**") -> {
                    val parsed = parseDocBlockForward(lines, forwardLine, maxForward)
                    if (parsed.lines.isNotEmpty()) return parsed
                    break
                }
                trimmed.startsWith("@") || trimmed.isEmpty() -> forwardLine++
                else -> break
            }
        }

        // 2. Immediately preceding /** ... */ doc block above elementStartLine
        var backLine = elementStartLine - 1
        while (backLine >= 0 && lines[backLine].trim().startsWith("@")) {
            backLine--
        }
        if (backLine >= 0 && lines[backLine].trim().endsWith("*/")) {
            val docStart = findDocBlockStartBackward(lines, backLine)
            if (docStart != null) {
                val parsed = parseDocBlockForward(lines, docStart, backLine)
                if (parsed.lines.isNotEmpty()) return parsed
            }
        }

        // 3. Contiguous `//` line comments immediately above elementStartLine (excluding @step/@end)
        val lineComments = mutableListOf<String>()
        var firstLineComment: Int? = null
        backLine = elementStartLine - 1
        while (backLine >= 0) {
            val trimmed = lines[backLine].trim()
            if (trimmed.startsWith("//") && !trimmed.startsWith("// @")) {
                firstLineComment = backLine
                lineComments.add(0, trimmed.removePrefix("//").trim())
                backLine--
            } else {
                break
            }
        }
        return ExtractedComments(lineComments, firstLineComment)
    }

    /**
     * Extracts a clean single-line declaration header (skipping leading `/** ... */` doc blocks,
     * `//` comments, and `@Annotation` lines) up to the opening `{` (or `=` for single-expression
     * Kotlin functions).
     */
    fun extractDeclarationHeaderFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): String? {
        if (elementStartLine !in lines.indices) return null
        val maxLine = endLine.coerceAtMost(lines.lastIndex)
        var line = elementStartLine
        var inBlockComment = false

        while (line <= maxLine) {
            val trimmed = lines[line].trim()
            if (inBlockComment) {
                if (trimmed.contains("*/")) {
                    inBlockComment = false
                }
                line++
                continue
            }
            when {
                trimmed.isEmpty() || trimmed.startsWith("//") -> line++
                trimmed.startsWith("/*") -> {
                    if (!trimmed.contains("*/")) {
                        inBlockComment = true
                    }
                    line++
                }
                trimmed.startsWith("@") -> line++
                else -> break
            }
        }
        if (line > maxLine) return null

        val headerParts = mutableListOf<String>()
        while (line <= maxLine) {
            val trimmed = lines[line].trim()
            val braceIdx = trimmed.indexOf('{')
            if (braceIdx >= 0) {
                val beforeBrace = trimmed.substring(0, braceIdx).trim()
                if (beforeBrace.isNotEmpty()) headerParts.add(beforeBrace)
                break
            }
            if (trimmed.isNotEmpty()) headerParts.add(trimmed)
            if (headerParts.size >= 4) break
            line++
        }

        val joined = headerParts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        return joined.ifEmpty { null }
    }

    private fun findDocBlockStartBackward(lines: List<String>, endLine: Int): Int? {
        var i = endLine
        while (i >= 0) {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("/**")) return i
            if (trimmed.startsWith("/*")) return null // Plain /* ... */ block comment, not doc comment
            i--
        }
        return null
    }

    private fun parseDocBlockForward(
        lines: List<String>,
        startLine: Int,
        maxLine: Int,
    ): ExtractedComments {
        val proseLines = mutableListOf<String>()
        var i = startLine
        while (i <= maxLine) {
            var content = lines[i].trim()
            val isFirst = i == startLine
            val isLast = content.endsWith("*/")

            if (isFirst) {
                content = content.removePrefix("/**")
            }
            if (isLast) {
                content = content.removeSuffix("*/")
            }
            content = content.trim()
            if (!isFirst && content.startsWith("*")) {
                content = content.removePrefix("*").trim()
            }

            // Stop collecting prose when JavaDoc/KDoc tags (@param, @return, @throws, etc.) begin
            if (content.startsWith("@")) {
                if (isLast) break
                // Skip remaining tag lines until closing */
                while (i < maxLine && !lines[i].trim().endsWith("*/")) {
                    i++
                }
                break
            }

            if (content.isNotEmpty()) {
                proseLines.add(content)
            }
            if (isLast) break
            i++
        }
        return ExtractedComments(proseLines, if (proseLines.isNotEmpty()) startLine else null)
    }
}
