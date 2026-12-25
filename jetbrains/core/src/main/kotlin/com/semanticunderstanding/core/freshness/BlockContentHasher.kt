package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.freshness.normalization.CodeNormalizer
import com.semanticunderstanding.core.lang.CommentInsertionMode
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Computes normalized SHA-256 content hashes and stable [BlockIdentityKey]s for semantic blocks.
 *
 * Body hashes depend on neither formatting nor comments, so running a formatter such as `rustfmt` or adding a note does
 * not make a description stale, see [CodeNormalizer].
 */
object BlockContentHasher {

    private val whitespaceRegex = Regex("\\s+")

    /**
     * Returns the 0-based lines of the description of [block]. Those of a block documented from the inside
     * ([SemanticBlock.docLineRange]) are in the middle of its code.
     */
    fun commentLinesOf(
        block: SemanticBlock,
        lines: List<String>,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): IntRange {
        if (lines.isEmpty()) return IntRange.EMPTY
        val start = block.startLine.coerceIn(0, lines.lastIndex)
        val end = block.endLine.coerceIn(start, lines.lastIndex)
        block.docLineRange?.let { return it }

        var lastCommentLine = start - 1
        var line = start
        while (line <= end) {
            val trimmed = lines[line].trim()
            val isLineComment = commentSyntax.extractCommentBody(trimmed) != null
            // Languages differ in which block comments describe code, but a block only starts with one that does
            val isBlockCommentStart = trimmed.startsWith("/*")
            when {
                isLineComment -> {
                    lastCommentLine = line
                    line++
                }
                isBlockCommentStart -> {
                    val comment = CommentScanner.blockCommentAt(lines.subList(line, end + 1), 0, commentSyntax)
                    lastCommentLine = line + comment.lastIndex
                    line = lastCommentLine + 1
                }
                trimmed.isEmpty() && lastCommentLine >= start -> {
                    line++
                }
                else -> break
            }
        }

        return if (lastCommentLine >= start) start..lastCommentLine else IntRange.EMPTY
    }

    /**
     * Returns a function finding the 0-based lines of a block that contain code, in a file consisting of [lines].
     *
     * Like the body hash, this only looks at the lines of the block, so that it does not matter if something elsewhere in the
     * file is mistaken for a comment, such as `image/` and `*` in JSX text. Only Python needs the rest of the file, to tell
     * whether a string on a line of its own is a docstring or an argument.
     */
    fun codeLineFinder(lines: List<String>, commentSyntax: CommentSyntax): (SemanticBlock) -> Set<Int> {
        if (commentSyntax.docInsertionMode == CommentInsertionMode.INSIDE_BODY_FIRST_LINE) {
            val codeInFile by lazy { CodeNormalizer.codeLines(lines, commentSyntax) }
            return { block -> codeInFile.filterTo(mutableSetOf()) { it in block.startLine..block.endLine } }
        }
        return { block ->
            val range = (block.startLine..block.endLine).filter { it in lines.indices }
            CodeNormalizer.codeLines(range.map(lines::get), commentSyntax).mapTo(mutableSetOf(), range::get)
        }
    }

    /**
     * Computes the normalized body hash of [block], ignoring its description wherever it is located.
     */
    fun computeBlockBodyHash(
        block: SemanticBlock,
        lines: List<String>,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String {
        // Comments and docstrings do not count anyway, but code next to them on the same line does
        return computeBodyHash(lines, block.startLine..block.endLine, commentSyntax)
    }

    /**
     * Computes a 12-hex-character SHA-256 hash of the normalized code lines in [bodyRange].
     */
    fun computeBodyHash(
        lines: List<String>,
        bodyRange: IntRange,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String {
        val code = bodyRange.filter { it in lines.indices }.map(lines::get)
        return sha256Prefix12(CodeNormalizer.normalize(code, commentSyntax))
    }

    /**
     * Computes a 12-hex-character SHA-256 hash of a block's normalized summary and description.
     */
    fun computeSummaryHash(summary: String, description: String): String {
        val normalized = (summary.trim() + "\n" + description.trim()).replace(whitespaceRegex, " ").trim()
        return sha256Prefix12(normalized)
    }

    /**
     * Computes stable [BlockIdentityKey]s for all [blocks] in [relativeFilePath], assigning
     * sequential occurrence indices when multiple blocks share the same `(scopeHint, summaryHash)`.
     */
    fun computeIdentityKeys(
        relativeFilePath: String,
        blocks: List<SemanticBlock>,
    ): List<BlockIdentityKey> {
        val counts = mutableMapOf<Pair<String, String>, Int>()
        return blocks.map { block ->
            val scopeHint = block.symbolName?.trim()?.takeIf { it.isNotEmpty() } ?: block.kind.name
            val summaryHash = computeSummaryHash(block.summary, block.description)
            val pair = scopeHint to summaryHash
            val occurrence = counts.getOrDefault(pair, 0)
            counts[pair] = occurrence + 1
            BlockIdentityKey(
                relativeFilePath = relativeFilePath,
                scopeHint = scopeHint,
                summaryHash = summaryHash,
                occurrenceIndex = occurrence,
            )
        }
    }

    /**
     * Returns the first 12 lowercase hex characters of the SHA-256 digest of [input].
     */
    fun sha256Prefix12(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
