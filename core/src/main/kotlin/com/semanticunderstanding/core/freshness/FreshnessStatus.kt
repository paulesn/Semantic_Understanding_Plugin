package com.semanticunderstanding.core.freshness

/**
 * Indicates whether a block's description matches its current implementation.
 */
enum class FreshnessStatus {
    /** Block has no explicit description, or freshness cannot be determined. */
    UNKNOWN,

    /** Description matches the recorded code hash (or was verified / updated alongside the code). */
    FRESH,

    /** Code inside the block changed since the description was last written or verified. */
    STALE,
}

/**
 * Line-number-independent identity key for a semantic block in [SemanticHashStore].
 *
 * Uses relative file path, enclosing symbol/kind hint, and a short hash of the block's
 * summary/description (plus an occurrence index to disambiguate identical summaries).
 */
data class BlockIdentityKey(
    val relativeFilePath: String,
    val scopeHint: String,
    val summaryHash: String,
    val occurrenceIndex: Int = 0,
) {
    /** Canonical string key used in `.idea/semantic-hashes.json`. */
    fun toStorageKey(): String = "$relativeFilePath::$scopeHint::$summaryHash#$occurrenceIndex"
}
