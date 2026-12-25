package com.semanticunderstanding.lang.java

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.exits.ExitPointKind

class JavaExitPointFinderTest : BasePlatformTestCase() {

    private fun labelsOf(member: String): List<String> {
        val file = myFixture.configureByText("Sample.java", "class A {\n$member\n}")
        return JavaExitPointFinder.find(file, myFixture.editor.document).map { it.label }
    }

    fun testUncheckedNames() {
        for (name in listOf("IllegalStateException", "AssertionError", "NoSuchElementException", "SecurityException")) {
            assertTrue(name, JavaExitPointFinder.isUncheckedByName(name))
        }
        for (name in listOf("IOException", "Exception", "GeneralSecurityException", "OrderNotFoundException")) {
            assertFalse(name, JavaExitPointFinder.isUncheckedByName(name))
        }
    }

    fun testCustomExceptionsAreCheckedOnlyWhereTheyCouldBe() {
        val throwing = "throw new CustomException();"
        val unchecked = listOf("throw new CustomException() (unchecked)")
        val checked = listOf("throw new CustomException() (checked)")

        assertEquals(unchecked, labelsOf("void m() { $throwing }"))
        assertEquals(checked, labelsOf("void m() throws Exception { $throwing }"))
        assertEquals(checked, labelsOf("A() throws Exception { $throwing }"))
        assertEquals(checked, labelsOf("@SneakyThrows void m() { $throwing }"))
        assertEquals(checked, labelsOf("void m() { try { $throwing } catch (Exception e) { } }"))
        assertEquals(unchecked, labelsOf("void m() { try { } catch (Exception e) { $throwing } }"))
        assertEquals(unchecked + "finally", labelsOf("void m() { try { $throwing } finally { } }"))
        assertEquals(checked, labelsOf("Callable<A> c = () -> { $throwing };"))
        assertEquals(checked, labelsOf("{ $throwing }"))
    }

    fun testRethrowsHaveNoSuffix() {
        assertEquals(listOf("throw e", "throw wrap(e)"), labelsOf("void m() { throw e; throw wrap(e); }"))
    }

    fun testBreaksThatOnlyLeaveASwitchAreSkipped() {
        assertEquals(
            listOf("break", "break l", "continue l"),
            labelsOf(
                """
                void m() {
                    l: for (;;) {
                        if (a) break;
                        s: switch (x) {
                            case 1: break;
                            case 2: break s;
                            case 3: break l;
                            default: continue l;
                        }
                    }
                }
                """
            ),
        )
    }

    fun testAnchorsAndKinds() {
        val source = "class A {\n  int m() {\n    try {\n      return // why\n        f(\"throw x;\");\n    } finally { /* return */ }\n  }\n}"
        val file = myFixture.configureByText("Sample.java", source)
        val exits = JavaExitPointFinder.find(file, myFixture.editor.document)

        assertEquals(listOf(ExitPointKind.RETURN, ExitPointKind.FINALLY), exits.map { it.kind })
        assertEquals(listOf(3, 5), exits.map { it.line })
        assertEquals(listOf(source.indexOf("return //"), source.indexOf("finally")), exits.map { it.offset })
        assertEquals("return f(\"throw x;\")", exits.first().label)
    }
}
