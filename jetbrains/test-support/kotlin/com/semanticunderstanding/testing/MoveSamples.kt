package com.semanticunderstanding.testing

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files

/** A source file in which blocks are moved around. */
class MoveSample(val name: String, val fileName: String, val text: String)

/**
 * The files both products move blocks in: the golden sources, and layouts that put statements, members, or items between two
 * blocks. `testdata/parity/moves/layouts.json` lists the latter by language.
 */
object MoveSamples {

    /** Stands for what may be written between a statement and its next clause. */
    private const val GAP = "~"

    /** Gaps the results are recorded for: none, and a comment. The tests of the VS Code extension go through all of them. */
    private const val GAPS = 2

    /** Preprocessor directives are usually not indented. */
    private val DIRECTIVE = Regex("""^#(?:if|ifdef|elif|else|endif|define|undef|pragma)\b""")

    /** Pieces of the layouts, each given as a list of lines. */
    private class Fragments(
        val fileName: String,
        val frame: List<String>,
        val neighbours: List<List<String>>,
        val gaps: List<List<String>>,
        val fragments: LinkedHashMap<String, List<String>>,
    )

    /** The golden sources of [language] and its layouts. */
    fun of(language: String): List<MoveSample> = goldenSources(language) + layouts(language)

    private fun goldenSources(language: String): List<MoveSample> = ParityFixtures.sources(language)
        .map { MoveSample(it.fileName.toString(), it.fileName.toString(), Files.readString(it)) }

    private fun layouts(language: String): List<MoveSample> {
        val file = ParityFixtures.root().resolve("moves").resolve("layouts.json")
        val layouts: JsonObject = JsonParser.parseString(Files.readString(file)).asJsonObject
        return layouts.getAsJsonArray(language).map { Gson().fromJson(it, Fragments::class.java) }.flatMap { group ->
            val (above, below) = group.neighbours
            group.fragments.flatMap { (name, fragment) ->
                val gaps = if (fragment.any { it.trim() == GAP }) group.gaps.take(GAPS) else listOf(listOf(""))
                gaps.map { gap ->
                    val lines = fill(group.frame, above + fill(fragment, gap) + below)
                    MoveSample("$name, with ${Gson().toJson(gap.joinToString("\n"))}", group.fileName, lines.joinToString("\n"))
                }
            }
        }
    }

    /** Replaces each line consisting of the gap mark by [lines], indented like it, or removes it if there are none. */
    private fun fill(template: List<String>, lines: List<String>): List<String> = template.flatMap { line ->
        when {
            line.trim() != GAP -> listOf(line)
            lines == listOf("") -> emptyList()
            else -> lines.map { if (it.isEmpty() || DIRECTIVE.containsMatchIn(it)) it else line.substringBefore(GAP) + it }
        }
    }
}
