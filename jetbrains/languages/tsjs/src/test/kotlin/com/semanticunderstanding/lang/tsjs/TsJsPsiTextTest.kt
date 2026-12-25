package com.semanticunderstanding.lang.tsjs

import org.junit.Assert.assertEquals
import org.junit.Test

/** Tests for the pure text helpers behind labels and headers. */
class TsJsPsiTextTest {

    @Test
    fun `joins wrapped lists like a formatter would`() {
        assertEquals("f(a, b)", joinWrappedCode("f(\n    a,\n    b,\n)"))
        assertEquals("[1, 2]", joinWrappedCode("[\n    1,\n    2,\n]"))
        assertEquals("f({ a, b }: Props)", joinWrappedCode("f({\n    a,\n    b,\n}: Props)"))
        assertEquals("a < b && c > d", joinWrappedCode("a < b\n    && c > d"))
    }
}
