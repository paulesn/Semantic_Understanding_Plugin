package com.semanticunderstanding.lang.kotlin

import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.DocMarkup

/**
 * Pure parser turning the block tags of a KDoc comment into hover facts. The prose above the tags becomes the
 * card's description instead, so it is ignored here.
 */
object KotlinKDocTags {

    private val tagRegex = Regex("""^@(\w+)\s*(.*)$""")
    private val subjectRegex = Regex("""^\[?([^\s\]]+)]?\s*(.*)$""")

    /**
     * Returns one fact per `@param`, `@property`, `@return` and `@throws`/`@exception` tag of [kdoc]
     * (the comment's full source text, delimiters included), in source order. Text continued on the following
     * lines belongs to the tag; other tags are skipped.
     */
    fun parse(kdoc: String): List<String> {
        val facts = mutableListOf<String>()
        var tag: String? = null
        val body = StringBuilder()

        fun flush() {
            tag?.let { formatFact(it, DocMarkup.toPlainText(body.toString().trim())) }?.let(facts::add)
            body.clear()
        }

        for (content in BlockDocCommentHelper.contentOfDocComment(kdoc.lines(), CommentSyntax.JVM_STYLE)) {
            val match = tagRegex.matchEntire(content)
            if (match != null) {
                flush()
                tag = match.groupValues[1]
                body.append(match.groupValues[2])
            } else if (tag != null && content.isNotEmpty()) {
                body.append(' ').append(content)
            }
        }
        flush()
        return facts
    }

    private fun formatFact(tag: String, body: String): String? = when (tag) {
        "param" -> subjectFact("Parameter", body)
        "property" -> subjectFact("Property", body)
        "throws", "exception" -> subjectFact("Throws", body)
        "return" -> if (body.isEmpty()) null else "Returns $body"
        else -> null
    }

    private fun subjectFact(prefix: String, body: String): String? {
        val (subject, text) = subjectRegex.matchEntire(body)?.destructured ?: return null
        return if (text.isEmpty()) "$prefix $subject" else "$prefix $subject: $text"
    }
}
