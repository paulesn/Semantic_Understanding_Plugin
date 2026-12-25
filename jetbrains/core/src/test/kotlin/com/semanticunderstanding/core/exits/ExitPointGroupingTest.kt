package com.semanticunderstanding.core.exits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [ExitPointGrouping] and the icon resources of [ExitPointKind].
 */
class ExitPointGroupingTest {

    @Test
    fun `groups exits by line in document order`() {
        val markers = ExitPointGrouping.group(
            listOf(
                exit(line = 7, offset = 90, ExitPointKind.BREAK),
                exit(line = 2, offset = 25, ExitPointKind.PROPAGATE),
                exit(line = 2, offset = 20, ExitPointKind.PROPAGATE),
            ),
            includeSuspensions = true,
        )

        assertEquals(listOf(2, 7), markers.map { it.line })
        assertEquals(listOf(20, 25), markers.first().exits.map { it.offset })
    }

    @Test
    fun `most severe exit determines the icon regardless of position`() {
        assertEquals(ExitPointKind.RETURN, primary(ExitPointKind.AWAIT, ExitPointKind.RETURN))
        assertEquals(ExitPointKind.THROW, primary(ExitPointKind.RETURN, ExitPointKind.THROW))
        assertEquals(ExitPointKind.RETURN, primary(ExitPointKind.RETURN, ExitPointKind.PROPAGATE))
        assertEquals(ExitPointKind.BREAK, primary(ExitPointKind.CONTINUE, ExitPointKind.BREAK))
        assertEquals(ExitPointKind.FINALLY, primary(ExitPointKind.AWAIT, ExitPointKind.FINALLY))
    }

    @Test
    fun `every real exit outranks every suspension point`() {
        val (suspensions, exits) = ExitPointKind.entries.partition { it.isSuspension }
        for (suspension in suspensions) {
            for (exit in exits) {
                assertEquals(exit, primary(suspension, exit))
            }
        }
    }

    @Test
    fun `first of equally severe exits is primary`() {
        val marker = ExitPointGrouping.group(
            listOf(
                exit(line = 0, offset = 9, ExitPointKind.PROPAGATE, "b()?"),
                exit(line = 0, offset = 4, ExitPointKind.PROPAGATE, "a()?"),
            ),
            includeSuspensions = true,
        ).single()

        assertEquals("a()?", marker.primary.label)
    }

    @Test
    fun `suspension points can be excluded`() {
        val exits = listOf(
            exit(line = 0, offset = 0, ExitPointKind.AWAIT),
            exit(line = 1, offset = 10, ExitPointKind.YIELD),
            exit(line = 1, offset = 20, ExitPointKind.RETURN),
        )

        val marker = ExitPointGrouping.group(exits, includeSuspensions = false).single()
        assertEquals(1, marker.line)
        assertEquals(listOf(ExitPointKind.RETURN), marker.exits.map { it.kind })
    }

    @Test
    fun `tooltip lists all exits, escapes markup, and drops exact duplicates`() {
        val html = ExitPointGrouping.tooltipHtml(
            listOf(
                exit(line = 0, offset = 0, ExitPointKind.RETURN, "return Vec<&str>"),
                exit(line = 0, offset = 5, ExitPointKind.PROPAGATE, "read()?"),
                exit(line = 0, offset = 9, ExitPointKind.PROPAGATE, "read()?"),
            ),
        )

        assertTrue(html, html.contains("<b>Early return</b>&nbsp; <code>return Vec&lt;&amp;str&gt;</code>"))
        assertEquals(1, Regex.fromLiteral("<code>read()?</code>").findAll(html).count())
        assertFalse(html, html.contains("<&str>"))
    }

    @Test
    fun `every kind has a light and a dark icon`() {
        for (kind in ExitPointKind.entries) {
            assertNotNull(kind.iconPath, javaClass.getResource(kind.iconPath))
            val darkPath = kind.iconPath.replace(".svg", "_dark.svg")
            assertNotNull(darkPath, javaClass.getResource(darkPath))
        }
    }

    @Test
    fun `renderers of equal markers are equal wherever they are`() {
        fun renderer(line: Int, label: String) = ExitPointGutterIconRenderer(
            ExitPointGrouping.group(listOf(exit(line, offset = line * 10, ExitPointKind.THROW, label)), true).single(),
        )

        assertEquals(renderer(1, "throw e"), renderer(5, "throw e"))
        assertEquals(renderer(1, "throw e").hashCode(), renderer(5, "throw e").hashCode())
        assertFalse(renderer(1, "throw e") == renderer(1, "throw f"))
    }

    private fun primary(vararg kinds: ExitPointKind): ExitPointKind =
        ExitPointGrouping.group(
            kinds.mapIndexed { index, kind -> exit(line = 0, offset = index * 10, kind) },
            includeSuspensions = true,
        ).single().primary.kind

    private fun exit(line: Int, offset: Int, kind: ExitPointKind, label: String = kind.name) =
        ExitPoint(line, offset, kind, label)
}
