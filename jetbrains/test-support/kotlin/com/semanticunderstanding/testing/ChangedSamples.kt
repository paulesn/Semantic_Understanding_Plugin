package com.semanticunderstanding.testing

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.changes.ChangedBlocks
import com.semanticunderstanding.core.changes.TextVersion
import com.semanticunderstanding.core.editor.BlockExtraction
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import org.junit.Assert.assertEquals
import java.nio.file.Files

/**
 * Compares versions of a file with the golden files shared with the VS Code extension.
 *
 * `testdata/parity/changes/<language>.<ext>` is a file, and `<language>.edits.json` lists edits by their name, each with the
 * texts it replaces and the new ones. `<language>.json` tells what is found when comparing the edited text with the file:
 *
 * - `message`: what the user is told
 * - `blocks`: for each block of the edited text its 1-based lines, `open` if it has changed, `card` if it can be shown as a card
 *   and `code` otherwise, and its name or summary
 * - `openLines`: 1-based lines that have to stay visible
 *
 * @param configure Opens a file with the given name and text in the project of the test.
 */
class ChangedSamples(
    private val support: SemanticLanguageSupport,
    private val configure: (fileName: String, text: String) -> PsiFile,
) {

    /** Asserts that all edits of [language] change what its golden file says. */
    fun assertMatchesGoldenFile(language: String) {
        val directory = ParityFixtures.root().resolve("changes")
        val source = Files.list(directory).use { files ->
            files.filter { it.fileName.toString().startsWith("$language.") && !it.fileName.toString().endsWith(".json") }.toList().single()
        }
        val text = Files.readString(source)
        val psiFile = configure(source.fileName.toString(), "")
        fun versionOf(text: String) = checkNotNull(BlockExtraction.Copy.of(psiFile, support, text)).version()

        val former = versionOf(text)
        val edits = JsonParser.parseString(Files.readString(directory.resolve("$language.edits.json"))).asJsonObject
        val actual = JsonObject()
        for ((name, replacements) in edits.entrySet()) {
            val edited = replacements.asJsonArray.fold(text) { before, replacement ->
                val (from, to) = replacement.asJsonArray.map { it.asString }
                assertEquals("$name: \"$from\" must occur once", 2, before.split(from).size)
                before.replace(from, to)
            }
            actual.add(name, describe(former, versionOf(edited)))
        }
        ParityFixtures.assertGolden(directory.resolve("$language.json"), actual, "changes in $language")
    }

    private fun describe(former: TextVersion, current: TextVersion): JsonObject {
        val result = JsonObject()
        if (former.hasSameLinesAs(current)) {
            result.addProperty("message", "Nothing has changed.")
            return result
        }
        val changes = ChangedBlocks.find(former, current)
        result.addProperty("message", changes.describe("the last commit"))
        result.add("blocks", JsonArray().apply {
            for (block in current.blocks) {
                val state = when (block) {
                    in changes.changed -> "open"
                    in changes.cards -> "card"
                    else -> "code"
                }
                add("${range(block.startLine, block.endLine)} $state ${block.symbolName ?: block.summary}")
            }
        })
        val ranges = changes.openLines.fold(emptyList<IntRange>()) { ranges, line ->
            if (ranges.lastOrNull()?.last == line - 1) ranges.dropLast(1) + listOf(ranges.last().first..line) else ranges + listOf(line..line)
        }
        result.addProperty("openLines", ranges.joinToString(" ") { range(it.first, it.last) })
        return result
    }

    private fun range(start: Int, end: Int): String = if (start == end) "${start + 1}" else "${start + 1}-${end + 1}"
}
