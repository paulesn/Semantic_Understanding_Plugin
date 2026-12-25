package com.semanticunderstanding.core.testing

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.extensions.impl.ExtensionsAreaImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/**
 * Minimal text-based language for tests on `.txt` files.
 *
 * `fn name(...) {` up to the next line starting with `}` is a function block; `return`, `throw`, and `await` are exit points.
 *
 * @property relatedOccurrences Answer of [findRelatedOccurrences]; `null` falls back to the generic search.
 */
class FakeLanguageSupport(
    private val relatedOccurrences: (String, Int) -> List<TextRange>? = { _, _ -> null },
) : SemanticLanguageSupport {

    override val id = "fake"
    override val displayName = "Fake"
    override val markdownFenceTag = "text"
    override val fileExtensions = setOf("txt")
    override val commentSyntax = CommentSyntax.C_STYLE

    override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> =
        functionBlocks(SemanticBlockFactory.readLines(document))

    override fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> =
        EXIT.findAll(document.charsSequence).map { match ->
            val offset = match.range.first
            val line = document.getLineNumber(offset)
            val label = document.charsSequence.subSequence(offset, document.getLineEndOffset(line)).toString()
            ExitPoint(line, offset, EXIT_KINDS.getValue(match.value), label.substringBefore(';'))
        }.toList()

    override fun findRelatedOccurrences(psiFile: PsiFile, document: Document, offset: Int): List<TextRange>? =
        relatedOccurrences(document.text, offset)

    companion object {
        private val EXIT = Regex("""\b(return|throw|await)\b""")
        private val EXIT_KINDS = mapOf(
            "return" to ExitPointKind.RETURN,
            "throw" to ExitPointKind.THROW,
            "await" to ExitPointKind.AWAIT,
        )
        private val FUNCTION = Regex("""fn (\w+).*""")

        /** Extracts the function blocks of [lines]. */
        fun functionBlocks(lines: List<String>): List<SemanticBlock> = lines.indices.mapNotNull { line ->
            val name = FUNCTION.matchEntire(lines[line])?.groupValues?.get(1) ?: return@mapNotNull null
            val end = (line until lines.size).firstOrNull { lines[it].startsWith("}") } ?: return@mapNotNull null
            SemanticBlockFactory.create(
                lines = lines,
                elementStartLine = line,
                endLine = end,
                kind = SemanticBlockKind.FUNCTION,
                fallbackSummary = "fn $name",
                template = CommentTemplate.LINE_COMMENT,
                header = lines[line].substringBefore('{').trim(),
                symbolName = name,
            )
        }

        /** Registers [support] as the only language module until [parent] is disposed. */
        fun register(parent: Disposable, support: SemanticLanguageSupport = FakeLanguageSupport()) {
            val area = ApplicationManager.getApplication().extensionArea as ExtensionsAreaImpl
            val name = SemanticLanguageRegistry.EP_NAME.name
            if (!area.hasExtensionPoint(name)) {
                area.registerExtensionPoint(
                    name,
                    SemanticLanguageSupport::class.java.name,
                    ExtensionPoint.Kind.INTERFACE,
                    true,
                )
                Disposer.register(parent) { area.unregisterExtensionPoint(name) }
            }
            SemanticLanguageRegistry.EP_NAME.point.registerExtension(support, parent)
        }
    }
}
