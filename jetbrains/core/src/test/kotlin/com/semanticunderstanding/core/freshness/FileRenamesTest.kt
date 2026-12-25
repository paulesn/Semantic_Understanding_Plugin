package com.semanticunderstanding.core.freshness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileRenamesTest {

    private val renames = FileRenames()

    @Test
    fun `directories contain themselves and everything in them`() {
        assertTrue(FileRenames.isWithin("/w/src", "/w/src"))
        assertTrue(FileRenames.isWithin("/w/src/x/a.rs", "/w/src"))
        assertFalse(FileRenames.isWithin("/w/src2/a.rs", "/w/src"))
        assertFalse(FileRenames.isWithin("/w/src", "/w/src/a.rs"))
    }

    @Test
    fun `former paths of chained renames, the latest first`() {
        assertFormerPaths("/w/a.rs")
        renames.rename("/w/src/a.rs", "/w/src/b.rs")
        renames.rename("/w/src", "/w/lib")
        renames.rename("/w/other", "/w/another")
        renames.rename("/w/lib/b.rs", "/w/c.rs")
        assertFormerPaths("/w/c.rs", "/w/lib/b.rs", "/w/src/b.rs", "/w/src/a.rs")
        assertFormerPaths("/w/lib/z.rs", "/w/src/z.rs")
        // The path itself is none of them
        renames.rename("/w/c.rs", "/w/src/a.rs")
        assertFormerPaths("/w/src/a.rs", "/w/c.rs", "/w/lib/b.rs", "/w/src/b.rs")
    }

    @Test
    fun `files swapping their names keep their own history`() {
        renames.rename("/w/a.rs", "/w/tmp.rs")
        renames.rename("/w/b.rs", "/w/a.rs")
        renames.rename("/w/tmp.rs", "/w/b.rs")
        assertFormerPaths("/w/a.rs", "/w/b.rs")
        assertFormerPaths("/w/b.rs", "/w/tmp.rs", "/w/a.rs")
    }

    @Test
    fun `another file at a former path has nothing to do with it`() {
        renames.rename("/w/a.rs", "/w/b.rs")
        renames.rename("/w/b.rs", "/w/c.rs")
        // Their files have left
        assertFormerPaths("/w/b.rs")
        assertFormerPaths("/w/a.rs")

        renames.forget("/w/unrelated.rs")
        renames.forget("/w/c.rs")
        assertFormerPaths("/w/c.rs")
        renames.rename("/w/c.rs", "/w/d.rs")
        assertFormerPaths("/w/d.rs", "/w/c.rs")

        renames.rename("/w/x.rs", "/w/dir/y.rs")
        renames.rename("/w/dir/y.rs", "/w/kept.rs")
        renames.rename("/w/x2.rs", "/w/dir/z.rs")
        renames.forget("/w/dir")
        assertFormerPaths("/w/dir/z.rs")
        // Moved away before the directory was deleted
        assertFormerPaths("/w/kept.rs", "/w/dir/y.rs", "/w/x.rs")
    }

    private fun assertFormerPaths(path: String, vararg expected: String) =
        assertEquals(expected.toList(), renames.formerPaths(path))
}
