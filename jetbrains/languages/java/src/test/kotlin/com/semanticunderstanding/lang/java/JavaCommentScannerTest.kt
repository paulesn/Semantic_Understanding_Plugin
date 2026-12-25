package com.semanticunderstanding.lang.java

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JavaCommentScannerTest {

    private fun above(source: String): Pair<List<String>, Int?> {
        val lines = source.trimIndent().lines()
        val comments = JavaCommentScanner.above(lines, lines.lastIndex)
        return comments.lines to comments.firstCommentLine
    }

    @Test
    fun readsContiguousLineComments() {
        assertEquals(
            listOf("First", "Second") to 2,
            above(
                """
                // Unrelated

                // First
                // Second
                if (x) {
                """
            ),
        )
    }

    @Test
    fun stopsAtMarkersAndSkipsToolDirectives() {
        assertEquals(
            listOf("Returns the name") to 1,
            above(
                """
                // region Accessors
                // Returns the name
                //noinspection unchecked
                String name() {
                """
            ),
        )
        assertNull(above("// endregion\nvoid foo() {").second)
        assertNull(above("//@end\nvoid foo() {").second)
        assertNull(above("//noinspection unchecked\nvoid foo() {").second)
        assertEquals(listOf("Runs fast."), above("/// Runs fast.\n/// @return nothing\nvoid foo() {").first)
        assertNull(above("// language=SQL\nvar rows = db.query(").second)
        assertNull(above("// @formatter:off\nvoid foo() {").second)
        assertNull(above("/** {@inheritDoc} */\nvoid foo() {").second)
        assertNull(above("/// {@inheritDoc}\nvoid foo() {").second)
        assertEquals(listOf("Runs fast."), above("/**\n * {@inheritDoc}\n * Runs fast.\n */\n@A\nvoid foo() {").first)
    }

    @Test
    fun skipsDecorativeSeparators() {
        assertEquals(listOf("Lifecycle"), above("///////////////\n// Lifecycle\n///////////////\nvoid foo() {").first)
        assertNull(above("// -----------\nvoid foo() {").second)
    }

    @Test
    fun leavesStepDescriptionsToTheStep() {
        assertNull(above("// @step: Load the customer\n// Fails for unknown ids.\ntry {").second)
        assertNull(above("// @desc: Fails for unknown ids.\ntry {").second)
    }

    @Test
    fun readsBlockDocsAboveAnnotatedCode() {
        assertEquals(
            listOf("Sorts by price.", "Ties keep their order.") to 0,
            above(
                """
                /**
                 * Sorts by price.
                 * Ties keep their order.
                 */
                @VisibleForTesting
                static final Comparator<Item> BY_PRICE = new Comparator<>() {
                """
            ),
        )
    }

    @Test
    fun ignoresPlainAndTrailingBlockComments() {
        assertNull(above("/* plain */\nif (x) {").second)
        assertNull(
            above(
                """
                /** Describes the class. */
                class A {
                    int x; /* trailing */
                    void foo() {
                """
            ).second,
        )
    }

    @Test
    fun readsJavadocProseOnly() {
        assertEquals(listOf("Foo."), JavaCommentScanner.javadoc("/** Foo. */", 7).lines)
        assertEquals(7, JavaCommentScanner.javadoc("/** Foo. */", 7).firstCommentLine)
        assertNull(JavaCommentScanner.javadoc("/**\n * @param x the x\n */", 7).firstCommentLine)
        assertNull(JavaCommentScanner.javadoc("/** {@inheritDoc} */", 7).firstCommentLine)
        assertEquals(
            listOf("Adds numbers.", "Overflow wraps."),
            JavaCommentScanner.javadoc("/// Adds numbers.\n    ///\n    /// Overflow wraps.\n    /// @return the sum", 7).lines,
        )
    }

    @Test
    fun recognizesFallThroughRemarks() {
        fun isRemark(comment: String) =
            JavaCommentScanner.isFallThroughRemark(JavaCommentScanner.above(listOf(comment, "case 2:"), 1))
        assertTrue(isRemark("// fall through"))
        assertTrue(isRemark("//\$FALL-THROUGH\$"))
        assertTrue(isRemark("// falls through to the default"))
        assertFalse(isRemark("// Handles waterfalls"))
    }
}
