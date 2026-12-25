package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Test

class BlockMovementTest {

    private val tryStatement = example(
        "java",
        """
        try {
            run();
        } catch (IOException e) {
            log(e);
        } catch (SqlException e) {
            log(e);
        } finally {
            close();
        }
        if (failed) {
            retry();
        }
        """,
        block(1, 9, "try"), block(3, 4, "io"), block(5, 6, "sql"), block(7, 9, "finally"), block(10, 12, "if"),
    )

    @Test
    fun clausesAreNotMovedOnTheirOwn() {
        for (clause in listOf("io", "sql", "finally")) {
            for (target in listOf("io", "sql", "finally", "if") - clause) {
                assertEquals("INSEPARABLE", tryStatement.drop(clause, target))
            }
        }
        val chain = example(
            "tsjs",
            """
            const a = items
                .map((x) => {
                    return x;
                })
                .filter(Boolean);
            b();
            """,
            block(2, 4, "x"),
        )
        assertEquals("INSEPARABLE", chain.dropBefore("x", 6))
    }

    @Test
    fun nothingIsPutBetweenTheClausesOfAStatement() {
        for (clause in listOf("io", "sql", "finally")) {
            assertEquals("NO_GAP", tryStatement.drop("if", clause))
        }
        val swapped = """
            if (failed) {
                retry();
            }
            try {
                run();
            } catch (IOException e) {
                log(e);
            } catch (SqlException e) {
                log(e);
            } finally {
                close();
            }
        """.trimIndent()
        assertEquals(swapped, tryStatement.drop("if", "try"))
        assertEquals(swapped, tryStatement.drop("try", "if"))
    }

    @Test
    fun commentsAboveAClauseStayInsideTheStatement() {
        val python = example(
            "python",
            """
            if ready:
                send()
            # Not ready yet: try again later
            else:
                wait()
            for item in queue:
                run(item)
                item.close()
            """,
            block(1, 5, "if"), block(6, 8, "for"),
        )
        assertEquals("NO_GAP", python.dropBefore("for", 3))
        assertEquals("NO_GAP", python.dropBefore("for", 4))
        assertEquals("NO_GAP", python.dropBefore("for", 5, scope = 1))
        val typescript = example(
            "tsjs",
            """
            if (a) {
                b();
            }
            // Otherwise
            else {
                c();
            }
            for (;;) {
                d();
            }
            """,
            block(8, 10, "for"),
        )
        assertEquals("NO_GAP", typescript.dropBefore("for", 4))
        assertEquals("NO_GAP", typescript.dropBefore("for", 5))
    }

    @Test
    fun separatorsStayBetweenTheItemsOfAList() {
        val members = example(
            "tsjs",
            """
            const a = {
                load() {
                }, // note, too

                save() {
                }
            };
            """,
            block(2, 3, "load"), block(5, 6, "save"),
        )
        val swapped = "const a = {\n    save() {\n    },\n\n    load() {\n    } // note, too\n};"
        assertEquals(swapped, members.drop("save", "load"))
        assertEquals(swapped, members.drop("load", "save"))
        assertEquals(swapped, members.dropBefore("save", 2))
        assertEquals(swapped, members.dropBefore("load", 7))

        val constants = example(
            "java",
            """
            enum Op {
                PLUS {
                },
                MINUS {
                };
            }
            """,
            block(2, 3, "PLUS"), block(4, 5, "MINUS"),
        )
        assertEquals("enum Op {\n    MINUS {\n    },\n    PLUS {\n    };\n}", constants.drop("PLUS", "MINUS"))
        val arms = example(
            "rust",
            """
            match a {
                A => {
                }
                B => {
                }
            }
            """,
            block(2, 3, "A"), block(4, 5, "B"),
        )
        assertEquals("match a {\n    B => {\n    }\n    A => {\n    }\n}", arms.drop("A", "B"))
    }

    @Test
    fun stepsAreNotTornApart() {
        val text = "if (a) {\n    // @step: One\n    b();\n}\nc();\n// @end\nd();\nfor (;;) {\n}"
        val source = example("java", text, block(1, 4, "if"), block(8, 9, "for"))
        assertEquals("INSEPARABLE", source.drop("if", "for"))
        assertEquals("INSEPARABLE", source.drop("One", "for"))
        assertEquals("NO_GAP", source.dropBefore("for", 5, scope = 1))
    }

    @Test
    fun separatorsAreAdaptedInConditionalPartsOfAList() {
        fun list(vararg items: String): String = items.joinToString("\n", "enum A {\n", "\n};")
        val source = example("cpp", list("    B,", "#ifdef C", "    D,", "#endif", "    E"), block(1, 7, "A"), block(3, 5, "#ifdef"))
        val last = list("    B,", "    E,", "#ifdef C", "    D", "#endif")
        assertEquals(last, source.dropBefore("#ifdef", 7))
        assertEquals(
            list("    B,", "#ifdef C", "    D,", "#endif", "    E"),
            example("cpp", last, block(1, 7, "A"), block(4, 6, "#ifdef")).dropBefore("#ifdef", 3),
        )
    }

    @Test
    fun constantsOfAnEnumStayInFrontOfItsMethods() {
        val source = example(
            "java",
            """
            enum Op {
                PLUS {
                    int a;
                },
                MINUS {
                    int a;
                };

                int size;
                void apply() {
                }
            }
            """,
            block(1, 12, "Op").copy(header = "enum Op"),
            block(2, 4, "PLUS"), block(5, 7, "MINUS"), block(10, 11, "apply"),
        )
        assertEquals("UNSUITABLE", source.drop("PLUS", "apply"))
        assertEquals("UNSUITABLE", source.drop("apply", "PLUS"))
        assertEquals(
            """
            enum Op {
                MINUS {
                    int a;
                },
                PLUS {
                    int a;
                };

                int size;
                void apply() {
                }
            }
            """.trimIndent(),
            source.drop("MINUS", "PLUS"),
        )
        assertEquals(
            """
            enum Op {
                PLUS {
                    int a;
                },
                MINUS {
                    int a;
                };

                void apply() {
                }
                int size;
            }
            """.trimIndent(),
            source.dropBefore("apply", 9),
        )
    }

    @Test
    fun argumentsClosingTheCallAreNotExchanged() {
        val source = example(
            "java",
            """
            source.subscribe(
                (value) -> {
                    store(value);
                },
                (error) -> {
                    log(error);
                });
            done();
            """,
            block(2, 4, "value"), block(5, 7, "error"),
        )
        assertEquals("NO_GAP", source.drop("value", "error"))
        assertEquals("INSEPARABLE", source.drop("error", "value"))
        assertEquals("UNSUITABLE", source.dropBefore("value", 8))
        assertEquals("a place for statements", "UNSUITABLE", source.dropBefore("value", 7))
    }

    @Test
    fun statementsAreNotPutIntoArgumentsOrDeclarations() {
        val call = example(
            "tsjs",
            """
            button.addEventListener(
                'click',
                (event) => {
                    run(event);
                },
            );
            for (const a of b) {
                a();
            }
            """,
            block(3, 5, "event"), block(7, 9, "for"),
        )
        assertEquals("UNSUITABLE", call.drop("for", "event"))
        assertEquals("UNSUITABLE", call.dropBefore("for", 2))
        assertEquals("NO_GAP", call.dropBefore("for", 4, scope = 3))

        val property = example(
            "kotlin",
            """
            var limit: Int
                get() = 1
                set(value) {
                    field = value
                }

            fun reset() {
                limit = 0
            }
            """,
            block(3, 5, "limit"), block(7, 9, "reset"),
        )
        assertEquals("NO_GAP", property.drop("reset", "limit"))
        assertEquals("INSEPARABLE", property.drop("limit", "reset"))
        val unbraced = example("java", "if (a)\n    b();\nwhile (c) {\n    d();\n}", block(3, 5, "while"))
        assertEquals("NO_GAP", unbraced.dropBefore("while", 2))
        assertEquals("while (c) {\n    d();\n}\nif (a)\n    b();", unbraced.dropBefore("while", 1))
    }

    @Test
    fun theResultOfARustFunctionStaysLast() {
        fun result(code: String): Example = example(
            "rust",
            "fn a() -> u32 {\n    if log {\n        b();\n    }\n    $code\n}",
            block(1, 7, "a").copy(header = "fn a() -> u32"), block(2, 4, "if"), block(5, 6, "last"),
        )
        assertEquals("RESULT", result("match c {\n        _ => 1 }").drop("last", "if"))
        assertEquals("RESULT", result("match c {\n        _ => 1 }").drop("if", "last"))
        assertEquals("RESULT", result("A {\n        c }").drop("if", "last"))
        assertEquals(
            """
            fn a() -> u32 {
                match c {
                    _ => 1 };
                if log {
                    b();
                }
            }
            """.trimIndent(),
            result("match c {\n        _ => 1 };").drop("if", "last"),
        )
        // Nothing is returned here, so any statement may be the last one
        val unit = example(
            "rust",
            """
            fn a(f: impl Fn() -> u8) {
                if b {
                }
                for c in d {
                }
            }
            """,
            block(1, 6, "a").copy(header = "fn a(f: impl Fn() -> u8)"), block(2, 3, "if"), block(4, 5, "for"),
        )
        assertEquals(
            """
            fn a(f: impl Fn() -> u8) {
                for c in d {
                }
                if b {
                }
            }
            """.trimIndent(),
            unit.drop("if", "for"),
        )
    }

    @Test
    fun theValueOfAnAssignedRustBlockStaysLast() {
        val source = example(
            "rust",
            "fn a() {\n    let b = unsafe {\n        if c {\n        }\n        match d {\n            _ => 1,\n        }\n    };\n}",
            block(1, 9, "a"), block(2, 8, "unsafe"), block(3, 4, "if"), block(5, 7, "match"),
        )
        assertEquals("RESULT", source.drop("match", "if"))
        assertEquals("RESULT", source.drop("if", "match"))
    }

    @Test
    fun functionsBehindTheLastStatementAreNotTheResultOfARustFunction() {
        val source = example(
            "rust",
            "fn a() -> u8 {\n    return b();\n\n    fn b() -> u8 {\n    }\n\n    pub(super) unsafe extern \"C\" fn c() {\n    }\n}",
            block(1, 9, "a"), block(4, 5, "b"), block(7, 8, "c"),
        )
        assertEquals("    fn b() -> u8 {", source.drop("b", "c")?.lines()?.get(6))
        assertEquals(source.drop("b", "c"), source.drop("c", "b"))
    }

    @Test
    fun commentsAndAnnotationsStayWithTheCodeBelowThem() {
        val source = example(
            "rust",
            """
            #![allow(dead_code)]
            //! Module

            // Limits the size
            #[cfg(
                unix
            )]
            const MAX: usize = 1;

            fn run() {
            }
            """,
            block(10, 11, "run"),
        )
        val moved = """
            #![allow(dead_code)]
            //! Module

            fn run() {
            }

            // Limits the size
            #[cfg(
                unix
            )]
            const MAX: usize = 1;
        """.trimIndent()
        for (line in listOf(4, 5, 8)) assertEquals(moved, source.dropBefore("run", line))
        assertEquals("UNSUITABLE", source.dropBefore("run", 6))
        assertEquals("NO_GAP", source.dropBefore("run", 2))

        val script = example(
            "tsjs",
            """
            first();
            // eslint-disable-next-line no-eval
            eval(() => {
            });
            """,
            block(3, 4, "eval"),
        )
        assertEquals("// eslint-disable-next-line no-eval\neval(() => {\n});\nfirst();", script.dropBefore("eval", 1))
    }

    @Test
    fun commentsDirectlyAboveABlockMoveAlongEvenIfTheyAreNotItsDescription() {
        val java = example("java", "a();\n/* Explains\n   the condition */\nif (b) {\n}\nc();", block(4, 5, "if"))
        assertEquals("/* Explains\n   the condition */\nif (b) {\n}\na();\nc();", java.dropBefore("if", 1))
        val python = example(
            "python",
            "def a():\n    pass\n\n\n# Used by c\n@cache\ndef b():\n    \"\"\"Doc.\"\"\"",
            block(1, 2, "a"), block(6, 8, "b"),
        )
        assertEquals(
            "# Used by c\n@cache\ndef b():\n    \"\"\"Doc.\"\"\"\n\n\ndef a():\n    pass",
            python.drop("b", "a"),
        )
        for (directive in listOf(
            "/* eslint-disable-next-line no-constant-condition */",
            "/* istanbul ignore next */",
            "// language=HTML",
        )) {
            val loop = "$directive\nwhile (true) {\n}"
            assertEquals("$loop\na();", example("tsjs", "a();\n$loop", block(3, 4, "while")).dropBefore("while", 1))
        }
        val framed = "# ------\n# Doc\n# ------\nif b:\n    c()"
        assertEquals("$framed\na()", example("python", "a()\n$framed", block(3, 6, "if")).dropBefore("if", 1))
    }

    @Test
    fun commentsAboutSomethingElseStayWhereTheyAre() {
        for (comment in listOf("/* Copyright (c) 2024 Somebody */", "/* eslint-disable no-eval */")) {
            val source = example("tsjs", "$comment\nif (a) {\n}\nb();", block(2, 3, "if"))
            assertEquals("$comment\nb();\nif (a) {\n}", source.dropBefore("if", 5))
        }
        val branches = example(
            "java",
            "switch (a) {\ncase 1:\n    b();\n/* falls through */\ncase 2:\n    c();\n    break;\ncase 3:\n    d();\n}",
            block(1, 10, "switch"), block(2, 3, "1"), block(5, 7, "2"), block(8, 9, "3"),
        )
        assertEquals(listOf("/* falls through */", "case 3:"), branches.drop("2", "3")?.lines()?.slice(3..4))
    }

    @Test
    fun commentsBelongToTheCodeBelowThemHoweverTheyAreIndented() {
        val source = example("java", "a();\n\n    /* Explains b */\nb();\nif (c) {\n}", block(5, 6, "if"))
        for (line in 3..4) {
            assertEquals("a();\n\nif (c) {\n}\n    /* Explains b */\nb();", source.dropBefore("if", line))
        }
    }

    @Test
    fun theBeginningOfADeclarationIsNotSeparatedFromTheRest() {
        val source = example("cpp", "static int __attribute__((pure))\nb(void);\nvoid a() {\n}", block(3, 4, "a"))
        assertEquals("NO_GAP", source.dropBefore("a", 2))
    }

    @Test
    fun nothingIsPutBetweenAnnotationsOrDocumentationAndTheirDeclaration() {
        val java = example(
            "java",
            """
            class A {
                /** Runs. */
                @Override
                @Transactional(timeout = 1)
                public void run() {
                }

                /** @param a ignored */
                void save(int a) {
                }
            }
            """,
            block(1, 11, "A"), block(2, 6, "run"), block(9, 10, "save"),
        )
        val moved = """
            class A {
                /** @param a ignored */
                void save(int a) {
                }

                /** Runs. */
                @Override
                @Transactional(timeout = 1)
                public void run() {
                }
            }
        """.trimIndent()
        for (line in 2..5) assertEquals("line $line", moved, java.dropBefore("save", line))

        val python = example(
            "python",
            """
            class A:
                @cache["b"].get
                def run(self):
                    pass

                def save(self):
                    pass
            """,
            block(1, 7, "A"), block(2, 4, "run"), block(6, 7, "save"),
        )
        assertEquals(python.dropBefore("save", 2), python.dropBefore("save", 3))
        assertEquals("    @cache[\"b\"].get", python.dropBefore("save", 3)?.lines()?.get(4))
    }

    @Test
    fun blankLinesAndCommentsDoNotSeparateAnAnnotationFromItsDeclaration() {
        val kotlin = example(
            "kotlin",
            """
            @Test
            // Checks it

            private
            fun a() {
            }

            fun b() {
            }
            """,
            block(8, 9, "b"),
        )
        for (line in 1..4) assertEquals("line $line", "fun b() {", kotlin.dropBefore("b", line)?.lines()?.first())
        assertEquals("NO_GAP", kotlin.dropBefore("b", 5))

        val cpp = example(
            "cpp",
            """
            //! Runs
            __attribute__((noinline))
            static int
            run() {
            }
            template <typename T>
            requires requires(T a) { a + 1; }
            void add() {
            }
            void a() {
            }
            """,
            block(3, 5, "run"), block(6, 9, "add"), block(10, 11, "a"),
        )
        for (line in 1..3) assertEquals("line $line", "void a() {", cpp.dropBefore("a", line)?.lines()?.first())
        for (line in listOf(4, 7)) assertEquals("line $line", "NO_GAP", cpp.dropBefore("a", line))
        for (line in listOf(6, 8)) assertEquals("line $line", "void a() {", cpp.dropBefore("a", line)?.lines()?.get(5))
        assertEquals("//! Runs", cpp.drop("run", "a")?.lines()?.get(6))
        val java = example(
            "java",
            "class A {\n    /* package-private */ static void b() {\n    }\n    void c() {\n    }\n}",
            block(1, 6, "A"), block(2, 3, "b"), block(4, 5, "c"),
        )
        assertEquals(
            "class A {\n    void c() {\n    }\n    /* package-private */ static void b() {\n    }\n}",
            java.drop("b", "c"),
        )
    }

    @Test
    fun membersBeginningWithACharacterOfAnOperatorAreNotSeparatedFromOthers() {
        val script = example(
            "tsjs",
            "class A {\n  a () {\n  }\n\n  * b () {\n  }\n}",
            block(1, 7, "A"), block(2, 3, "a"), block(5, 6, "b"),
        )
        assertEquals("class A {\n  * b () {\n  }\n\n  a () {\n  }\n}", script.drop("a", "b"))
        val branches = example(
            "kotlin",
            "when {\n    a -> {\n    }\n    b -> {\n    }\n    else /* c */ -> {\n    }\n}",
            block(1, 8, "when"), block(2, 3, "a"), block(4, 5, "b"),
        )
        assertEquals(
            "when {\n    b -> {\n    }\n    a -> {\n    }\n    else /* c */ -> {\n    }\n}",
            branches.drop("b", "a"),
        )
    }

    @Test
    fun methodsNamedLikeClausesAreMembers() {
        val source = example(
            "tsjs",
            """
            const a = {
                then(b) {
                },
                catch(c) {
                },
                name: 'd'
            };
            e = 'f'
            for (;;) {
            }
            """,
            block(2, 3, "then"), block(4, 5, "catch"), block(9, 10, "for"),
        )
        assertEquals(source.drop("then", "catch"), source.drop("catch", "then"))
        assertEquals("a string does not continue", "for (;;) {", source.dropBefore("for", 8)?.lines()?.get(7))
    }

    @Test
    fun firstStatementOfALambdaIsNoPartOfItsParameters() {
        val source = example(
            "kotlin",
            """
            a.forEach { b ->
                if (b) {
                }
                c()
            }
            when (a) {
                b ->
                    d {
                    }
                else -> {
                }
            }
            """,
            block(2, 3, "if"), block(8, 9, "d"),
        )
        assertEquals("a.forEach { b ->\n    c()\n    if (b) {\n    }\n}", source.dropBefore("if", 5)?.lines()?.take(5)?.joinToString("\n"))
        assertEquals("INSEPARABLE", source.dropBefore("d", 5))
        assertEquals("NO_GAP", source.dropBefore("if", 8))
    }

    @Test
    fun scriptsWithoutSemicolonsDoNotCallTheStatementAbove() {
        fun source(end: String): Example = example(
            "tsjs",
            "const a = {\n    b: 1,\n}$end\n\nfunction c() {\n}\n\n(d.e = f()).g = 2",
            block(1, 3, "a"), block(5, 6, "c"),
        )
        assertEquals("UNSUITABLE", source("").drop("c", "a"))
        assertEquals("function c() {", source(";").drop("c", "a")?.lines()?.first())
    }

    @Test
    fun propertiesAndElementsMoveBetweenObjectsAndArrays() {
        val source = example(
            "tsjs",
            """
            const a = {
                b() {
                    c();
                },
                d: 1,
            };
            const e = {
                f() {
                    g();
                },
            };
            h(
                () => {
                    i();
                },
                j,
            );
            """,
            block(2, 4, "b"), block(8, 10, "f"), block(13, 15, "argument"),
        )
        val moved = """
            const a = {
                d: 1,
            };
            const e = {
                f() {
                    g();
                },
                b() {
                    c();
                },
            };
        """.trimIndent()
        assertEquals(moved, source.drop("b", "f")?.lines()?.take(11)?.joinToString("\n"))
        assertEquals(moved, source.dropBefore("b", 11)?.lines()?.take(11)?.joinToString("\n"))
        assertEquals("UNSUITABLE", source.drop("b", "argument"))
        assertEquals("UNSUITABLE", source.dropBefore("b", 12))
    }

    @Test
    fun blocksOnlyGoWhereTheirKindOfCodeBelongs() {
        val rust = example(
            "rust",
            """
            fn a() {
                if b {
                }
                let f = F {
                    g: 1,
                    ..h()
                };
                match unsafe { i } {
                    j => {}
                }
                #![allow(unused)]
            }
            impl K {
                fn l(&self) {
                }
            }
            """,
            block(1, 12, "a"), block(2, 3, "if"), block(14, 15, "l"),
        )
        for (line in listOf(5, 7, 9, 10, 11, 14, 16)) assertEquals("line $line", "UNSUITABLE", rust.dropBefore("if", line))
        assertEquals("fn l(&self) {", rust.dropBefore("l", 1)?.lines()?.first())

        val java = example(
            "java",
            """
            class A {
                A() {
                }
                void b() {
                    if (c) {
                    }
                }
                class D {
                }
            }
            class E {
            }
            """,
            block(1, 10, "A"), block(2, 3, "A()"), block(4, 7, "b"), block(5, 6, "if"), block(8, 9, "D"), block(11, 12, "E"),
        )
        for (line in listOf(1, 4, 10, 13)) assertEquals("line $line", "UNSUITABLE", java.dropBefore("if", line))
        for (line in listOf(1, 3, 13)) assertEquals("line $line", "UNSUITABLE", java.dropBefore("b", line))
        assertEquals("UNSUITABLE", java.dropBefore("A()", 9))
        assertEquals("class D {", java.dropBefore("D", 1)?.lines()?.first())
        assertEquals("    class E {", java.drop("E", "b")?.lines()?.get(3))
    }

    @Test
    fun cppFieldsStayInTheirTypeAndConstructorsInTheirClass() {
        val fields = example(
            "cpp",
            """
            struct A {
            #ifdef B
                struct C c;
            #endif
                union {
                    int d;
                } e;
                struct F {
                    int g;
                };
            };

            void h() {
            }
            """,
            block(1, 11, "A"), block(2, 4, "#ifdef"), block(5, 7, "union"), block(8, 10, "F"), block(13, 14, "h"),
        )
        assertEquals("UNSUITABLE", fields.drop("#ifdef", "h"))
        assertEquals("UNSUITABLE", fields.drop("union", "h"))
        assertEquals("struct F {", fields.drop("F", "h")?.lines()?.get(11))
        val sections = example(
            "cpp",
            "class A {\npublic:\n    A(int a) {\n    }\n\nprivate:\n    void b() {\n    }\n};",
            block(1, 9, "A"), block(3, 4, "constructor"), block(7, 8, "b"),
        )
        assertEquals(
            "class A {\npublic:\nprivate:\n    void b() {\n    }\n\n    A(int a) {\n    }\n};",
            sections.drop("constructor", "b"),
        )
    }

    @Test
    fun returningStatementsStayInPythonFunctions() {
        val source = example(
            "python",
            """
            def a():
                if b:
                    return c
                d()

            def e():
                f()

            if g:
                h()
            """,
            block(1, 4, "a"), block(2, 3, "if"), block(6, 7, "e"), block(9, 10, "g"),
        )
        assertEquals("UNSUITABLE", source.drop("if", "g"))
        assertEquals("UNSUITABLE", source.dropBefore("if", 1))
        assertEquals("def e():\n    f()\n    if b:\n        return c", source.dropBefore("if", 8)?.lines()?.slice(3..6)?.joinToString("\n"))
        assertEquals("def a():", source.drop("a", "g")?.lines()?.get(6))
    }

    @Test
    fun labelsStayInFrontOfTheirLoop() {
        val source = example(
            "java",
            """
            outer:
            for (;;) {
                break outer;
            }
            if (a) {
            }
            """,
            block(1, 4, "outer"), block(5, 6, "if"),
        )
        for (line in 1..2) {
            assertEquals("if (a) {\n}\nouter:\nfor (;;) {\n    break outer;\n}", source.dropBefore("if", line))
        }
    }

    @Test
    fun labelsStayInFrontOfTheirLoopInKotlinToo() {
        val source = example(
            "kotlin",
            "fun a() {\n    if (b) {\n    }\n    outer@\n    for (c in d) {\n    }\n    e()\n}",
            block(1, 8, "a"), block(2, 3, "if"), block(5, 6, "for"),
        )
        assertEquals(
            "fun a() {\n    outer@\n    for (c in d) {\n    }\n    if (b) {\n    }\n    e()\n}",
            source.drop("for", "if"),
        )
        assertEquals("Behind the label", null, source.dropBefore("if", 5))
    }

    @Test
    fun untidyIndentationIsTolerated() {
        val source = example(
            "java",
            """
            class A {
              void load() {
                }

                void save() {
                }

                void run() {
                }
            }
            """,
            block(1, 10, "A"), block(2, 3, "load"), block(5, 6, "save"), block(8, 9, "run"),
        )
        assertEquals(
            """
            class A {
              void load() {
                }

                void run() {
                }

                void save() {
                }
            }
            """.trimIndent(),
            source.drop("run", "save"),
        )
        assertEquals(
            """
            class A {
              void save() {
              }

              void load() {
                }

                void run() {
                }
            }
            """.trimIndent(),
            source.dropBefore("save", 2),
        )
    }

    @Test
    fun untidyIndentationDoesNotMakeMembersOrStatementsInseparable() {
        val members = example(
            "java",
            "class A {\n    void a() {\n    }\n\n   void b() {\n   }\n\n     void c() {\n     }\n}",
            block(1, 10, "A"), block(2, 3, "a"), block(5, 6, "b"), block(8, 9, "c"),
        )
        assertEquals(
            "class A {\n    void b() {\n    }\n\n    void a() {\n    }\n\n     void c() {\n     }\n}",
            members.drop("b", "a"),
        )
        val annotated = example(
            "java",
            "class A {\n    void a() {\n    }\n\n    @Override\n  public void b() {\n  }\n}",
            block(1, 8, "A"), block(2, 3, "a"),
        )
        assertEquals(null, annotated.dropBefore("a", 6))
        val kotlin = example(
            "kotlin",
            "class A {\n  fun a() {\n  }\n\n    fun b() = c\n\n  fun d() {\n  }\n}",
            block(1, 9, "A"), block(2, 3, "a"), block(7, 8, "d"),
        )
        assertEquals(
            "class A {\n  fun d() {\n  }\n\n  fun a() {\n  }\n\n    fun b() = c\n}",
            kotlin.drop("d", "a"),
        )
        val commented = example(
            "java",
            "void a() {\n    b();\n//    c();\n    if (d) {\n    }\n    e();\n}",
            block(1, 7, "a"), block(3, 5, "if"),
        )
        assertEquals("void a() {\n    b();\n    e();\n//    c();\n    if (d) {\n    }\n}", commented.dropBefore("if", 7))
    }

    @Test
    fun codeDoesNotEnterMacrosOrLeaveIncludeGuards() {
        val rust = example(
            "rust",
            """
            tokio::select! {
                a = b() => {
                    c();
                }
            }
            if d {
            }
            """,
            block(6, 7, "if"),
        )
        for (line in 2..4) assertEquals("UNSUITABLE", rust.dropBefore("if", line))
        val header = example("cpp", "#ifndef A_H\n#define A_H\n\n#include <a>\nvoid run() {\n}\n#endif\n", block(5, 6, "run"))
        for (line in listOf(1, 2, 3, 4, 8)) assertEquals("UNSUITABLE", header.dropBefore("run", line))
    }

    @Test
    fun importsAndDocstringsStayInFront() {
        val java = example("java", "package a;\n\nimport a.B;\nimport a.C;\n\nclass D {\n}", block(6, 7, "D"))
        for (line in listOf(1, 3, 4)) assertEquals("UNSUITABLE", java.dropBefore("D", line))
        val constructor = example(
            "java",
            """
            A() {
                super(1);
                if (b) {
                    c();
                }
            }
            """,
            block(3, 5, "if"),
        )
        assertEquals("UNSUITABLE", constructor.dropBefore("if", 2))

        val python = example(
            "python",
            "\"\"\"Module.\"\"\"\nimport os\n\ndef load():\n    \"\"\"Loads.\"\"\"\n    a()\n    if b:\n        c()",
            block(4, 8, "load").copy(docLineRange = 4..4), block(7, 8, "if"),
        )
        assertEquals("NO_GAP", python.dropBefore("if", 5))
        assertEquals("UNSUITABLE", python.dropBefore("load", 1))
        assertEquals("UNSUITABLE", python.dropBefore("load", 2))
        val described = example(
            "java",
            """
            // @step: Outer
            // More about it
            first();
            if (a) {
            }
            // @end
            """,
            block(4, 5, "if"),
        )
        assertEquals("NO_GAP", described.dropBefore("if", 2))
        assertEquals("// @step: Outer\n// More about it\nif (a) {\n}\nfirst();\n// @end", described.dropBefore("if", 3))
    }

    @Test
    fun importsAndCallsOfOtherConstructorsBelowOtherCodeDoNotHaveToStayInFront() {
        val python = example(
            "python",
            "import a\n\ndef b():\n    pass\n\ndef c():\n    pass\n\nimport d\n\ndef e():\n    pass",
            block(3, 4, "b"), block(6, 7, "c"), block(11, 12, "e"),
        )
        assertEquals(
            "import a\n\ndef c():\n    pass\n\ndef b():\n    pass\n\nimport d\n\ndef e():\n    pass",
            python.drop("b", "c"),
        )
        assertEquals("UNSUITABLE", python.dropBefore("b", 1))
        val script = example(
            "tsjs",
            "class A extends B {\n  constructor() {\n    if (c) {\n    }\n    if (d) {\n    }\n    super()\n  }\n}",
            block(1, 9, "A"), block(2, 8, "constructor"), block(3, 4, "c"), block(5, 6, "d"),
        )
        assertEquals(
            "class A extends B {\n  constructor() {\n    if (d) {\n    }\n    if (c) {\n    }\n    super()\n  }\n}",
            script.drop("c", "d"),
        )
    }

    @Test
    fun descriptionsDoNotMergeWithTheCommentsAboveThem() {
        val source = example(
            "java",
            """
            // @step: Outer
            // More about it
            first();
            // Checks the result
            if (a) {
            }
            // @end
            """,
            block(4, 6, "if"),
        )
        assertEquals(
            """
            // @step: Outer
            // More about it

            // Checks the result
            if (a) {
            }
            first();
            // @end
            """.trimIndent(),
            source.dropBefore("if", 3),
        )
        val below = example(
            "java",
            """
            // @step: Outer
            // @step: A
            a();
            // @end
            // Checks the result
            if (a) {
            }
            // @end
            """,
            block(5, 7, "if"),
        )
        assertEquals(
            """
            // @step: Outer

            // Checks the result
            if (a) {
            }
            // @step: A
            a();
            // @end
            // @end
            """.trimIndent(),
            below.drop("A", "if"),
        )

        val fallThrough = example(
            "java",
            """
            void run() {
                if (a) {
                }
                switch (b) {
                    case 1:
                        c();
                        // fall through
                    case 2:
                        d();
                }
            }
            """,
            block(1, 11, "run"), block(2, 3, "if"), block(4, 10, "switch"),
        )
        assertEquals(
            """
            void run() {
                switch (b) {
                    case 1:
                        c();
                        // fall through

                        if (a) {
                        }
                    case 2:
                        d();
                }
            }
            """.trimIndent(),
            fallThrough.dropBefore("if", 8),
        )
    }

    @Test
    fun literalsAndMacrosAreNotSplit() {
        val macro = example(
            "cpp",
            """
            #define TWICE(x) \
                do { \
                    x; \
                } while (0)
            void a() {
            }
            """,
            block(5, 6, "a"),
        )
        for (line in 2..4) assertEquals("NO_GAP", macro.dropBefore("a", line))
        assertEquals(
            """
            void a() {
            }
            #define TWICE(x) \
                do { \
                    x; \
                } while (0)
            """.trimIndent(),
            macro.dropBefore("a", 1),
        )

        val literal = "const a = `\${b(() => {\n    if (c) {\n    }\n    d();\n})}`;"
        val template = example("tsjs", "$literal\nif (e) {\n}", block(2, 3, "inner"), block(6, 7, "outer"))
        for (line in 2..5) assertEquals("NO_GAP", template.dropBefore("outer", line))
        assertEquals("INSEPARABLE", template.dropBefore("inner", 1))
        assertEquals("if (e) {\n}\n$literal", template.dropBefore("outer", 1))
    }

    @Test
    fun blocksAdoptTheScopeTheyAreDroppedIn() {
        val source = example(
            "java",
            """
            void a() {
                b();
            }
            void c() {
                if (d) {
                    e();
                }
            }
            """,
            block(5, 7, "if"),
        )
        assertEquals(
            """
            void a() {
                b();
                if (d) {
                    e();
                }
            }
            void c() {
            }
            """.trimIndent(),
            source.dropBefore("if", 3),
        )
        val python = example(
            "python",
            """
            def a():
                b()

            def c():
                if d:
                    e()
                f()
            """,
            block(5, 6, "if"),
        )
        assertEquals("def a():\n    if d:\n        e()\n    b()\n\ndef c():\n    f()", python.dropBefore("if", 2))
        val only = example("python", "def a():\n    b()\n\ndef c():\n    if d:\n        e()", block(5, 6, "if"))
        assertEquals("ONLY", only.dropBefore("if", 2))
    }

    @Test
    fun pythonBlocksDroppedAboveAClauseBelongToTheBranchAbove() {
        val source = example("python", "try:\n    a()\nexcept E:\n    b()\nif c:\n    d()", block(5, 6, "if"))
        assertEquals("try:\n    a()\n    if c:\n        d()\nexcept E:\n    b()", source.dropBefore("if", 3))
    }

    @Test
    fun jsxElementsStayBetweenElements() {
        val source = example(
            "tsjs",
            """
            function List() {
                return (
                    <ul>
                        <Header
                            title="x"
                        />
                        <Rows>
                        </Rows>
                    </ul>
                );
            }
            if (a) {
            }
            """,
            block(1, 11, "List"), block(4, 6, "Header"), block(7, 8, "Rows"), block(12, 13, "if"),
        )
        assertEquals(source.drop("Header", "Rows"), source.drop("Rows", "Header"))
        assertEquals("UNSUITABLE", source.drop("if", "Rows"))
        assertEquals("UNSUITABLE", source.drop("Rows", "if"))
        assertEquals("UNSUITABLE", source.dropBefore("if", 9))
        assertEquals("an attribute", "UNSUITABLE", source.dropBefore("Rows", 5))
        assertEquals("NO_GAP", source.dropBefore("Rows", 6))
    }

    @Test
    fun cppStatementsStayInFunctions() {
        val source = example(
            "cpp",
            """
            int size;
            void a() {
                b();
                if (c) {
                }
            }
            void d() {
                e();
            }
            """,
            block(2, 6, "a"), block(4, 5, "if"), block(7, 9, "d"),
        )
        assertEquals("UNSUITABLE", source.dropBefore("if", 1))
        assertEquals("UNSUITABLE", source.dropBefore("d", 3))
        assertEquals(
            """
            int size;
            void a() {
                b();
            }
            void d() {
                if (c) {
                }
                e();
            }
            """.trimIndent(),
            source.dropBefore("if", 8),
        )
    }

    @Test
    fun branchesOfSwitchesAndPreprocessorDirectivesStayThere() {
        val source = example(
            "cpp",
            """
            void a() {
                switch (b) {
                    case 1:
                        c();
                        break;
                    case 2:
                        d();
                        break;
                }
                e();
            }
            #ifdef F
            void f() {
            }
            #else
            void g() {
            }
            #endif
            """,
            block(1, 11, "a"), block(2, 9, "switch"), block(3, 5, "case 1"), block(6, 8, "case 2"),
            block(12, 18, "#if"), block(15, 17, "#else"),
        )
        assertEquals("UNSUITABLE", source.dropBefore("case 1", 10))
        assertEquals("UNSUITABLE", source.dropBefore("case 1", 7))
        assertEquals(source.drop("case 2", "case 1"), source.drop("case 1", "case 2"))
        assertEquals("INSEPARABLE", source.drop("#else", "a"))

        val branches = example(
            "kotlin",
            """
            when (a) {
                1 -> {
                }
                else -> b()
            }
            if (c) {
            }
            """,
            block(1, 5, "when"), block(2, 3, "1"), block(6, 7, "if"),
        )
        assertEquals("UNSUITABLE", branches.dropBefore("if", 4))
        assertEquals("UNSUITABLE", branches.dropBefore("1", 6))
        assertEquals("void a() {", source.drop("#if", "a")?.lines()?.get(7))
    }

    @Test
    fun droppingABlockWhereItIsChangesNothing() {
        val source = example("java", "a();\n\n// @step: B\nb();\n// @end\n\nc();")
        for (line in 2..7) assertEquals(null, source.dropBefore("B", line))
    }

    /** A small file whose blocks are found by markers or listed by the test. */
    private class Example(val source: MovableSource) {

        /** The text after dropping the card of [summary] on the card of [target], coming from the other side of it. */
        fun drop(summary: String, target: String): String? {
            val (startLine, endLine) = rangeOf(target).let { it.first to it.last }
            val insertLine = if (rangeOf(summary).first < startLine) endLine + 1 else startLine
            return result(summary, DropTarget(insertLine, scopeLine = startLine))
        }

        /**
         * The text after dropping the card of [summary] in front of the 1-based [line], or the reason why it is not
         * possible.
         *
         * @param scope Line on which the card next to the drop location starts, if there is one.
         */
        fun dropBefore(summary: String, line: Int, scope: Int? = null): String? =
            result(summary, DropTarget(line - 1, scope?.minus(1)))

        private fun result(summary: String, target: DropTarget): String? =
            when (val outcome = BlockMovement.planDrop(source, rangeOf(summary), target)) {
                is BlockMovePlan -> outcome.applyTo(source.lines).joinToString("\n")
                is MoveObstacle -> outcome.name
                null -> null
            }

        private fun rangeOf(summary: String): IntRange =
            source.blocks.single { it.summary == summary }.let { it.startLine..it.endLine }
    }

    private fun example(languageId: String, text: String, vararg structural: SemanticBlock): Example {
        val syntax = when (languageId) {
            "python" -> CommentSyntax.HASH_STYLE
            "tsjs" -> CommentSyntax.JS_STYLE
            "kotlin" -> CommentSyntax.JVM_STYLE
            "java" -> CommentSyntax.JAVA_STYLE
            else -> CommentSyntax.C_STYLE
        }
        val lines = text.trimIndent().lines()
        val steps = SemanticBlockParser.parse(lines.joinToString("\n"), commentSyntax = syntax)
        val blocks = SemanticBlockMerger.mergeBlocks(steps, structural.asList())
        return Example(MovableSource(lines, languageId, syntax, blocks))
    }

    /** A block on the 1-based lines [firstLine] to [lastLine], which is a function if it has the name of one. */
    private fun block(firstLine: Int, lastLine: Int, summary: String) = SemanticBlock(
        startLine = firstLine - 1,
        endLine = lastLine - 1,
        summary = summary,
        description = "",
        kind = if (summary in FUNCTIONS) SemanticBlockKind.FUNCTION else SemanticBlockKind.CONTROL_FLOW,
        depth = 0,
    )

    private companion object {
        val FUNCTIONS = setOf("a", "b", "c", "d", "load", "save", "run", "reset", "apply")
    }
}
