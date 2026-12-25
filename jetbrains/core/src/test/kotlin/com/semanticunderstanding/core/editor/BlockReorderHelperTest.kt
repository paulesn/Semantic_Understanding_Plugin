package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BlockReorderHelperTest {

    @Test
    fun movesBlockDownPreservingSeparatingBlankLine() {
        val source = """
            /// First function
            fn alpha() {
                1
            }

            /// Second function
            fn beta() {
                2
            }
        """.trimIndent()

        val plan = computePlanForText(source, sourceStartLine = 0, sourceEndLine = 3, targetInsertLine = 9)
        assertNotNull(plan)
        val result = applyPlan(source, plan!!)
        assertEquals(
            """
            /// Second function
            fn beta() {
                2
            }

            /// First function
            fn alpha() {
                1
            }
            """.trimIndent(),
            result,
        )
        assertEquals(5..8, plan.moved)
        assertEquals("The code jumped over moves by four lines of code and the blank line", listOf(5, 8, 0, 3), linesAfter(plan, 0, 3, 5, 8))
    }

    @Test
    fun movesBlockUpPreservingCommentsAndBlankLine() {
        val source = """
            /// First function
            fn alpha() {
                1
            }

            /// Second function
            fn beta() {
                2
            }
        """.trimIndent()

        val plan = computePlanForText(source, sourceStartLine = 5, sourceEndLine = 8, targetInsertLine = 0)
        assertNotNull(plan)
        val result = applyPlan(source, plan!!)
        assertEquals(
            """
            /// Second function
            fn beta() {
                2
            }

            /// First function
            fn alpha() {
                1
            }
            """.trimIndent(),
            result,
        )
        assertEquals(0..3, plan.moved)
    }

    @Test
    fun blankLinesStayBetweenBlocksWhereverInTheGapABlockIsDropped() {
        fun members(names: String): String =
            names.toList().joinToString("\n\n", "class A {\n", "\n}") { "    void $it() {\n    }" }
        val (first, last) = (1..2) to (7..8)
        for ((moved, targets) in listOf(
            first to listOf(6 to "bac", 7 to "bac", 9 to "bca"),
            last to listOf(3 to "acb", 4 to "acb", 1 to "cab"),
        )) {
            for ((target, names) in targets) {
                assertEquals(members(names), move(members("abc"), moved, target))
                assertEquals(members(names), move(members("abc"), moved, target, scopeLine = 1))
            }
        }
    }

    @Test
    fun allBlankLinesBetweenPythonFunctionsGoAlongButNotTheEndOfTheFile() {
        for (end in listOf("", "\n")) {
            fun functions(names: String): String =
                names.toList().joinToString("\n\n\n", postfix = end) { "def $it():\n    pass" }
            fun swap(moved: IntRange, target: Int): String = move(functions("abc"), moved, target, CommentSyntax.HASH_STYLE)
            assertEquals(functions("cab"), swap(8..9, 0))
            assertEquals(functions("acb"), swap(8..9, 4))
            assertEquals(functions("bca"), swap(0..1, 10))
            assertEquals("Below the last line break", functions("bca"), swap(0..1, 11))
        }
    }

    @Test
    fun blocksAdoptTheBlankLinesOfTheirNewSurroundings() {
        val source = """
            class A:
                def a(self):
                    pass

                def b(self):
                    pass


            def c():
                pass


            def d():
                pass
        """.trimIndent()
        val expected = """
            class A:
                def b(self):
                    pass


            def c():
                pass


            def a(self):
                pass


            def d():
                pass
        """.trimIndent()
        assertEquals(expected, move(source, 1..2, 10, CommentSyntax.HASH_STYLE, scopeLine = 8))
        assertEquals(
            "The only content of a scope",
            "a {\n}\n\nc {\n}\n\nb\n\nd {\n}",
            move("a {\n    b\n}\n\nc {\n}\n\nd {\n}", 1..1, 6, scopeLine = 4),
        )
    }

    @Test
    fun returnsNullWhenDroppedInsideOrAdjacentToOwnRange() {
        val source = """
            fn a() {
                1
            }
            fn b() {
                2
            }
        """.trimIndent()

        for (target in 0..3) {
            assertNull(computePlanForText(source, sourceStartLine = 0, sourceEndLine = 2, targetInsertLine = target))
        }
    }

    @Test
    fun reindentsMovedStepBlockToMatchDestinationScope() {
        val source = """
            fn run() {
                // @step: prepare
                let x = 1;
                // @end
                if ready {
                    do_work();
                }
            }
        """.trimIndent()

        // Move @step (lines 1..3, 4-space indent) inside `if ready {` before `do_work();` (line 5, 8-space indent)
        val plan = computePlanForText(source, sourceStartLine = 1, sourceEndLine = 3, targetInsertLine = 5)
        assertNotNull(plan)
        val result = applyPlan(source, plan!!)
        assertEquals(
            """
            fn run() {
                if ready {
                    // @step: prepare
                    let x = 1;
                    // @end
                    do_work();
                }
            }
            """.trimIndent(),
            result,
        )
    }

    @Test
    fun snapsDropTargetAboveOrBelowCollapsedCards() {
        val cards = listOf(
            CollapsedCardSpan(startLine = 10, endLine = 25, topY = 200, bottomY = 240),
        )
        // Upper half -> snap to startLine (10)
        assertEquals(DropTarget(10, scopeLine = 10), BlockReorderHelper.resolveDropTarget(210, 15, 50, cards))
        // Lower half -> snap to endLine + 1 (26)
        assertEquals(DropTarget(26, scopeLine = 10), BlockReorderHelper.resolveDropTarget(235, 15, 50, cards))
        // Outside any card -> keep raw line
        assertEquals(DropTarget(4, scopeLine = null), BlockReorderHelper.resolveDropTarget(80, 4, 50, cards))
    }

    @Test
    fun tellsWhereLinesAreAfterMovingDownAndUp() {
        val source = (0..15).joinToString("\n") { "line$it" }

        // Move block 0..3 down to 5..8
        val down = computePlanForText(source, 0, 3, 9)!!
        assertEquals(5..8, down.moved)
        assertEquals(listOf(5, 8, 1, 4, 12, 15), linesAfter(down, 0, 3, 5, 8, 12, 15))

        // Move block 5..8 up to 0..3
        val up = computePlanForText(source, 5, 8, 0)!!
        assertEquals(0..3, up.moved)
        assertEquals(listOf(4, 7, 0, 3, 12, 15), linesAfter(up, 0, 3, 5, 8, 12, 15))
    }

    @Test
    fun additionalBlankLinesShiftWhatFollowsThem() {
        val plan = computePlanForText("a\nb\nc\nd", 0, 0, 3)!!
        val separated = plan.withBlankLineBefore(plan.moved.first)
        assertEquals(listOf("b", "c", "", "a", "d"), separated.applyTo(listOf("a", "b", "c", "d")))
        assertEquals(3..3, separated.moved)
        assertEquals(listOf(3, 0, 1, 4), linesAfter(separated, 0, 1, 2, 3))
        val below = computePlanForText("a\nb\nc", 1, 1, 0)!!.withBlankLineBefore(2)
        assertEquals(listOf("b", "a", "", "c"), below.applyTo(listOf("a", "b", "c")))
        assertEquals(0..0, below.moved)
    }

    @Test
    fun topLevelPythonFunctionStaysTopLevelBelowAnIndentedBody() {
        val source = """
            def a():
                return 1

            def b():
                return 2

            def c():
                return 3
        """.trimIndent()
        // Both right below the body of b() and right above c()
        for (target in listOf(5, 6)) {
            assertEquals(
                """
                def b():
                    return 2

                def a():
                    return 1

                def c():
                    return 3
                """.trimIndent().lines().filter { it.isNotBlank() },
                move(source, 0..1, target, CommentSyntax.HASH_STYLE).lines().filter { it.isNotBlank() },
            )
        }
    }

    @Test
    fun pythonStepStaysInItsFunctionWhenDroppedAtTheEndOfTheBody() {
        val source = """
            def a():
                # @step: one
                x = 1
                # @end
                y = 2

            def b():
                pass
        """.trimIndent()
        assertEquals(
            """
            def a():
                y = 2
                # @step: one
                x = 1
                # @end

            def b():
                pass
            """.trimIndent(),
            move(source, 1..3, 5, CommentSyntax.HASH_STYLE),
        )
    }

    @Test
    fun pythonBlockEntersAScopeOpenedByAColon() {
        val source = """
            def a():
              # @step: one
              x = 1
              # @end
              for i in y:  # loop

                pass
              for j in z:
                pass
        """.trimIndent()
        assertEquals(
            """
            def a():
              for i in y:  # loop
                # @step: one
                x = 1
                # @end

                pass
              for j in z:
                pass
            """.trimIndent(),
            move(source, 1..3, 5, CommentSyntax.HASH_STYLE),
        )
    }

    @Test
    fun pythonBlockDroppedAboveAnElseClauseBelongsToTheBranchAbove() {
        val source = """
            def a():
                step()
                more()
                if ok:
                    run()
                else:
                    stop()
        """.trimIndent()
        assertEquals("        ", indentAt(source, 5, 1..2, CommentSyntax.HASH_STYLE))
        // Next to a collapsed `if` card there is no valid place between the branches
        assertNull(computePlanForText(source, 1, 2, 5, CommentSyntax.HASH_STYLE, scopeLine = 3))
    }

    @Test
    fun pythonIndentationAtTheEndOfTheFile() {
        val source = """
            class A:
                def one(self):
                    return 1

                def two(self):
                    return 2
        """.trimIndent()
        assertEquals("    ", indentAt(source, 6, 1..2, CommentSyntax.HASH_STYLE))
        assertEquals("", indentAt("import os\n\ndef a():\n    pass", 4, 0..0, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun wrappedPythonStatementsAreIndentedLikeTheirFirstLine() {
        val header = "def a(b,\n      c):\n    d()\n"
        assertEquals("    ", indentAt(header, 2, 4..4, CommentSyntax.HASH_STYLE))
        val condition = "if a and \\\n        b:\n\n    c()\n"
        assertEquals("    ", indentAt(condition, 2, 4..4, CommentSyntax.HASH_STYLE))
        // The moved line is indented as deeply as the wrapped arguments, but belongs next to the call
        val call = "call(\n    1,\n    2)\n\nif a:\n    b()"
        assertEquals("", indentAt(call, 3, 5..5, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun pythonCommentsDoNotDefineTheIndentation() {
        val source = "def a():\n    b()\n        #c()\n    d()\ndef e():\n        f()"
        assertEquals("    ", indentAt(source, 2, 5..5, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun pythonCommentsOnTheLevelOfAScopeBelongToIt() {
        val source = "def a():\n    b()\n\n# About c\n\n# More\ndef c():\n    d()"
        assertEquals("", indentAt(source, 4, 7..7, CommentSyntax.HASH_STYLE))
        val last = "class A:\n    def b():\n        c()\n\n    # The end\nd()"
        assertEquals("    ", indentAt(last, 3, 5..5, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun onlyBranchesGoNextToTheBranchesOfAPythonMatch() {
        val source = "match a:\n    case b:\n        c()\n\nif d:\n    e()"
        assertEquals("", indentAt(source, 3, 5..5, CommentSyntax.HASH_STYLE))
        val branches = "match a:\n    case b:\n        c()\n\nmatch d:\n    case e:\n        f()"
        assertEquals("    ", indentAt(branches, 3, 5..6, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun directivesAndCommentedOutCodeDoNotDefineTheIndentationOfABlock() {
        val source = """
            void a() {
                b();
            #ifdef C
                c();
            #endif
            //  d();
            }
            namespace e {
                f();
            }
        """.trimIndent()
        val plan = computePlanForText(source, 1, 5, 8, CommentSyntax.C_STYLE, scopeLine = 7)!!
        assertEquals(listOf("b();", "#ifdef C", "c();", "#endif", "//  d();"), plan.applyTo(source.lines()).slice(plan.moved))
    }

    @Test
    fun blocksDroppedNextToACardBecomeItsSibling() {
        val source = """
            class A:
                def one(self):
                    return 1

            def top():
                return 2
        """.trimIndent()
        val plan = computePlanForText(source, 1, 2, 6, CommentSyntax.HASH_STYLE, scopeLine = 4)!!
        assertEquals("def one(self):", applyPlan(source, plan).lines()[plan.moved.first])
    }

    @Test
    fun infersTheIndentStepFromTheFile() {
        val source = """
            function a() {
              if (x) {
              }
              // @step: one
              b();
              // @end
            }
        """.trimIndent()
        assertEquals("    ", indentAt(source, 2, 3..5, CommentSyntax.JS_STYLE))
        assertEquals("\t\t", indentAt("fn a() {\n\tlet x = 1;\n\tif x {\n\t}\n}", 3, 1..1))
        assertEquals("    ", indentAt("a();\nif (x) {\n}", 2, 0..0))
    }

    @Test
    fun closingLinesDoNotDefineTheIndentation() {
        val chain = "run() {\n    foo\n        .bar()\n        .baz();\n}"
        assertEquals("    ", indentAt(chain, 4, 9..9))
        val call = "foo(\n  a,\n)"
        assertEquals("  ", indentAt(call, 2, 9..9, CommentSyntax.JS_STYLE))
        val script = "function a()\n  b()\nend"
        assertEquals("  ", indentAt(script, 2, 9..9))
        val jsx = "return (\n  <main>\n  </main>\n);"
        assertEquals("    ", indentAt(jsx, 2, 9..9, CommentSyntax.JS_STYLE))
        val switch = "switch (x) {\n    case 1:\n        a();\n    case 2:\n        b();\n}"
        assertEquals("        ", indentAt(switch, 3, 9..9))
        val members = "class A {\npublic:\n    int x;\nprivate:\n    int y;\n};"
        assertEquals("    ", indentAt(members, 3, 9..9))
        val preprocessor = "void a() {\n    b();\n#ifdef X\n    c();\n#endif\n}"
        assertEquals("    ", indentAt(preprocessor, 2, 9..9))
    }

    @Test
    fun multiLineStringContentsKeepTheirWhitespace() {
        val source = """
            def a():
                sql = '''
            SELECT 1
              FROM t
            '''
                run(sql)

            if x:
                pass
        """.trimIndent()
        val plan = computePlanForText(source, 1, 5, 7, CommentSyntax.HASH_STYLE, scopeLine = 7)!!
        assertEquals(
            "sql = '''\nSELECT 1\n  FROM t\n'''\nrun(sql)",
            applyPlan(source, plan).lines().subList(plan.moved.first, plan.moved.last + 1).joinToString("\n"),
        )
    }

    @Test
    fun docstringsMoveAlongWithTheirFunction() {
        val source = """
            class A:
                pass

            def one():
                '''Summary.

                Details.
                '''
                return 1
        """.trimIndent()
        assertEquals(
            """
            class A:
                def one():
                    '''Summary.

                    Details.
                    '''
                    return 1

                pass
            """.trimIndent(),
            move(source, 3..8, 1, CommentSyntax.HASH_STYLE),
        )
    }

    @Test
    fun refusesToSplitMultiLineLiterals() {
        assertNull(computePlanForText("a()\nb()\nx = '''\ntext\n'''", 0, 0, 3, CommentSyntax.HASH_STYLE))
        assertNull(computePlanForText("a();\nb();\n/*\n text\n*/", 0, 0, 3))
    }

    private fun move(
        source: String,
        moved: IntRange,
        target: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        scopeLine: Int? = null,
    ): String = applyPlan(source, computePlanForText(source, moved.first, moved.last, target, syntax, scopeLine)!!)

    private fun indentAt(
        source: String,
        target: Int,
        moved: IntRange,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String? {
        val lines = source.lines()
        // A range past the end stands for a block coming from elsewhere
        val from = if (moved.last < lines.size) moved else lines.size..lines.size
        return BlockReorderHelper.inferTargetIndentation(lines, target, from.first, from.last, syntax)
    }

    private fun computePlanForText(
        text: String,
        sourceStartLine: Int,
        sourceEndLine: Int,
        targetInsertLine: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        scopeLine: Int? = null,
    ): BlockMovePlan? {
        val target = DropTarget(targetInsertLine, scopeLine)
        return BlockReorderHelper.planMove(text.lines(), sourceStartLine..sourceEndLine, target, syntax)
    }

    private fun linesAfter(plan: BlockMovePlan, vararg lines: Int): List<Int> = lines.map(plan::lineAfterMove)

    private fun applyPlan(text: String, plan: BlockMovePlan): String = plan.applyTo(text.lines()).joinToString("\n")
}
