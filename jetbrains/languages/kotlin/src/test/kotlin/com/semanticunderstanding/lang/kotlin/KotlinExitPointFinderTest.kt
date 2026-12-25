package com.semanticunderstanding.lang.kotlin

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** Exit and suspension points that the golden files do not cover. */
class KotlinExitPointFinderTest : BasePlatformTestCase() {

    fun testElvisExitIsOnePointAtTheOperator() {
        assertExits(
            """
            fun find(id: String): User? {
                val user = repository.find(id)
                    ?: return null
                val name = user.name ?:
                    throw IllegalStateException("no name")
                return user.takeIf { it.isActive } ?: fallback
            }
            """,
            "2 RETURN ?: return null",
            "3 THROW ?: throw IllegalStateException(\"no name\")",
            "5 RETURN return user.takeIf { it.isActive } ?: fallback",
        )
    }

    fun testNestedExitsAreReportedSeparately() {
        assertExits(
            """
            fun load() {
                return cache ?: throw MissingException()
            }
            suspend fun loadLater() = request ?: return deferred.await()
            """,
            "1 RETURN return cache ?: throw MissingException()",
            "1 THROW ?: throw MissingException()",
            "3 RETURN ?: return deferred.await()",
            "3 AWAIT deferred.await()",
        )
    }

    fun testLabeledJumps() {
        assertExits(
            """
            fun jumps() {
                outer@ while (true) {
                    items.forEach inner@{ if (it > 1) return@inner }
                    if (a) break@outer else continue@outer
                }
            }
            """,
            "2 RETURN return@inner",
            "3 BREAK break@outer",
            "3 CONTINUE continue@outer",
        )
    }

    fun testOnlyCallsThatAlwaysThrowAreExits() {
        assertExits(
            """
            fun validate(value: Int) {
                require(value > 0) { "negative" }
                check(value < 9)
                logger.error("logged only")
                logger.error { "logged only" }
                error("logged", cause)
                if (value == 1) error("always throws")
                if (value == 2) TODO()
                val x = value ?: TODO("later")
            }
            """,
            "6 THROW error(\"always throws\")",
            "7 THROW TODO()",
            "8 THROW ?: TODO(\"later\")",
        )
    }

    fun testSuspensionCallsNeedTheirIdiomaticShape() {
        assertExits(
            """
            suspend fun work() {
                await()
                job.join()
                timer.delay(5)
                delay(5)
                awaitAll()
                awaitAll(a, b)
                jobs
                    .map { it }
                    .awaitAll()
            }
            """,
            "4 AWAIT delay(5)",
            "6 AWAIT awaitAll(a, b)",
            "9 AWAIT awaitAll()",
        )
    }

    fun testValuesAreYieldedOnlyInsideGeneratorLambdas() {
        assertExits(
            """
            val numbers = sequence {
                items.forEach { yield(it) }
                yieldAll(rest)
            }
            val updates = channelFlow {
                launch { send(1) }
                channel.send(2)
                fun helper() { send(3) }
                val listener = object : Listener { override fun on() { send(4) } }
            }
            val state = flow { emitAll(other) }
            suspend fun plain() {
                yield()
                emit(1)
                sharedFlow.emit(2)
            }
            """,
            "1 YIELD yield(it)",
            "2 YIELD yieldAll(rest)",
            "5 YIELD send(1)",
            "10 YIELD emitAll(other)",
        )
    }

    fun testFinallyIsMarkedAndTextIsNot() {
        assertExits(
            """
            fun close() {
                // return early
                try {
                    print("return ${'$'}{value ?: return}")
                }
                finally {
                    release() /* throw */
                }
            }
            """,
            "3 RETURN ?: return",
            "5 FINALLY finally",
        )
    }

    fun testOffsetsPointAtTheKeyword() {
        val file = myFixture.configureByText("a.kt", "fun a(b: Int?): Int = b ?: return 1")
        val exit = KotlinExitPointFinder.find(file, myFixture.editor.document).single()
        assertEquals(file.text.indexOf("?:"), exit.offset)
    }

    private fun assertExits(source: String, vararg expected: String) {
        val file = myFixture.configureByText("a.kt", source.trimIndent())
        val actual = KotlinExitPointFinder.find(file, myFixture.editor.document)
            .map { "${it.line} ${it.kind} ${it.label}" }
        assertEquals(expected.joinToString("\n"), actual.joinToString("\n"))
    }
}
