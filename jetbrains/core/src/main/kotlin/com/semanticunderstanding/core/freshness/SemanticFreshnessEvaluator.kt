package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.blocks.SemanticBlock

/**
 * The description of a [block], reduced to what decides on whether it still matches the code.
 *
 * @property key Identity key of the block, see [BlockIdentityKey.toStorageKey].
 * @property bodyHash Hash of the code described.
 * @property commentText Lines of the description without indentation.
 * @property commentLines 0-based lines of the description.
 * @property codeLines 0-based lines of the block that contain code. Only needed for descriptions that were never verified.
 */
class BlockDescription(
    val block: SemanticBlock,
    val key: String,
    val bodyHash: String,
    val commentText: String,
    val commentLines: IntRange,
    val codeLines: Lazy<Set<Int>>,
) {
    /** See [BlockIdentityKey.codeKeyOf]. */
    val code: String get() = BlockIdentityKey.codeKeyOf(key, bodyHash)
}

/**
 * What a description was found to be when its code was the one hashed to [bodyHash].
 *
 * @property formerHash Hash of the code it was verified against before its block was renamed, as long as the [status] is unknown.
 */
data class Judgement(val bodyHash: String, val status: FreshnessStatus, val formerHash: String? = null)

/**
 * What was found out about a description with certain code.
 *
 * @property text Its lines without indentation.
 * @property verifiedHash Hash of the code it was last verified against, if any.
 * @property time When its lines were last changed, if only that showed it to be older than the code.
 */
data class KnownDescription(val text: String, val verifiedHash: String? = null, val time: Long? = null)

/**
 * Outcome of [SemanticFreshnessEvaluator.evaluate].
 *
 * @property judgements Status of each description by identity key.
 * @property verified Changes of the verified code hashes by identity key, `null` for those to be forgotten. Contains the
 *   baselines of hand-written descriptions that were found to be fresh, so that the next change of the code makes them
 *   stale.
 * @property known What has to be remembered about the descriptions by their [code][BlockIdentityKey.codeKeyOf].
 * @property hidden Descriptions that are still in the file although their blocks were not found.
 * @property needsBlame Whether a description could not be judged without knowing the age of its lines.
 */
class FreshnessEvaluation(
    val judgements: Map<String, Judgement>,
    val verified: Map<String, String?>,
    val known: Map<String, KnownDescription>,
    val hidden: List<HiddenDescription>,
    val needsBlame: Boolean,
)

/** Decides whether descriptions still match the code. */
object SemanticFreshnessEvaluator {

    /**
     * Judges [descriptions], which must be all those of a file: a verified hash decides if there is one, otherwise the age
     * of the description compared to the code.
     *
     * @param lines Lines of the file.
     * @param storedHashes Hashes of the code against which the descriptions of the file were last verified, by identity key.
     * @param unsavedHashes Those verified since the last save, which replace the former, `null` for forgotten ones.
     * @param lineTimestamps Age of the lines as returned by [GitBlameProcess.run], `null` as long as it is unknown.
     * @param known What earlier evaluations found out about a description with the given
     *   [code][BlockIdentityKey.codeKeyOf].
     * @param previous Outcome of the last evaluation by identity key. A status is kept until the age is known.
     * @param hidden Those found by the last evaluation, and those inserted since whose block was not found.
     */
    fun evaluate(
        descriptions: List<BlockDescription>,
        lines: List<String>,
        storedHashes: Map<String, String>,
        unsavedHashes: Map<String, String?>,
        lineTimestamps: Map<Int, Long>?,
        known: (String) -> KnownDescription?,
        previous: Map<String, Judgement>,
        hidden: List<HiddenDescription> = emptyList(),
    ): FreshnessEvaluation {
        val history = DescriptionHistory(descriptions, lines, previous, known, hidden)
        val verified = SiblingHashes.reassign(descriptions, storedHashes, unsavedHashes) { description, recorded ->
            val last = history.previousOf(description)
            val hash = recorded.takeIf { last != null }
            // If nothing is recorded anymore about unchanged code, somebody wants it to be judged anew
            if (last?.bodyHash == description.bodyHash) hash else hash ?: history.knownOf(description)?.verifiedHash
        }.toMutableMap()
        val hashes = storedHashes + unsavedHashes + verified
        val newlyKnown = mutableMapOf<String, KnownDescription>()
        var needsBlame = false

        fun statusOf(description: BlockDescription): FreshnessStatus {
            val text = description.commentText
            val hash = hashes[description.key]
            if (hash == description.bodyHash) {
                newlyKnown[description.code] = KnownDescription(text, hash)
                return FreshnessStatus.FRESH
            }
            val outdatedTime = history.knownOf(description)?.time
            fun remember(time: Long?) {
                // There may be several descriptions of the same code
                val others = newlyKnown[description.code]
                newlyKnown[description.code] = KnownDescription(text, hash ?: others?.verifiedHash, time ?: others?.time)
            }
            if (hash != null || outdatedTime != null) remember(outdatedTime)
            if (hash != null) return FreshnessStatus.STALE
            if (lineTimestamps == null) {
                needsBlame = true
                if (outdatedTime != null) return FreshnessStatus.STALE
                return history.previousOf(description)?.status ?: FreshnessStatus.UNKNOWN
            }
            val status = GitBlameFreshnessProvider.evaluateFreshness(
                lineTimestamps,
                description.commentLines,
                description.codeLines.value,
            )
            val time = GitBlameFreshnessProvider.newestTime(lineTimestamps, description.commentLines) ?: Long.MAX_VALUE
            if (status == FreshnessStatus.STALE) {
                remember(outdatedTime ?: time)
                history.formerHashOf(description, hashes)?.takeIf { it != description.bodyHash }?.let { verified[description.key] = it }
                return status
            }
            // If the lines are newer although the text is the same, they were only moved or indented with the code
            if (outdatedTime != null && time > outdatedTime) return FreshnessStatus.STALE
            verified[description.key] = description.bodyHash
            newlyKnown[description.code] = KnownDescription(text, description.bodyHash)
            return status
        }

        val judgements = descriptions.associate { description ->
            val status = statusOf(description)
            val formerHash = if (status == FreshnessStatus.UNKNOWN) history.formerHashOf(description, hashes) else null
            description.key to Judgement(description.bodyHash, status, formerHash)
        }
        return FreshnessEvaluation(judgements, verified, newlyKnown, history.hidden, needsBlame)
    }
}
