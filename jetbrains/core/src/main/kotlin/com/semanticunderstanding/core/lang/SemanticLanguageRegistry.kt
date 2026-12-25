package com.semanticunderstanding.core.lang

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile

/**
 * Resolves the active [SemanticLanguageSupport] implementation for an [Editor], [VirtualFile],
 * or [PsiFile] via the `com.semanticunderstanding.languageSupport` extension point.
 */
object SemanticLanguageRegistry {

    /** Extension point populated by optional language modules under `languages/`. */
    val EP_NAME: ExtensionPointName<SemanticLanguageSupport> =
        ExtensionPointName.create("com.semanticunderstanding.languageSupport")

    /**
     * Returns all currently registered [SemanticLanguageSupport] implementations.
     * Returns an empty list safely when invoked outside a full IntelliJ application container.
     */
    fun all(): List<SemanticLanguageSupport> = runCatching { EP_NAME.extensionList }.getOrDefault(emptyList())

    /**
     * Finds the first [SemanticLanguageSupport] that handles [file] or [psiFile], or `null` if unsupported.
     */
    fun resolve(file: VirtualFile?, psiFile: PsiFile? = null): SemanticLanguageSupport? =
        all().firstOrNull { it.supports(file, psiFile) }

    /**
     * Finds the [SemanticLanguageSupport] handling [editor]'s backing file, or `null` if unsupported.
     */
    fun forEditor(editor: Editor): SemanticLanguageSupport? {
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
        return resolve(file)
    }

    /**
     * Returns `true` if any registered language module supports [editor].
     */
    fun isSupportedEditor(editor: Editor): Boolean = forEditor(editor) != null
}
