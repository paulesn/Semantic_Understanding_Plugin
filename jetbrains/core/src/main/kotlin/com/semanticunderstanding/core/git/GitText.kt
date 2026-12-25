package com.semanticunderstanding.core.git

import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile

/** Converts between the text of a file in an editor and what git has stored for it. */
object GitText {

    private const val BYTE_ORDER_MARK = "\uFEFF"

    /** What [text] would be saved as in [file]. */
    fun encode(text: CharSequence, file: VirtualFile): ByteArray {
        val content = StringUtil.convertLineSeparators(text.toString(), file.detectedLineSeparator ?: "\n")
        return (file.bom ?: ByteArray(0)) + content.toByteArray(file.charset)
    }

    /** What an editor would show if [content], e.g. a former version of [file], was the content of that file. */
    fun decode(content: ByteArray, file: VirtualFile): String =
        StringUtil.convertLineSeparators(content.toString(file.charset).removePrefix(BYTE_ORDER_MARK))
}
