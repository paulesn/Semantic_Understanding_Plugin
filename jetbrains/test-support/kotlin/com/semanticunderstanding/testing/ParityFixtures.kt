package com.semanticunderstanding.testing

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.editor.BlockExtraction
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.split.InlineCommentEntry
import com.semanticunderstanding.core.split.InlineCommentExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * Golden-file harness shared by the JetBrains plugin and the VS Code extension.
 *
 * `testdata/parity/<language>/<name>.<ext>` holds a source sample and `<name>.expected.json` the blocks,
 * exit points, and inline comments both implementations must produce for it. Run with the environment
 * variable `PARITY_UPDATE=1` to rewrite the expectations from the JetBrains implementation, then review the diff.
 */
object ParityFixtures {

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    /** Directory `testdata/parity` at the repository root, located by walking up from the module directory. */
    fun root(): Path =
        generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .map { it.resolve("testdata").resolve("parity") }
            .first { Files.isDirectory(it) }

    /** Source files under `testdata/parity/<language>`, sorted by name. */
    fun sources(language: String): List<Path> =
        Files.list(root().resolve(language)).use { files ->
            files.filter { !it.fileName.toString().endsWith(".expected.json") }.sorted().toList()
        }

    /** Asserts that [support] produces exactly the golden output recorded next to [source]. */
    fun assertMatches(source: Path, support: SemanticLanguageSupport, psiFile: PsiFile, document: Document) {
        val name = source.fileName.toString()
        assertGolden(source.resolveSibling(name.substringBeforeLast('.') + ".expected.json"), describe(support, psiFile, document), name)
    }

    /** Asserts that the golden file [path] contains [actual], which describes the source files called [name]. */
    fun assertGolden(path: Path, actual: JsonObject, name: String) {
        if (System.getenv("PARITY_UPDATE") == "1") {
            Files.writeString(path, gson.toJson(actual) + "\n")
            return
        }
        assertTrue("Missing golden file $path (run with PARITY_UPDATE=1)", Files.isRegularFile(path))
        val expected: JsonElement = JsonParser.parseString(Files.readString(path))
        assertEquals("Parity mismatch for $name", gson.toJson(expected), gson.toJson(actual))
    }

    /**
     * Asserts that [BlockExtraction.Copy] finds the blocks recorded for all samples of [language] on a background thread,
     * although only the copies have the text of the samples.
     *
     * @param configure Opens a file with the given name and text in the project of the test.
     */
    fun assertCopiesMatch(language: String, support: SemanticLanguageSupport, configure: (String, String) -> PsiFile) {
        for (source in sources(language)) {
            assertCopyMatches(source, support, configure(source.fileName.toString(), ""))
        }
    }

    private fun assertCopyMatches(source: Path, support: SemanticLanguageSupport, psiFile: PsiFile) {
        val golden = source.resolveSibling(source.fileName.toString().substringBeforeLast('.') + ".expected.json")
        val expected = JsonParser.parseString(Files.readString(golden)).asJsonObject.getAsJsonArray("blocks")
            .map { it.asJsonObject }
            .joinToString("\n") { "${it["startLine"]}-${it["endLine"]} ${it["kind"].asString} ${it["bodyHash"].asString}" }
        val text = Files.readString(source)
        val task = Callable {
            ReadAction.nonBlocking<String> {
                val lines = StringUtil.convertLineSeparators(text).split("\n")
                val copy = checkNotNull(BlockExtraction.Copy.of(psiFile, support, text))
                copy.extract().blocks.joinToString("\n") {
                    val hash = BlockContentHasher.computeBlockBodyHash(it, lines, support.commentSyntax)
                    "${it.startLine}-${it.endLine} ${it.kind} $hash"
                }
            }.executeSynchronously()
        }
        val actual = ApplicationManager.getApplication().executeOnPooledThread(task).get(1, TimeUnit.MINUTES)
        assertEquals("Blocks in a copy of ${source.fileName}", expected, actual)
    }

    /** Serializes everything both IDE variants must agree on for one file. */
    fun describe(support: SemanticLanguageSupport, psiFile: PsiFile, document: Document): JsonObject {
        support.prepare(psiFile, document)
        val syntax = support.commentSyntax
        val lines = SemanticBlockFactory.readLines(document)
        val blocks = SemanticBlockMerger.mergeBlocks(
            virtualBlocks = SemanticBlockParser.parse(document.charsSequence, includeRegions = true, commentSyntax = syntax),
            psiBlocks = support.extractPsiBlocks(psiFile, document),
        )
        val keys = BlockContentHasher.computeIdentityKeys(psiFile.name, blocks)

        return JsonObject().apply {
            addProperty("language", support.id)
            add("blocks", array(blocks.mapIndexed { index, block ->
                JsonObject().apply {
                    addProperty("startLine", block.startLine)
                    addProperty("endLine", block.endLine)
                    addProperty("kind", block.kind.name)
                    addProperty("summary", block.summary)
                    addProperty("description", block.description)
                    addProperty("explicit", block.hasExplicitDescription)
                    addProperty("template", block.commentTemplate.name)
                    addProperty("header", block.header)
                    addProperty("symbolName", block.symbolName)
                    addProperty("insertionLine", block.insertionLine)
                    add("docLines", block.docLineRange?.let { range ->
                        JsonArray().apply { add(range.first); add(range.last) }
                    })
                    add("annotations", strings(block.rawAnnotations))
                    add("details", strings(block.details))
                    addProperty("identityKey", keys[index].toStorageKey())
                    addProperty("bodyHash", BlockContentHasher.computeBlockBodyHash(block, lines, syntax))
                }
            }))
            add("exitPoints", array(support.findExitPoints(psiFile, document)
                .sortedWith(compareBy({ it.offset }, { it.kind }))
                .map { exit ->
                    JsonObject().apply {
                        addProperty("line", exit.line)
                        addProperty("kind", exit.kind.name)
                        addProperty("label", exit.label)
                    }
                }))
            add("inlineComments", array(inlineComments(support, psiFile, document)
                .map { entry ->
                    JsonObject().apply {
                        addProperty("line", entry.line)
                        addProperty("text", entry.text)
                        addProperty("standalone", entry.isStandalone)
                    }
                }))
        }
    }

    private fun inlineComments(support: SemanticLanguageSupport, psiFile: PsiFile, document: Document): List<InlineCommentEntry> =
        InlineCommentExtractor.extract(
            text = document.charsSequence,
            syntax = support.commentSyntax,
            includeStandaloneComments = true,
            syntaxAt = { offset -> support.commentSyntaxAt(psiFile, offset) },
        )

    private fun array(items: List<JsonElement>) = JsonArray().apply { items.forEach(::add) }

    private fun strings(items: List<String>) = JsonArray().apply { items.forEach(::add) }
}
