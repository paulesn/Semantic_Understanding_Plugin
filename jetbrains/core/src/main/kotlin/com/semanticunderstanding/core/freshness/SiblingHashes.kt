package com.semanticunderstanding.core.freshness

/**
 * Gives verified hashes back to the descriptions they were recorded for.
 *
 * Descriptions in one file with the same name and wording, called siblings, have identity keys that only differ in a
 * counter. As soon as one of them is added, removed, or moved, others get a key that was used for another one before.
 */
internal object SiblingHashes {

    /**
     * Returns what has to be changed about the recorded hashes, by identity key, so that each of [descriptions] has its own
     * again. `null` stands for a hash to be forgotten because it belongs to a sibling with another key by now.
     *
     * @param storedHashes Verified hashes in the hash file by identity key.
     * @param unsavedHashes Those verified since the last save, which replace the former, `null` for forgotten ones.
     * @param inheritedHash Hash of a description whose current code is not a recorded one, given the hash recorded for its
     *   key.
     */
    fun reassign(
        descriptions: List<BlockDescription>,
        storedHashes: Map<String, String>,
        unsavedHashes: Map<String, String?>,
        inheritedHash: (BlockDescription, String?) -> String?,
    ): Map<String, String?> {
        val recorded = storedHashes + unsavedHashes
        val verifiedCodes = codesOf(storedHashes) + codesOf(unsavedHashes)
        val owned = descriptions.associate { description ->
            val key = description.key
            key to if (description.code in verifiedCodes) description.bodyHash else inheritedHash(description, recorded[key])
        }
        val moved = owned.filter { (key, hash) -> hash != null && hash != recorded[key] }
        val codesOfMoved = codesOf(moved)
        val codesOfAll = codesOf(owned)
        val forgotten = recorded.filter { (key, hash) ->
            // Hashes under keys without a description stay for the case that it comes back, unless they have moved
            val codesOfOthers = if (key in owned) codesOfMoved else codesOfAll
            hash != null && owned[key] == null && BlockIdentityKey.codeKeyOf(key, hash) in codesOfOthers
        }
        return moved + forgotten.mapValues { null }
    }

    /** The codes that [hashes] by identity key belong to, see [BlockIdentityKey.codeKeyOf]. */
    fun codesOf(hashes: Map<String, String?>): Set<String> =
        hashes.mapNotNullTo(HashSet()) { (key, hash) -> hash?.let { BlockIdentityKey.codeKeyOf(key, it) } }
}
