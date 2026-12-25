package com.semanticunderstanding.lang.rust

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind

/** Covers details of the Rust PSI that the golden files in `testdata/parity/rust` do not record. */
class RustPsiExtractionTest : BasePlatformTestCase() {

    fun testPlainCommentsAttachedByTheParserStayOutsideTheBlock() {
        val block = blocks(
            """
            // region Setup
            fn first() {}
            // endregion
            fn second() {
                run();
            }
            """,
        ).single()

        assertEquals(3, block.startLine)
        assertFalse(block.hasExplicitDescription)
    }

    fun testNewDescriptionsGoAboveAttributes() {
        val (function, statement) = blocks(
            """
            fn before() {}

            #[inline]
            fn run() {
                #[allow(unused_unsafe)]
                unsafe {
                    reset();
                }
            }
            """,
        )

        assertEquals("fn run(...)", function.summary)
        assertEquals(2, function.annotationTargetLine)
        assertEquals(listOf("#[inline]"), function.badges)
        assertEquals("unsafe", statement.summary)
        assertEquals(4, statement.annotationTargetLine)
        assertEquals(listOf("#[allow(unused_unsafe)]"), statement.badges)
    }

    fun testWrappedAttributesBecomeOneBadge() {
        val block = blocks(
            """
            #[cfg(all(
                unix,
                feature = "io",
            ))]
            #[values(["a", "b"])]
            struct Socket {
                fd: i32,
            }
            """,
        ).single()

        assertEquals(listOf("#[cfg(...)]", "#[values]"), block.badges)
        assertEquals(listOf("#[cfg(all( unix, feature = \"io\", ))]", "#[values([\"a\", \"b\"])]"), block.rawAnnotations)
    }

    fun testElseIfBelongsToTheOutermostIf() {
        val labels = labels(
            """
            fn run() {
                if a {
                    one();
                } else if b {
                    two();
                } else if let Some(c) = d {
                    three();
                } else {
                    if e {
                        four();
                    }
                }
            }
            """,
        )

        assertEquals(listOf("fn run(...)", "if a", "if e"), labels)
    }

    fun testOnlyTheOutermostOfCoincidingConstructsIsABlock() {
        val labels = labels(
            """
            fn run(input: Input) {
                match input {
                    Input::Raw(raw) => unsafe {
                        raw.read()
                    },
                    Input::Task(task) => match task {
                        _ => skip(),
                    },
                }
                input.rows().map(|row| {
                    row.id
                });
                spawn(|| async {
                    tick();
                });
            }
            """,
        )

        val expected = listOf(
            "fn run(...)",
            "match input",
            "Input::Raw(raw) => ...",
            "Input::Task(task) => ...",
            "input.rows().map()",
            "|| async { ... }",
        )
        assertEquals(expected, labels)
    }

    fun testStructLiteralsAndPlainBlocksAreNotBlocks() {
        val labels = labels(
            """
            fn run() {
                let config = Config {
                    retries: 3,
                };
                {
                    config.apply();
                }
                const {
                    assert!(SIZE > 0);
                }
            }
            """,
        )

        assertEquals(listOf("fn run(...)"), labels)
    }

    fun testExitPointsAreAnchoredAtTheirKeywordOrOperator() {
        val source = """
            async fn run() -> Result<(), Error> {
                let page = client
                    .get(url)
                    .await
                    ?;
                // Give up
                #[cfg(debug_assertions)]
                anyhow::bail!("no page");
            }
        """.trimIndent()
        val exits = exits(source)

        assertEquals(listOf(ExitPointKind.AWAIT, ExitPointKind.PROPAGATE, ExitPointKind.THROW), exits.map { it.kind })
        assertEquals(listOf("await", "?;", "anyhow"), exits.map { source.substring(it.offset).takeWhile { c -> c !in ":\n" } })
        assertEquals(listOf(3, 4, 7), exits.map { it.line })
        assertEquals("anyhow::bail!(\"no page\")", exits.last().label)
    }

    fun testExitsInMacrosAreFoundOnlyWhereTheArgumentsAreExpressions() {
        val exits = exits(
            """
            fn run() -> Result<(), Error> {
                println!("{}", first()?);
                let all = vec![second()?];
                custom!(third()?, return);
                matches!(fourth()?, Some(_));
                dbg!(return fifth());
            }

            macro_rules! attempt {
                (${'$'}value:expr) => { return ${'$'}value? };
            }
            """,
        )

        assertEquals(listOf("first()?", "second()?", "return fifth()"), exits.map { it.label })
    }

    fun testMacroArgumentsAreParsedEvenIfTheRustPluginDoesNot() {
        val source = """
            fn run() -> Result<(), Error> {
                assert_eq!(first()?, dbg!(second()?, 2,).0,);
                std::assert![third()?,];
                assert!(
                    rows
                        .iter()
                        .map(|row| {
                            row.check()?;
                            row
                        })
                        .collect(),
                );
                other!(skipped()?, 1,);
                assert!(a b, skipped()?,);
            }
        """.trimIndent()
        val exits = exits(source)

        assertEquals(listOf("first()?", "second()?", "third()?", "row.check()?"), exits.map { it.label })
        assertEquals(exits.map { it.offset }, exits.map { source.indexOf(it.label) + it.label.lastIndex })
        assertEquals(listOf(1, 1, 2, 7), exits.map { it.line })
        val blocks = blocks(source).map { Triple(it.summary, it.startLine, it.endLine) }
        val expected = listOf(
            Triple("fn run(...)", 0, 14), Triple("rows.iter().map().collect()", 4, 10), Triple("|row| { ... }", 6, 9),
        )
        assertEquals(expected, blocks)
    }

    fun testIncompleteCodeIsTolerated() {
        val snippets = listOf(
            "fn", "fn (", "struct {\n", "impl {\n}", "impl for X {\n}", "mod {\n}", "macro_rules! {\n}", "extern {\n}",
            "type\n= X;", "enum {\n", "trait {\n}", "fn f() {\n match {\n _ =>\n\n }\n}", "fn f() {\n if {\n }\n}",
            "fn f() {\n let Some(x) = else {\n };\n}", "fn f() {\n for in {\n }\n while {\n }\n}",
            "fn f() {\n items\n .iter()\n .map().\n}", "fn f() {\n |x| {\n", "fn f() { return", "fn f() { break '; }",
            "fn f() { x.await.\n", "fn f() { ?? }", "fn f() { !() }", "#[", "#[a\nfn f() {\n}", "/** open", "",
            "fn f() { assert!(", "fn f() { assert!(a?,", "fn f() { assert!(a?, }", "fn f() { dbg!(a, b", "assert!(,)", "dbg!()",
        )
        for (snippet in snippets) {
            blocks(snippet)
            exits(snippet)
        }
    }

    private fun labels(source: String): List<String> = blocks(source).map { it.summary }

    private fun blocks(source: String): List<SemanticBlock> {
        val file = myFixture.configureByText("sample.rs", source.trimIndent())
        return RustSemanticLanguageSupport().extractPsiBlocks(file, myFixture.editor.document)
    }

    private fun exits(source: String): List<ExitPoint> {
        val file = myFixture.configureByText("sample.rs", source.trimIndent())
        return RustSemanticLanguageSupport().findExitPoints(file, myFixture.editor.document)
    }
}
