package com.semanticunderstanding.core.fade

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [LexicalMap]. Each sample marks positions with single letters: `c` must be code, `k` comment,
 * and `s` string.
 */
class LexicalMapTest {

    @Test
    fun `line and block comments`() = assertRoles(
        CommentSyntax.C_STYLE,
        "[c] // [k] \" [k]\n[c] /* [k] \n [k] */ [c]",
    )

    @Test
    fun `only Rust and Kotlin nest block comments`() {
        assertRoles(CommentSyntax.RUST_STYLE, "[c] /* [k] /* [k] */ [k] */ [c]")
        assertRoles(CommentSyntax.JVM_STYLE, "[c] /* [k] /* [k] */ [k] */ [c]")
        assertRoles(CommentSyntax.C_STYLE, "[c] /* [k] /* [k] */ [c]")
        assertRoles(CommentSyntax.RUST_STYLE, "[c] /* [k] /* [k] */ [k]")
    }

    @Test
    fun `comment markers inside strings do not start comments`() = assertRoles(
        CommentSyntax.C_STYLE,
        """[c] "http://[s] \" [s]" [c] // [k]""",
    )

    @Test
    fun `character literals, lifetimes, and digit separators`() = assertRoles(
        CommentSyntax.C_STYLE,
        """let q = '"'; [c] fn f<'a>(x: &'a str) [c] '\'' [c] 1'000'000 [c]""",
    )

    @Test
    fun `rust strings span lines and raw strings ignore quotes`() = assertRoles(
        CommentSyntax.C_STYLE,
        "\"one [s]\n// two [s]\" [c] r#\"a \" [s] \"# [c] br\"x\\\" [c]",
    )

    @Test
    fun `cpp raw strings end at their own delimiter`() = assertRoles(
        CommentSyntax.C_STYLE,
        "auto a = R\"sql([s] )\" [s] )sql\"; [c] u8R\"([s])\" [c] FOR(\"[s]\") [c]",
    )

    @Test
    fun `unterminated string ends with its line outside of rust and cpp`() = assertRoles(
        CommentSyntax.JVM_STYLE,
        "\"open [s]\n[c]",
    )

    @Test
    fun `text blocks contain quotes and comment markers`() = assertRoles(
        CommentSyntax.JVM_STYLE,
        "\"\"\"[s] \" // [s]\n[s]\"\"\" [c]",
    )

    @Test
    fun `python hash comments and both quote styles`() = assertRoles(
        CommentSyntax.HASH_STYLE,
        "'# [s]' [c] # [k] '\n'''[s]\n# [s]''' [c] / [c] // [c]",
    )

    @Test
    fun `interpolated expressions are code`() = assertRoles(
        CommentSyntax.JS_STYLE,
        "`[s] \${[c] + '}[s]' + { a: [c] }} [s]\n[s]` [c]",
    )

    @Test
    fun `lone dollar brace in a single-line string is text`() = assertRoles(
        CommentSyntax.JVM_STYLE,
        "\"\${[s]\" [c]\n} [c]",
    )

    @Test
    fun `jsx comments`() = assertRoles(
        CommentSyntax.JS_STYLE,
        "<p>[c]</p> {/* [k] */} [c]",
    )

    private fun assertRoles(syntax: CommentSyntax, sample: String) {
        val expected = mapOf('c' to LexicalRole.CODE, 'k' to LexicalRole.COMMENT, 's' to LexicalRole.STRING)
        val map = LexicalMap.scan(sample, syntax)
        val probes = Regex("""\[([cks])]""").findAll(sample).toList()
        assertEquals(
            sample,
            probes.map { expected.getValue(it.groupValues[1].single()) },
            probes.map { map.roleAt(it.range.first + 1) },
        )
    }
}
