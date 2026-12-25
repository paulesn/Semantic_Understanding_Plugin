package com.semanticunderstanding.lang.tsjs

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.lang.CommentSyntax

/** Verifies which comment syntax is chosen at every kind of position in and around JSX. */
class JsxCommentSyntaxTest : BasePlatformTestCase() {

    fun testBetweenTags() {
        assertJsx("const a = <div>|<b/></div>;")
        assertJsx("const a = <div>\n    |<b/>\n</div>;")
        assertJsx("const a = <div>\n    text |more\n</div>;")
        assertJsx("const a = <div>\n    |{value}\n</div>;")
        assertJsx("const a = <div>\n    {value}|\n</div>;")
        assertJsx("const a = <div>|\n    {value}\n</div>;")
        assertJsx("const a = <div>\n    <b/>\n|</div>;")
        assertJsx("const a = <div>\n\n|\n\n</div>;")
    }

    fun testBetweenFragmentTags() {
        assertJsx("const a = <>\n    |<b/>\n</>;")
        assertJsx("const a = <>\n    <b/>\n|</>;")
        assertCode("const a = |<><b/></>;")
        assertCode("const a = <><b/></>|;")
    }

    fun testNestedElements() {
        assertJsx("const a = <ul>{items.map(item => (\n    <li>\n        |<b/>\n    </li>\n))}</ul>;")
        assertCode("const a = <ul>{items.map(item => (\n    |<li/>\n))}</ul>;")
    }

    fun testTagsAndAttributes() {
        assertCode("const a = <div |className=\"x\"></div>;")
        assertCode("const a = <div\n    |title=\"x\"\n></div>;")
        assertCode("const a = <div title=\"x|y\"></div>;")
        assertCode("const a = <div onClick={() => {\n    |run();\n}}></div>;")
        assertCode("const a = <Foo {...|rest}></Foo>;")
        assertCode("const a = <Foo icon={|<b/>}></Foo>;")
        assertJsx("const a = <Foo icon={<i>\n    |<b/>\n</i>}></Foo>;")
        assertCode("const a = <div></|div>;")
    }

    fun testEmbeddedExpressions() {
        assertCode("const a = <div>{|value}</div>;")
        assertCode("const a = <div>{\n    |value\n}</div>;")
        assertCode("const a = <div>{ok && |<b/>}</div>;")
        assertCode("const a = <div>{ok && (\n    |<b/>\n)}</div>;")
        assertJsx("const a = <div>{ok && (\n    <b>\n        |text\n    </b>\n)}</div>;")
    }

    fun testPlainCode() {
        assertCode("|const a = <div></div>;")
        assertCode("const a = |<div></div>;")
        assertCode("return (\n    |<div/>\n);")
        assertCode("const a = <div></div>;\n|")
        assertCode("")
        assertEquals(CommentSyntax.JS_STYLE, TsJsSemanticLanguageSupport().commentSyntaxAt(null, 0))
    }

    fun testUnclosedElements() {
        assertJsx("const a = <div>\n    |<b/>\n")
        assertCode("const a = <div\n    |")
    }

    private fun assertJsx(source: String) = assertSyntax(source, CommentSyntax.JSX_STYLE)

    private fun assertCode(source: String) = assertSyntax(source, CommentSyntax.JS_STYLE)

    private fun assertSyntax(source: String, expected: CommentSyntax) {
        val offset = source.indexOf('|').coerceAtLeast(0)
        for (fileName in listOf("sample.tsx", "sample.jsx", "sample.js")) {
            val file = myFixture.configureByText(fileName, source.replaceFirst("|", ""))
            val actual = TsJsSemanticLanguageSupport().commentSyntaxAt(file, offset)
            assertEquals("$fileName: $source", expected.linePrefix, actual.linePrefix)
        }
    }
}
