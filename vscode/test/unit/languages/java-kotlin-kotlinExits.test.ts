import assert from 'node:assert/strict';
import { test } from 'node:test';
import { kotlin } from '../../../src/languages/kotlin.ts';
import { parseSource } from '../paritySupport.ts';
import { trimIndent } from '../textSupport.ts';

async function assertExits(source: string, ...expected: readonly string[]): Promise<void> {
    const exits = kotlin.findExitPoints(await parseSource(kotlin, 'a.kt', trimIndent(source)));
    assert.deepEqual(exits.map(({ line, kind, label }) => `${line} ${kind} ${label}`), expected);
}

test('kotlin: an Elvis exit is one point at the operator', () =>
    assertExits(
        `
        fun find(id: String): User? {
            val user = repository.find(id)
                ?: return null
            val name = user.name ?:
                throw IllegalStateException("no name")
            return user.takeIf { it.isActive } ?: fallback
        }
        `,
        '2 RETURN ?: return null',
        '3 THROW ?: throw IllegalStateException("no name")',
        '5 RETURN return user.takeIf { it.isActive } ?: fallback',
    ));

test('kotlin: nested exits are reported separately', () =>
    assertExits(
        `
        fun load() {
            return cache ?: throw MissingException()
        }
        suspend fun loadLater() = request ?: return deferred.await()
        `,
        '1 RETURN return cache ?: throw MissingException()',
        '1 THROW ?: throw MissingException()',
        '3 RETURN ?: return deferred.await()',
        '3 AWAIT deferred.await()',
    ));

test('kotlin: labeled jumps', () =>
    assertExits(
        `
        fun jumps() {
            outer@ while (true) {
                items.forEach inner@{ if (it > 1) return@inner }
                if (a) break@outer else continue@outer
            }
        }
        `,
        '2 RETURN return@inner',
        '3 BREAK break@outer',
        '3 CONTINUE continue@outer',
    ));

test('kotlin: only calls that always throw are exits', () =>
    assertExits(
        `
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
        `,
        '6 THROW error("always throws")',
        '7 THROW TODO()',
        '8 THROW ?: TODO("later")',
    ));

test('kotlin: suspending calls need their idiomatic shape', () =>
    assertExits(
        `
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
            if (!deferred.await()) work()
        }
        `,
        '4 AWAIT delay(5)',
        '6 AWAIT awaitAll(a, b)',
        '9 AWAIT awaitAll()',
        '10 AWAIT deferred.await()',
    ));

test('kotlin: values are yielded only inside of generator lambdas', () =>
    assertExits(
        `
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
        `,
        '1 YIELD yield(it)',
        '2 YIELD yieldAll(rest)',
        '5 YIELD send(1)',
        '10 YIELD emitAll(other)',
    ));

test('kotlin: finally is marked, and text is not', () =>
    assertExits(
        `
        fun close() {
            // return early
            try {
                print("return \${value ?: return}")
            }
            finally {
                release() /* throw */
            }
        }
        `,
        '3 RETURN ?: return',
        '5 FINALLY finally',
    ));

test('kotlin: offsets point at the keyword', async () => {
    const source = 'fun a(b: Int?): Int = b ?: return 1';
    const exits = kotlin.findExitPoints(await parseSource(kotlin, 'a.kt', source));
    assert.deepEqual(exits.map((exit) => exit.offset), [source.indexOf('?:')]);
});
