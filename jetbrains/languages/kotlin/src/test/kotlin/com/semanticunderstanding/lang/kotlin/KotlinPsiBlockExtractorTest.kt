package com.semanticunderstanding.lang.kotlin

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind

/** Structural corner cases that the golden files do not cover. */
class KotlinPsiBlockExtractorTest : BasePlatformTestCase() {

    fun testElseIfChainBelongsToTheOutermostIf() {
        assertBlocks(
            """
            fun f(a: Int) {
                if (a == 1) {
                    one()
                } else if (a == 2) {
                    two()
                } else if (a == 3)
                    three()
                else {
                    if (a == 4) {
                        four()
                    }
                }
            }
            """,
            "0-12 FUNCTION fun f(...)",
            "1-11 CONTROL_FLOW if (a == 1)",
            "8-10 CONTROL_FLOW if (a == 4)",
        )
    }

    fun testCallAndLambdaShareOneBlock() {
        assertBlocks(
            """
            fun f() {
                scope.launch { items.collect {
                    show(it)
                } }
                foo(1, {
                    bar()
                })
            }
            """,
            "0-7 FUNCTION fun f(...)",
            "1-3 ASYNC scope.launch { ... }",
            "4-6 CLOSURE { ... }",
        )
    }

    fun testExpressionBodyIsPartOfTheFunction() {
        val blocks = extract(
            """
            suspend fun load(
                id: String,
            ): User = withContext(dispatchers.io) {
                api.load(id)
            }

            fun read(path: String) = open(path).use {
                it.read()
            }

            fun later() =
                scope.async {
                    1
                }
            """,
        )
        assertEquals(
            listOf("0-4 FUNCTION fun load(...)", "6-8 FUNCTION fun read(...)", "10-13 FUNCTION fun later(...)", "11-13 ASYNC scope.async { ... }"),
            blocks.map(::describe),
        )
        assertEquals("suspend fun load(id: String): User", blocks[0].header)
        assertEquals(listOf("dispatchers.io"), blocks[0].badges)
        assertEquals(listOf("Manages: open(path)"), blocks[1].details)
    }

    fun testBlocksChainedOnOneLineDoNotShareIt() {
        assertBlocks(
            """
            fun f() {
                try {
                    a()
                } catch (e: A) {
                    b()
                } finally {
                    c()
                }
                runCatching {
                    a()
                }.recover {
                    b()
                }.onFailure { log(it) }
            }
            """,
            "0-13 FUNCTION fun f(...)",
            "1-7 ERROR try / catch / finally",
            "3-4 ERROR catch (e: A)",
            "5-7 ERROR finally",
            "8-12 ERROR runCatching { ... }.recover { ... }.onFailure { ... }",
            "8-9 ERROR runCatching { ... }",
            "10-12 CLOSURE recover { ... }",
        )
    }

    fun testCommentInsideTheBodyDescribesBlocksWithoutALineOfTheirOwn() {
        val blocks = extract(
            """
            fun f() {
                // Outer
                try {
                    // not the description of the catch
                } catch (e: IOException) {
                    // Offline mode
                    // is fine.
                } catch (e: Exception) {
                    // @step: Report
                    report(e)
                    // @end
                }
            }
            """,
        )
        val (tryBlock, offline, report) = blocks.drop(1)
        assertEquals("Outer", tryBlock.summary)
        assertNull(tryBlock.insertionLine)

        assertEquals("Offline mode", offline.summary)
        assertEquals("is fine.", offline.description)
        assertEquals(5..6, offline.docLineRange)

        assertFalse(report.hasExplicitDescription)
        assertEquals("catch (e: Exception)", report.summary)
        assertEquals(8, report.insertionLine)
        assertEquals("        ", report.insertionIndent)
    }

    fun testCommentAboveDescribesOnlyTheOutermostBlockOfALine() {
        val blocks = extract(
            """
            fun f() {
                // Notify or complain
                user?.let {
                    greet(it)
                } ?: run {
                    complain()
                }
            }
            """,
        )
        assertEquals(
            listOf("1-6 CONTROL_FLOW Notify or complain", "2-3 CONTROL_FLOW user?.let { ... }", "4-6 CONTROL_FLOW run { ... }"),
            blocks.drop(1).map(::describe),
        )
        assertEquals(3, blocks[2].insertionLine)
    }

    fun testDeclarationStartsBehindForeignComments() {
        val blocks = extract(
            """
            // @step: Greeting
            fun greet() {
                println("hi")
            }
            // @end

            /** Documented despite the blank line. */

            @Deprecated("old")
            @[JvmStatic Throws(IOException::class)]
            internal fun old() {
                println("old")
            } // trailing
            """,
        )
        assertEquals(listOf("1-3 FUNCTION fun greet(...)", "6-12 FUNCTION Documented despite the blank line."), blocks.map(::describe))
        assertEquals("internal fun old()", blocks[1].header)
        assertEquals(listOf("@Deprecated", "@JvmStatic", "@Throws"), blocks[1].badges)
        assertEquals(listOf("@Deprecated(\"old\")", "@JvmStatic", "@Throws(IOException::class)"), blocks[1].rawAnnotations)
        assertEquals(8, blocks[1].annotationTargetLine)
    }

    fun testKDocWithoutProseIsKeptWhenADescriptionIsAdded() {
        val block = extract(
            """
            /** @param id the user id */
            fun load(id: String) {
                println(id)
            }
            """,
        ).single()
        assertFalse(block.hasExplicitDescription)
        assertEquals(listOf("Parameter id: the user id"), block.details)
        assertEquals(CommentTemplate.LINE_COMMENT, block.commentTemplate)
        assertEquals(1, block.annotationTargetLine)
    }

    fun testOneLinersAreNotFoldedForTheirAnnotationsOrDocumentation() {
        assertBlocks(
            """
            /** Whether the user may vote. */
            @JvmStatic
            fun isAdult(age: Int) = age >= 18

            @Serializable
            class Marker

            abstract fun load(
                id: String,
            ): User
            """,
        )
    }

    fun testHeadersKeepParameterDetailsAndDropBodies() {
        val headers = extract(
            """
            @Test fun `returns null when empty`() {
                run()
            }
            fun <T : Any> List<T>.each(
                onItem: (T) -> Unit = {}, // called per item
                @Named("x") tag: String = "( a )",
            ): Int where T : Comparable<T> {
                return 1
            }
            private abstract class Base<T> @Inject constructor(
                val value: T,
            ) : Parent(value), Closeable by value {
            }
            companion object Factory : Creator {
            }
            """,
        ).map { it.header }
        assertEquals(
            listOf(
                "fun `returns null when empty`()",
                "fun <T : Any> List<T>.each(onItem: (T) -> Unit = {}, @Named(\"x\") tag: String = \"( a )\"): Int where T : Comparable<T>",
                "private abstract class Base<T> @Inject constructor(val value: T) : Parent(value), Closeable by value",
                "companion object Factory : Creator",
            ),
            headers,
        )
    }

    fun testDelegatesAndAccessors() {
        val blocks = extract(
            """
            class A {
                val db: Database
                    by lazy {
                        open()
                    }
                val shared by single
                var size = 0
                    private set
                val wide
                    @Composable get() = compute(
                        1,
                    )
                inline var twice: Int
                    get() = size * 2
                    @Synchronized
                    set(value) {
                        size = value / 2
                    }
                fun f() {
                    val local by remember {
                        1
                    }
                }
            }
            """,
        ).drop(1)
        assertEquals(
            listOf(
                "1-4 FUNCTION db by lazy { ... }",
                "8-11 FUNCTION wide get()",
                "14-17 FUNCTION twice set(value)",
                "18-22 FUNCTION fun f(...)",
                "19-21 FUNCTION local by remember { ... }",
            ),
            blocks.map(::describe),
        )
        assertEquals("val wide get()", blocks[1].header)
        assertEquals(listOf("@Composable"), blocks[1].badges)
        assertEquals("inline var twice: Int set(value)", blocks[2].header)
        assertEquals(listOf("@Synchronized"), blocks[2].badges)
        assertEquals(
            listOf(CommentTemplate.BLOCK_DOC_LINE, CommentTemplate.BLOCK_DOC_LINE, CommentTemplate.LINE_COMMENT),
            blocks.take(3).map { it.commentTemplate },
        )
        assertEquals(CommentTemplate.LINE_COMMENT, blocks[4].commentTemplate)
    }

    fun testTypeKeywordsAndEnumEntries() {
        val blocks = extract(
            """
            sealed class Shape {
                inner class Node(
                    val x: Int,
                )
            }
            enum class Op {
                ADD {
                    override fun run() = 1
                }
                ;
            }
            val x = object {
                val y = 1
            }
            """,
        )
        assertEquals(
            listOf(
                "0-4 TYPE sealed class Shape",
                "1-3 TYPE class Node",
                "5-10 TYPE enum class Op",
                "6-8 TYPE ADD { ... }",
                "11-13 CLOSURE object { ... }",
            ),
            blocks.map(::describe),
        )
        assertEquals("inner class Node(val x: Int)", blocks[1].header)
    }

    fun testDslCallsDependOnPosition() {
        val source = """
            fun Route.users() {
                get("/") {
                    respond()
                }
            }
            fun setUp() {
                button.setOnClickListener {
                    go()
                }
                transaction {
                    save()
                    button.onDrag { event ->
                        move(event)
                    }
                    single {
                        Service()
                    }
                }
                val job = register("x") {
                    work()
                }
            }
        """
        val callKinds = listOf(
            "get(\"/\") { ... }" to SemanticBlockKind.DSL,
            "button.setOnClickListener { ... }" to SemanticBlockKind.CLOSURE,
            "transaction { ... }" to SemanticBlockKind.CLOSURE,
            "button.onDrag { ... }" to SemanticBlockKind.CLOSURE,
            "single { ... }" to SemanticBlockKind.DSL,
            "register(\"x\") { ... }" to SemanticBlockKind.CLOSURE,
        )
        assertEquals(callKinds, extract(source).filter { it.header == null }.map { it.summary to it.kind })

        // In a script, calls on a receiver such as `tasks.named("x") { ... }` configure it.
        val inScript = extract(source, "settings.gradle.kts").filter { it.header == null }.associate { it.summary to it.kind }
        assertEquals(SemanticBlockKind.DSL, inScript["button.onDrag { ... }"])
        assertEquals(SemanticBlockKind.CLOSURE, inScript["button.setOnClickListener { ... }"])
    }

    fun testPipelineThresholds() {
        assertBlocks(
            """
            fun f() {
                val a = items.filter { it > 1 }
                    .map { it * 2 }
                val b = Request.Builder()
                    .url("x")
                    .header("a", "b")
                    .build()
                val c = items!!
                    .filterNotNull()
                    .sorted()
                val d = items
                    .map {
                        it + 1
                    }
            }
            """,
            "0-14 FUNCTION fun f(...)",
            "7-9 TRANSFORM items!!.filterNotNull().sorted()",
            "11-13 CLOSURE map { ... }",
        )
    }

    fun testScopeAndDispatcherBadges() {
        val badges = extract(
            """
            fun f() {
                viewLifecycleOwner.lifecycleScope.launch(CoroutineName("x") + Dispatchers.IO) {
                    a()
                }
                this.scope.async(context = mainDispatcher) {
                    a()
                }
                withContext(NonCancellable) {
                    a()
                }
                withContext((Dispatchers.Main.immediate)) {
                    a()
                }
                binding.root.run {
                    a()
                }
            }
            """,
        ).drop(1).map { it.kind to it.badges }
        assertEquals(
            listOf(
                SemanticBlockKind.ASYNC to listOf("lifecycleScope", "Dispatchers.IO"),
                SemanticBlockKind.ASYNC to listOf("scope", "mainDispatcher"),
                SemanticBlockKind.ASYNC to emptyList(),
                SemanticBlockKind.ASYNC to listOf("Dispatchers.Main"),
                SemanticBlockKind.CONTROL_FLOW to emptyList(),
            ),
            badges,
        )
    }

    fun testLongReceiversAndArgumentsAreShortened() {
        assertBlocks(
            """
            fun f() {
                configuration.networking.connectionPool.settings?.let {
                    a()
                }
                map[key].also {
                    a()
                }
                retry(times = 3, delay = 500, factor = 2) {
                    a()
                }
            }
            """,
            "0-10 FUNCTION fun f(...)",
            "1-3 CONTROL_FLOW configuration.networking.connectionPool…?.let { ... }",
            "4-6 CONTROL_FLOW map[key].also { ... }",
            "7-9 CLOSURE retry(...) { ... }",
        )
    }

    fun testIncompleteCodeIsTolerated() {
        for (source in listOf(
            "", "fun", "fun (\n) {\n}", "class {\n", "val x by\n\n", "val x\n  get() {\n", "x.\n  y {\n", "when {\n ->\n}",
            "if (\n) {\n}", "for (\n) {\n}", "try {\n} catch\n", "foo?.\n?: run {\n}\n", "enum class E {\n A(\n) {\n", "``.launch {\n\n}",
            "@\nfun f() {\n}", "/** \n@param\n*/\nfun f() {\n}", "init {\n}", "return ?:\n", "typealias\n",
        )) {
            extract(source)
            KotlinExitPointFinder.find(myFixture.file, myFixture.editor.document)
        }
    }

    private fun assertBlocks(source: String, vararg expected: String) {
        assertEquals(expected.joinToString("\n"), extract(source).joinToString("\n", transform = ::describe))
    }

    private fun describe(block: SemanticBlock): String =
        "${block.startLine}-${block.endLine} ${block.kind} ${block.summary}"

    private fun extract(source: String, fileName: String = "a.kt"): List<SemanticBlock> {
        val file = myFixture.configureByText(fileName, source.trimIndent())
        return KotlinPsiBlockExtractor.extract(file, myFixture.editor.document)
    }
}
