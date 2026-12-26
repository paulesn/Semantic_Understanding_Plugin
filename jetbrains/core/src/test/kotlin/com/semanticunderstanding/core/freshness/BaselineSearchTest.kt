package com.semanticunderstanding.core.freshness

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.git.FileVersion
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.testing.ParityFixtures
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

/**
 * Checks `testdata/parity/history/search.json`, like `baseline.test.ts` in the VS Code extension, which describes the format. All
 * line numbers in it are 1-based.
 */
class BaselineSearchTest {

    @Test
    fun `starts with the versions that are most likely the right ones`() {
        for ((name, case) in cases.getAsJsonObject("order").entrySet()) {
            val (baseline, versions, expected) = listOf("baseline", "versions", "expected").map { case.asJsonObject[it] }
            val wanted = baseline.asJsonObject["writtenAt"]?.let { Baseline.Written(it.asLong) }
                ?: Baseline.Verified("", baseline.asJsonObject["verifiedAt"].takeUnless { it.isJsonNull }?.asLong)
            assertEquals(name, linesOf(expected), BaselineSearch.versionsToSearch(linesOf(versions).map(::parseVersion), wanted).map { it.commit })
        }
    }

    @Test
    fun `finds the block and puts its code in the place of the current one`() {
        for ((name, element) in cases.getAsJsonObject("blocks").entrySet()) {
            val case = element.asJsonObject
            val former = linesOf(case["former"])
            val current = linesOf(case["current"])
            val blocks = blocksOf(current)
            val index = blocks.indexOfFirst { it.startLine == case["block"].asInt - 1 }
            val range = blocks[index].startLine..blocks[index].endLine
            val outdated = OutdatedBlock(BlockContentHasher.computeIdentityKeys("", blocks)[index].toStorageKey(), current.slice(range))
            val baseline = if (case["baseline"].isJsonPrimitive) {
                Baseline.Written(1)
            } else {
                val (start, end) = case.getAsJsonObject("baseline")["verified"].asString.split("-").map { it.toInt() - 1 }
                Baseline.Verified(BlockContentHasher.computeBodyHash(former, start..end), time = null)
            }
            val found = BaselineSearch.findFormerBlock(former, blocksOf(former), CommentSyntax.C_STYLE, baseline, outdated)
            val expected = case["found"].takeUnless { it.isJsonNull }?.asString
            assertEquals(name, expected, found?.let { "${it.startLine + 1}-${it.endLine + 1}" })
            if (found != null) {
                val code = former.subList(found.startLine, found.endLine + 1)
                assertEquals(name, linesOf(case["left"]), BaselineSearch.withFormerCode(current, range, code))
            }
        }
    }

    @Test
    fun `tells what became of it`() {
        fun baselineOf(case: JsonObject) = if (case["baseline"].asString == "written") Baseline.Written(1) else Baseline.Verified("", null)
        for ((name, element) in cases.getAsJsonObject("messages").entrySet()) {
            val case = element.asJsonObject
            val fields = case.getAsJsonObject("missing")
            fun number(name: String) = fields[name]?.asInt
            val missing =
                SearchOutcome.Missing(fields["obstacle"]?.asString, number("unfinished"), number("searched") ?: 0, number("unreadable") ?: 0)
            assertEquals(name, case["expected"].asString, missing.describe(baselineOf(case), "a.rs"))
        }
        for ((name, element) in cases.getAsJsonObject("origins").entrySet()) {
            val case = element.asJsonObject
            val version = case["version"].takeUnless { it.isJsonNull }?.let { parseVersion(it.asString) }
            assertEquals(name, case["expected"].asString, SearchOutcome.describeOrigin(baselineOf(case), version))
        }
    }

    private fun parseVersion(version: String): FileVersion =
        version.split(" ").let { (commit, time, blob) -> FileVersion(commit, time.toLong(), blob) }

    private fun blocksOf(lines: List<String>): List<SemanticBlock> = SemanticBlockParser.parse(lines.joinToString("\n"))

    private val cases: JsonObject by lazy {
        JsonParser.parseString(Files.readString(ParityFixtures.root().resolve("history").resolve("search.json"))).asJsonObject
    }

    private fun linesOf(array: JsonElement): List<String> = (array as JsonArray).map { it.asString }
}
