package com.semanticunderstanding.core.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.BodyComment
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.lang.ToolDirectives
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer

/**
 * Runs core editor code against a real editor with a minimal indentation-based language (`*.fakepy`), whose
 * functions are documented by docstrings, `except` clauses by comments inside of them, and other blocks by leading ones.
 */
abstract class FakeLanguageTestCase : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val area = ApplicationManager.getApplication().extensionArea
        if (!area.hasExtensionPoint(SemanticLanguageRegistry.EP_NAME)) {
            area.registerExtensionPoint(
                SemanticLanguageRegistry.EP_NAME.name,
                SemanticLanguageSupport::class.java.name,
                ExtensionPoint.Kind.INTERFACE,
                true,
            )
        }
        SemanticLanguageRegistry.EP_NAME.point.registerExtension(FakePython, testRootDisposable)
        // Tests share one light project and file name, so collapsed blocks of a previous test would be restored
        FoldStatePersistenceService.getInstance(project).loadState(FoldStatePersistenceService.State())
    }

    /** Opens [text] and attaches a folding controller that is disposed together with the test. */
    protected fun openWithController(text: String): SemanticFoldingController {
        myFixture.configureByText("sample.fakepy", text.trimIndent())
        return attachController()
    }

    protected fun attachController(): SemanticFoldingController {
        val controller = SemanticFoldingController(myFixture.editor)
        Disposer.register(testRootDisposable, controller)
        myFixture.editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
        controller.install()
        return controller
    }

    /** The collapsed cards as `startLine-endLine summary`. */
    protected fun cards(): List<String> =
        SemanticFoldingController.collapsedCards(myFixture.editor).map { region ->
            val (startLine, endLine) = region.liveLines()
            val renderer = region.renderer as SemanticCardFoldRenderer
            "$startLine-$endLine ${renderer.block.summary}"
        }

    /** Called whenever core lets the fake language load external data. */
    protected var onPrepare: () -> Unit
        get() = FakePython.onPrepare
        set(value) {
            FakePython.onPrepare = value
        }

    /** How often [action] made core analyze the text. */
    protected fun countAnalyses(action: () -> Unit): Int {
        val before = FakePython.analyses
        action()
        return FakePython.analyses - before
    }

    /** Waits for the refresh a controller schedules when it is attached, which would interfere with [countAnalyses]. */
    protected fun waitForScheduledRefresh() {
        val before = FakePython.analyses
        PlatformTestUtil.waitWithEventsDispatching("Text was not analyzed", { FakePython.analyses > before }, 10)
    }

    override fun tearDown() {
        FakePython.onPrepare = {}
        super.tearDown()
    }

    private object FakePython : SemanticLanguageSupport {
        @Volatile
        var onPrepare: () -> Unit = {}
        var analyses = 0

        override val id = "fakepy"
        override val displayName = "Fake Python"
        override val markdownFenceTag = "python"
        override val fileExtensions = setOf("fakepy")
        override val commentSyntax = CommentSyntax.HASH_STYLE

        private val headerRegex = Regex("""^(\s*)(def|if|for|try|except)\b\s*(\w*).*:$""")

        /** `<markup>` stands for JSX embedded in the code. */
        override fun commentSyntaxAt(psiFile: PsiFile?, offset: Int): CommentSyntax =
            if (psiFile?.text?.getOrNull(offset) == '<') CommentSyntax.JSX_STYLE else commentSyntax

        override fun prepare(psiFile: PsiFile, document: Document) = onPrepare()

        override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> {
            analyses++
            val lines = SemanticBlockFactory.readLines(document)
            val (functions, others) =
                lines.indices.mapNotNull { line -> toBlock(lines, line) }.partition { it.kind == SemanticBlockKind.FUNCTION }
            val described = SemanticBlockFactory.describeFromInside(others, lines) { line, _ ->
                commentOn(lines, line)?.let { BodyComment(listOf(it), line..line) }
            }
            return (functions + described).sortedBy { it.annotationTargetLine }
        }

        private fun commentOn(lines: List<String>, line: Int): String? =
            lines.getOrNull(line)?.trim()?.takeIf { it.startsWith("# ") && !it.startsWith("# @") }?.removePrefix("# ")

        private fun toBlock(lines: List<String>, line: Int): SemanticBlock? {
            val (indent, keyword, name) = headerRegex.matchEntire(lines[line])?.destructured ?: return null
            val endLine = (line + 1..lines.lastIndex)
                .takeWhile { lines[it].isBlank() || DescriptionPlacement.indentationOf(lines[it]).length > indent.length }
                .lastOrNull { lines[it].isNotBlank() } ?: return null
            val isFunction = keyword == "def"
            val docLines = if (isFunction) docstringLines(lines, line + 1) else null
            val isDescribedInside = isFunction || keyword == "except"
            val commentLine = (line - 1 downTo 0).firstOrNull { !ToolDirectives.isForCodeBelow(lines[it]) } ?: -1
            val comment = if (isDescribedInside) null else commentOn(lines, commentLine)
            val description = docLines?.map { lines[it].replace("\"\"\"", "") } ?: listOfNotNull(comment)
            val (summary, details) = SemanticBlockMerger.splitSummaryAndDescription(description)
            return SemanticBlock(
                startLine = if (comment != null) commentLine else line,
                endLine = endLine,
                summary = summary.ifEmpty { lines[line].trim().removeSuffix(":") },
                description = details,
                kind = when (keyword) {
                    "def" -> SemanticBlockKind.FUNCTION
                    "for" -> SemanticBlockKind.LOOP
                    "try", "except" -> SemanticBlockKind.ERROR
                    else -> SemanticBlockKind.CONTROL_FLOW
                },
                depth = 0,
                hasExplicitDescription = summary.isNotEmpty(),
                annotationTargetLine = line,
                commentTemplate = if (isFunction) CommentTemplate.DOCSTRING else CommentTemplate.LINE_COMMENT,
                header = if (isFunction) lines[line].trim().removeSuffix(":") else null,
                symbolName = name.takeIf { isFunction },
                docLineRange = docLines,
                insertionLine = if (isDescribedInside) line + 1 else null,
                insertionIndent = if (isDescribedInside) DescriptionPlacement.indentationOf(lines[line + 1]) else null,
            )
        }

        private fun docstringLines(lines: List<String>, line: Int): IntRange? {
            val first = lines[line].trim()
            if (!first.startsWith("\"\"\"")) return null
            if (first.length > 3 && first.endsWith("\"\"\"")) return line..line
            return line..(line + 1..lines.lastIndex).first { lines[it].trim().endsWith("\"\"\"") }
        }
    }
}
