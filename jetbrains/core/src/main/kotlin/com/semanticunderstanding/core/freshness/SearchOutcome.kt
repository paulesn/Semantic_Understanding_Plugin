package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.git.FileVersion
import java.time.Instant
import java.time.ZoneId

/** What became of the search for the code of a [Baseline]. */
sealed interface SearchOutcome {

    /**
     * @property code Lines of the block back then.
     * @property version The version of the file it is from, or `null` if there was a copy of the code.
     */
    class Found(val code: List<String>, val version: FileVersion?) : SearchOutcome

    /**
     * @property obstacle Why the history could not be searched, as the end of a sentence.
     * @property unfinished How many versions had to be searched if there was not enough time for all of them.
     * @property searched How many versions were searched.
     * @property unreadable How many could not be read, for example because they were not downloaded.
     */
    data class Missing(
        val obstacle: String? = null,
        val unfinished: Int? = null,
        val searched: Int = 0,
        val unreadable: Int = 0,
    ) : SearchOutcome {

        /** Tells the user why there is nothing to compare the block of the file called [fileName] with. */
        fun describe(baseline: Baseline, fileName: String): String {
            val isVerified = baseline is Baseline.Verified
            val code = "The code that this description was ${if (isVerified) "verified against" else "written for"}"
            if (obstacle != null) return "$code was not found, as $obstacle."
            val sentences = mutableListOf<String>()
            if (unfinished == null) {
                sentences += "$code was not found."
                val history = "in the Git history of $fileName"
                sentences += if (isVerified) "It is neither $history nor kept on this computer." else "It is not $history."
            } else {
                sentences += "$code was not found within $SEARCH_SECONDS seconds."
                sentences += "$searched of $unfinished versions of $fileName were searched."
            }
            if (unreadable > 0) {
                sentences += "$unreadable ${if (unreadable == 1) "version is" else "versions are"} not available on this computer."
            }
            return sentences.joinToString(" ")
        }
    }

    companion object {
        /** How long to search. */
        const val SEARCH_SECONDS = 10

        /** The year 9987, in seconds since the epoch. */
        private const val MAX_TIME = 253_000_000_000

        /** What the code of [baseline] is, together with the [version] of the file it was found in, if any. */
        fun describeOrigin(baseline: Baseline, version: FileVersion?): String {
            val origin =
                if (version == null) "kept on this computer" else listOfNotNull(version.commit.take(7), dateOf(version.time)).joinToString()
            return "${if (baseline is Baseline.Verified) "Verified code" else "Code when it was described"} ($origin)"
        }

        /** Year, month, and day in the time zone of the user, or `null` if the author of a commit has claimed an absurd time. */
        private fun dateOf(time: Long): String? =
            if (time in 1..<MAX_TIME) Instant.ofEpochSecond(time).atZone(ZoneId.systemDefault()).toLocalDate().toString() else null
    }
}
