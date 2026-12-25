package com.semanticunderstanding.core.fade

import com.semanticunderstanding.core.lang.CommentSyntax

/** Lexical role of a position in source text. */
enum class LexicalRole { CODE, COMMENT, STRING }

/**
 * Classifies every offset of a source text as code, comment, or string literal, using nothing but a
 * [CommentSyntax]. This keeps identifier matching independent of a language's PSI, which text-based language
 * modules (C++) do not have.
 */
class LexicalMap private constructor(private val spans: List<Span>) {

    private data class Span(val start: Int, val end: Int, val role: LexicalRole)

    /** Returns the role of the character at [offset]. */
    fun roleAt(offset: Int): LexicalRole {
        val index = spans.binarySearch { span ->
            when {
                span.end <= offset -> -1
                span.start > offset -> 1
                else -> 0
            }
        }
        return if (index >= 0) spans[index].role else LexicalRole.CODE
    }

    companion object {
        /** Scans [text] once, using the comment and string delimiters described by [syntax]. */
        fun scan(text: CharSequence, syntax: CommentSyntax): LexicalMap =
            LexicalMap(Scanner(text, syntax).apply { scanCode(0, insideInterpolation = false) }.spans)
    }

    private class Scanner(private val text: CharSequence, syntax: CommentSyntax) {

        val spans = mutableListOf<Span>()

        private val lineCommentPrefixes =
            (listOf(syntax) + syntax.alternates).filter { it.lineSuffix.isEmpty() }.map { it.linePrefix }
        private val hasBlockComments = syntax.linePrefix == "//"
        private val hasNestedComments = syntax.nestedBlockComments
        private val singleQuotedStrings = syntax.singleQuotedStrings
        private val multiLineDelimiters = syntax.multiLineStringDelimiters.sortedByDescending { it.length }

        /**
         * Rust and C++ have no dedicated multi-line delimiter: their `"..."` literals may span lines, they have raw
         * string prefixes, and they do not interpolate `${...}`.
         */
        private val isSystemsSyntax = hasBlockComments && multiLineDelimiters.isEmpty()

        /**
         * Scans code from [start] to the end of the text or, when [insideInterpolation], to the `}` closing a
         * `${...}` inside a string. Returns the offset where scanning stopped.
         */
        fun scanCode(start: Int, insideInterpolation: Boolean): Int {
            var i = start
            var braceDepth = 0
            while (i < text.length) {
                val literalEnd = scanCommentAt(i) ?: scanStringAt(i)
                if (literalEnd != null) {
                    i = literalEnd
                    continue
                }
                when (text[i]) {
                    '{' -> braceDepth++
                    '}' -> if (insideInterpolation && braceDepth == 0) return i else braceDepth--
                }
                i++
            }
            return i
        }

        private fun scanCommentAt(i: Int): Int? {
            val end = when {
                lineCommentPrefixes.any { text.startsWith(it, i) } -> lineEnd(i)
                hasBlockComments && text.startsWith("/*", i) -> blockCommentEnd(i)
                else -> return null
            }
            spans.add(Span(i, end, LexicalRole.COMMENT))
            return end
        }

        private fun scanStringAt(i: Int): Int? {
            multiLineDelimiters.firstOrNull { text.startsWith(it, i) }?.let { delimiter ->
                return scanDelimited(i, delimiter, spansLines = true)
            }
            return when (text[i]) {
                '"' -> scanDelimited(i, "\"", spansLines = isSystemsSyntax)
                '\'' -> if (singleQuotedStrings) scanDelimited(i, "'", spansLines = false) else scanCharLiteral(i)
                'r', 'R' -> if (isSystemsSyntax) scanRawString(i) else null
                else -> null
            }
        }

        private fun scanDelimited(start: Int, delimiter: String, spansLines: Boolean): Int {
            var segmentStart = start
            var i = start + delimiter.length
            while (i < text.length) {
                when {
                    text[i] == '\\' -> i += 2
                    text.startsWith(delimiter, i) -> {
                        i += delimiter.length
                        spans.add(Span(segmentStart, i, LexicalRole.STRING))
                        return i
                    }
                    // An unterminated literal must not swallow the rest of the file while it is being typed.
                    text[i] == '\n' && !spansLines -> break
                    isInterpolationStart(i, spansLines) -> {
                        spans.add(Span(segmentStart, i + 2, LexicalRole.STRING))
                        i = scanCode(i + 2, insideInterpolation = true)
                        segmentStart = i
                    }
                    else -> i++
                }
            }
            val end = i.coerceAtMost(text.length)
            if (end > segmentStart) spans.add(Span(segmentStart, end, LexicalRole.STRING))
            return end
        }

        private fun isInterpolationStart(i: Int, spansLines: Boolean): Boolean {
            if (isSystemsSyntax || !text.startsWith("\${", i)) return false
            val limit = if (spansLines) text.length else lineEnd(i)
            return text.indexOf('}', i) in i until limit
        }

        /** Skips `'x'` and `'\n'` but not Rust lifetimes (`'a`) or C++ digit separators (`1'000`). */
        private fun scanCharLiteral(start: Int): Int? {
            val close = if (text.getOrNull(start + 1) == '\\') {
                text.indexOf('\'', start + 3)
            } else {
                (start + 2).takeIf { text.getOrNull(it) == '\'' } ?: -1
            }
            if (close < 0 || close > lineEnd(start)) return null
            spans.add(Span(start, close + 1, LexicalRole.STRING))
            return close + 1
        }

        /** Scans Rust `r#"..."#` (optionally `br`/`cr`) and C++ `R"tag(...)tag"` (optionally encoding-prefixed). */
        private fun scanRawString(start: Int): Int? {
            var wordStart = start
            while (wordStart > 0 && isIdentifierPart(text[wordStart - 1])) wordStart--
            val prefix = text.subSequence(wordStart, start).toString()

            val quote: Int
            val terminator: String
            if (text[start] == 'r') {
                if (prefix !in RUST_RAW_PREFIXES) return null
                var hashEnd = start + 1
                while (text.getOrNull(hashEnd) == '#') hashEnd++
                quote = hashEnd
                terminator = "\"" + "#".repeat(hashEnd - start - 1)
            } else {
                if (prefix !in CPP_RAW_PREFIXES) return null
                quote = start + 1
                val paren = text.indexOf('(', quote)
                if (paren < 0 || paren > lineEnd(start)) return null
                terminator = ")" + text.subSequence((quote + 1).coerceAtMost(paren), paren) + "\""
            }
            if (text.getOrNull(quote) != '"') return null

            val end = endOf(terminator, quote + 1)
            spans.add(Span(start, end, LexicalRole.STRING))
            return end
        }

        private fun lineEnd(offset: Int): Int = text.indexOf('\n', offset).let { if (it < 0) text.length else it }

        private fun blockCommentEnd(start: Int): Int {
            var openComments = 1
            var i = start + 2
            while (i < text.length && openComments > 0) {
                when {
                    text.startsWith("*/", i) -> openComments--
                    hasNestedComments && text.startsWith("/*", i) -> openComments++
                    else -> {
                        i++
                        continue
                    }
                }
                i += 2
            }
            return i
        }

        private fun endOf(terminator: String, from: Int): Int =
            text.indexOf(terminator, from).let { if (it < 0) text.length else it + terminator.length }

        private companion object {
            val RUST_RAW_PREFIXES = setOf("", "b", "c")
            val CPP_RAW_PREFIXES = setOf("", "L", "u", "U", "u8")
        }
    }
}

/** Whether [char] can be part of an identifier in any supported language. */
internal fun isIdentifierPart(char: Char): Boolean = char.isLetterOrDigit() || char == '_' || char == '$'
