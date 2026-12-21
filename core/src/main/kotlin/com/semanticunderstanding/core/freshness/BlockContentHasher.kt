package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.CommentSyntax
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Computes normalized SHA-256 content hashes and stable [BlockIdentityKey]s for semantic blocks.
 *
 * Body hashing strips blank lines, leading/trailing whitespace, and comment-only lines so
 * formatting (`rustfmt`), re-indentation, or inline notes do not trigger false staleness.
 */
object BlockContentHasher {

    private val endMarkerRegex = Regex("""^\s*(@end|endregion)\b.*$""")

    /**
     * Separates [block]'s 0-based line span into `(commentRange, bodyRange)`.
     */
    fun splitCommentAndBodyLines(
        block: SemanticBlock,
        lines: List<String>,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): Pair<IntRange, IntRange> {
        if (lines.isEmpty()) return IntRange.EMPTY to IntRange.EMPTY
        val start = block.startLine.coerceIn(0, lines.lastIndex)
        val end = block.endLine.coerceIn(start, lines.lastIndex)

        var lastCommentLine = start - 1
        var line = start
        var inBlockDoc = false
        while (line <= end) {
            val trimmed = lines[line].trim()
            if (inBlockDoc) {
                lastCommentLine = line
                if (trimmed.contains("*/")) {
                    inBlockDoc = false
                }
                line++
                continue
            }
            val isLineComment = commentSyntax.extractCommentBody(trimmed) != null
            val isBlockDocStart = trimmed.startsWith("/**")
            when {
                isLineComment -> {
                    lastCommentLine = line
                    line++
                }
                isBlockDocStart -> {
                    lastCommentLine = line
                    if (!trimmed.contains("*/")) {
                        inBlockDoc = true
                    }
                    line++
                }
                trimmed.isEmpty() && lastCommentLine >= start -> {
                    line++
                }
                else -> break
            }
        }

        val commentRange = if (lastCommentLine >= start) start..lastCommentLine else IntRange.EMPTY
        val bodyStart = (lastCommentLine + 1).coerceAtMost(end)
        val bodyRange = if (bodyStart <= end) bodyStart..end else IntRange.EMPTY
        return commentRange to bodyRange
    }

    /**
     * Computes a 12-hex-character SHA-256 hash of the normalized code lines in [bodyRange].
     */
    fun computeBodyHash(
        lines: List<String>,
        bodyRange: IntRange,
        commentSyntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String {
        if (bodyRange.isEmpty() || lines.isEmpty()) return sha256Prefix12("")
        val normalized = buildString {
            var inBlockComment = false
            for (idx in bodyRange) {
                if (idx !in lines.indices) continue
                val trimmed = lines[idx].trim()
                if (trimmed.isEmpty()) continue
                if (inBlockComment) {
                    if (trimmed.contains("*/")) inBlockComment = false
                    continue
                }
                if (trimmed.startsWith("/*")) {
                    if (!trimmed.contains("*/")) inBlockComment = true
                    continue
                }
                val commentBody = commentSyntax.extractCommentBody(trimmed)
                if (commentBody != null) {
                    if (endMarkerRegex.matches(commentBody)) continue
                    continue
                }
                append(trimmed.replace(Regex("\\s+"), " "))
                append('\n')
            }
        }
        return sha256Prefix12(normalized)
    }

    /**
     * Computes a 12-hex-character SHA-256 hash of a block's normalized summary and description.
     */
    fun computeSummaryHash(summary: String, description: String): String {
        val normalized = (summary.trim() + "\n" + description.trim()).replace(Regex("\\s+"), " ").trim()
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
