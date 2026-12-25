package com.semanticunderstanding.lang.java

import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.editor.EditorFactory
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.testing.ParityFixtures
import java.nio.file.Files

/** Extraction from real Java PSI for cases where tree shape and line layout interact. */
class JavaPsiBlocksTest : BasePlatformTestCase() {

    private fun blocksOf(source: String): List<SemanticBlock> {
        val file = myFixture.configureByText("Sample.java", source.trimIndent())
        return JavaPsiBlockExtractor.extract(file, myFixture.editor.document)
    }

    private fun blocksInMethod(body: String): List<SemanticBlock> =
        blocksOf("class A {\nvoid m() {\n${body.trimIndent()}\n}\n}").drop(2)

    private fun List<SemanticBlock>.spans() = map { it.startLine..it.endLine }

    fun testInlineAnnotationKeepsHeaderAndIgnoresMemberComments() {
        val (type, method) = blocksOf(
            """
            @Service class A {
                /** Describes only the method. */
                @Override public void x() {
                }
            }
            """
        )
        assertEquals("class A", type.header)
        assertEquals(listOf("@Service"), type.badges)
        assertFalse(type.hasExplicitDescription)
        assertEquals("public void x()", method.header)
        assertEquals(listOf("@Override"), method.badges)
        assertEquals("Describes only the method.", method.summary)
    }

    fun testNewJavadocGoesAboveTheAnnotationStack() {
        val method = blocksOf(
            """
            class A {
                @Transactional
                @Cacheable(
                    "orders"
                )
                public void x() {
                }
            }
            """
        ).last()
        assertEquals(1, method.annotationTargetLine)
        assertEquals(1, method.startLine)
        assertEquals(CommentTemplate.BLOCK_DOC_LINE, method.commentTemplate)
        assertEquals(listOf("@Transactional", "@Cacheable"), method.badges)
        assertEquals("@Cacheable( \"orders\" )", method.rawAnnotations.last())
    }

    fun testCommentsBoundIntoDeclarationsAreNotPartOfTheCode() {
        val method = blocksOf(
            """
            class A {
                // Closes the door
                @Override
                void close() {
                } /* spans
                     lines */
            }
            """
        ).last()
        assertEquals("Closes the door", method.summary)
        assertEquals(1..4, method.startLine..method.endLine)
        assertEquals(2, method.annotationTargetLine)
    }

    fun testTagOnlyJavadocIsNeverDoubled() {
        val method = blocksOf(
            """
            class A {
                /** @param x the x */
                @Deprecated
                void x(int x) {
                }
            }
            """
        ).last()
        assertFalse(method.hasExplicitDescription)
        assertEquals(2, method.annotationTargetLine)
        assertEquals(CommentTemplate.LINE_COMMENT, method.commentTemplate)
    }

    fun testMarkdownJavadoc() {
        val method = blocksOf("class A {\n/// Runs *fast*.\n/// @return nothing\n@Fast\nvoid x() {\n}\n}").last()
        assertEquals("Runs *fast*.", method.summary)
        assertEquals("", method.description)
        assertEquals(1, method.startLine)
    }

    fun testOutermostBlockOwnsTheCommentAbove() {
        val blocks = blocksInMethod(
            """
            // Notify every listener
            listeners.stream().forEach(l -> {
                // Listeners must be fast
                l.fire();
            });
            // Load the order
            var o = repo.find(1).map(x -> {
                return x;
            })
                .orElse(null);
            """
        )
        assertEquals(listOf("Notify every listener", "Load the order", "x -> { ... }"), blocks.map { it.summary })
        assertEquals(listOf(2..6, 7..11, 8..10), blocks.spans())
        assertNull(blocks[1].insertionLine)
        assertEquals(9, blocks[2].insertionLine)
        assertEquals("    ", blocks[2].insertionIndent)
    }

    fun testCatchDescriptionLivesInsideTheClause() {
        val blocks = blocksInMethod(
            """
            try {
                read();
                // belongs to the try body
            } catch (IOException e) {
                // Use the cached copy
                fallBack();
            } catch (RuntimeException e) {
            } finally {
            }
            """
        )
        assertEquals(listOf(2..10, 5..7, 9..10), blocks.spans())
        assertEquals(listOf("try / catch / finally", "Use the cached copy", "finally"), blocks.map { it.summary })
        assertEquals(6..6, blocks[1].docLineRange)
        assertEquals(6, blocks[1].insertionLine)
        assertNull(blocks[2].docLineRange)
        assertEquals(10, blocks[2].insertionLine)
        assertEquals("    ", blocks[2].insertionIndent)
    }

    fun testBlocksNeverShareABoundaryLine() {
        val blocks = blocksInMethod(
            """
            run(() -> {
                a();
            }, () -> {
                b();
            }, new Task() {
                int c;
            });
            """
        )
        assertEquals(listOf(2..3, 4..5, 6..8), blocks.spans())
    }

    fun testChainsNeedTwoCallsAndThreeLines() {
        val blocks = blocksInMethod(
            """
            single(a,
                b,
                c);
            twoLines.a()
                .b();
            a.b(1,
                2).c(
                3);
            """
        )
        assertEquals(listOf("a.b().c()"), blocks.map { it.summary })
    }

    fun testChainKinds() {
        fun kindOf(chain: String) = blocksInMethod("var x = ${chain.replace(".", "\n.")};").first().kind
        assertEquals(SemanticBlockKind.TRANSFORM, kindOf("orders.stream().map(f).toList()"))
        assertEquals(SemanticBlockKind.TRANSFORM, kindOf("Comparator.comparing(f).thenComparing(g)"))
        assertEquals(SemanticBlockKind.ASYNC, kindOf("load(id).thenCompose(f).whenComplete(g)"))
        assertEquals(SemanticBlockKind.ASYNC, kindOf("Mono.just(1).map(f).filter(g)"))
        assertEquals(SemanticBlockKind.ASYNC, kindOf("client.newBuilder().build().sendAsync(r)"))
        assertEquals(SemanticBlockKind.DSL, kindOf("User.builder().name(n).build()"))
    }

    fun testChainLabelsElideArgumentsAndTypeArguments() {
        fun labelOf(chain: String) = blocksInMethod("var x = $chain;").first().summary
        assertEquals("Stream.of().map().toList()", labelOf("Stream.<String>of(a, b)\n.map(x -> { return x; })\n.toList()"))
        assertEquals("new Foo().bar().baz()", labelOf("new Foo<String>(1)\n.bar()\n.baz()"))
        assertEquals("\"a b\".chars().sum()", labelOf("\"a b\"\n.chars()\n.sum()"))
        assertEquals("(a + b).foo().bar()", labelOf("(a + /* c */ b)\n.foo()\n.bar()"))
        assertEquals("super.foo().bar()", labelOf("super\n.foo()\n.bar()"))
    }

    fun testLabeledStatementReplacesItsBody() {
        val blocks = blocksInMethod(
            """
            retry: try {
                a();
            } finally {
                b();
            }
            first: second: while (x) {
                break first;
            }
            """
        )
        assertEquals(
            listOf("retry: try / finally", "finally", "first: second: while (x)"),
            blocks.map { it.summary },
        )
    }

    fun testCaseGroups() {
        val blocks = blocksInMethod(
            """
            switch (x) {
                case 1: case 2:
                default:
                    a();
                    // remark after the group
                case Foo f when f.ok():
                    // inside
                    b();
                case 4:
            }
            """
        ).drop(1)
        assertEquals(listOf("case 1, 2, default: ...", "remark after the group"), blocks.map { it.summary })
        assertEquals(listOf(3..5, 6..9), blocks.spans())
    }

    fun testBrokenCodeNeverFails() {
        for (source in ParityFixtures.sources("java")) {
            val lines = Files.readString(source).lines()
            for (count in 1..lines.size) {
                for (text in listOf(lines.take(count).joinToString("\n"), lines.drop(count).joinToString("\n"))) {
                    val file = PsiFileFactory.getInstance(project).createFileFromText("Broken.java", JavaLanguage.INSTANCE, text)
                    val document = EditorFactory.getInstance().createDocument(text)
                    val blocks = JavaPsiBlockExtractor.extract(file, document)
                    assertTrue(blocks.all { it.startLine >= 0 && it.endLine in it.startLine + 1 until document.lineCount })
                    JavaExitPointFinder.find(file, document)
                }
            }
        }
    }
}
