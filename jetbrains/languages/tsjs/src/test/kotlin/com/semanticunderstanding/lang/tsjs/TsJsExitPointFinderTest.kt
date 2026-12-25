package com.semanticunderstanding.lang.tsjs

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** Exit and suspension points in cases the golden files do not cover. */
class TsJsExitPointFinderTest : BasePlatformTestCase() {

    fun testRejectionsAreRecognizedByPosition() {
        assertExits("new Promise((ok, fail) => fail(error));", "THROW fail(error)")
        assertExits("new Promise(function (resolve, reject) { cb(() => reject(1)); });", "THROW reject(1)")
        assertExits("new Promise((resolve, reject) => { resolve(1); });")
        assertExits("new Promise((resolve, reject) => { items.map((reject) => reject(1)); });")
        assertExits("run((resolve, reject) => reject(1));")
        assertExits("reject(1); controller.reject(1); new Reject();")
    }

    fun testGlobalCalls() {
        assertExits("Promise.reject(error); my.Promise.reject(1);", "THROW Promise.reject(error)")
        assertExits("process.exit(); child.process.exit(1); process.on('exit', done);", "THROW process.exit()")
    }

    fun testBreaksOutOfSwitchesAreNotExits() {
        assertExits("switch (a) { case 1: break; default: { break; } }")
        assertExits("sw: switch (a) { case 1: for (;;) { break sw; } }")
        assertExits("while (a) { switch (b) { case 1: break; } break; }", "BREAK break")
        assertExits("loop: while (a) { switch (b) { case 1: break loop; } }", "BREAK break loop")
        assertExits("switch (b) { case 1: for (;;) { break; } }", "BREAK break")
    }

    fun testLabelsLeaveOutCommentsAndWrapping() {
        assertExits(
            """
            function f() {
                return load( // from the cache
                    id,
                    /* force */ true,
                );
            }
            """.trimIndent(),
            "RETURN return load(id, true)",
        )
    }

    fun testAwaitInsideOtherConstructs() {
        assertExits(
            "async function f() { for await (const a of b) await a; if (!(await c)) throw await d; }",
            "AWAIT for await (const a of b)", "AWAIT await a", "AWAIT await c", "THROW throw await d", "AWAIT await d",
        )
    }

    fun testCommentsAndStringsAreIgnored() {
        assertExits("// return 1\n/* throw 2 */\nconst a = 'return 3' + `throw \${b} await 4`;")
    }

    fun testMarkersPointAtTheKeyword() {
        val source = "async function f() {\n    // comment\n    return a;\n    for await (const b of c) {}\n}"
        val exits = finder(source)
        assertEquals(listOf(source.indexOf("return"), source.indexOf("await")), exits.map { it.offset })
        assertEquals(listOf(2, 3), exits.map { it.line })
    }

    fun testIncompleteCodeIsTolerated() {
        val snippets = listOf(
            "return", "break", "break a", "continue", "throw", "await", "for await", "for await (", "try {} finally",
            "Promise.reject(", "new Promise((a, b) => b(", "process.exit", "function* f() { yield", "case 1: break;",
        )
        for (snippet in snippets) finder(snippet)
    }

    private fun assertExits(source: String, vararg expected: String) =
        assertEquals(source, expected.toList(), finder(source).map { "${it.kind} ${it.label}" })

    private fun finder(source: String) = myFixture.configureByText("sample.ts", source)
        .let { TsJsSemanticLanguageSupport().findExitPoints(it, myFixture.editor.document) }
}
