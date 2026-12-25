package com.semanticunderstanding.core.freshness

/**
 * What is known from earlier evaluations about the descriptions of a file.
 *
 * @param descriptions All descriptions in the file.
 * @param lines Lines of the file.
 * @param previous Outcome of the last evaluation by identity key.
 * @param known What earlier evaluations found out about a description with the given [code][BlockIdentityKey.codeKeyOf].
 * @param hidden Descriptions whose blocks were not found before.
 */
internal class DescriptionHistory(
    descriptions: List<BlockDescription>,
    lines: List<String>,
    private val previous: Map<String, Judgement>,
    known: (String) -> KnownDescription?,
    hidden: List<HiddenDescription>,
) {
    /** Codes found under a key that they did not have before. */
    private val newCodes: Set<String>

    /** Codes that are no longer found under their former key. */
    private val lostCodes: Set<String>

    private val knownByKey = mutableMapOf<String, KnownDescription?>()

    /** Descriptions that are still in the file although their blocks were not found. */
    val hidden: List<HiddenDescription>

    init {
        val currentHashes = descriptions.associate { it.key to it.bodyHash }
        val formerHashes = previous.mapValues { it.value.bodyHash }
        newCodes = SiblingHashes.codesOf(currentHashes.filter { (key, hash) -> formerHashes[key] != hash })
        lostCodes = SiblingHashes.codesOf(formerHashes.filter { (key, hash) -> currentHashes[key] != hash })

        val lastCodes = descriptions.mapTo(mutableListOf()) { description ->
            val lastHash = previousOf(description)?.bodyHash ?: description.bodyHash
            BlockIdentityKey.codeKeyOf(description.key, lastHash).also { code ->
                knownByKey[description.key] = known(code)?.takeIf { it.text == description.commentText }
            }
        }
        val hiddenOnes = HiddenDescriptions(hidden, lines, descriptions)
        val (refound, others) = descriptions
            .filter { previousOf(it) == null && it.code !in lostCodes }
            .partition { knownOf(it) != null }
        refound.forEach { hiddenOnes.take(it, knownOf(it)) }
        // Those that are left belong to descriptions whose code was changed
        others.forEach { knownByKey[it.key] = hiddenOnes.take(it) }

        for ((key, hash) in formerHashes) {
            val code = BlockIdentityKey.codeKeyOf(key, hash)
            if (!lastCodes.remove(code)) known(code)?.let { hiddenOnes.add(key, it) }
        }
        this.hidden = hiddenOnes.remaining()
    }

    /** The last judgement of [description], unless it is new or its key was that of a sibling then. */
    fun previousOf(description: BlockDescription): Judgement? = previous[description.key]?.takeIf {
        val isMoved = BlockIdentityKey.codeKeyOf(description.key, it.bodyHash) in newCodes || description.code in lostCodes
        it.bodyHash == description.bodyHash || !isMoved
    }

    /** What was last found out about [description], wherever it was. */
    fun knownOf(description: BlockDescription): KnownDescription? = knownByKey[description.key]
}
