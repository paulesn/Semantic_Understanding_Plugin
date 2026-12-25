import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import { JVM_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { kotlin } from '../../../src/languages/kotlin.ts';
import { extractionContext, parseSource } from '../paritySupport.ts';
import { trimIndent } from '../textSupport.ts';

async function extract(source: string, fileName = 'a.kt'): Promise<SemanticBlock[]> {
    return kotlin.extractBlocks(await parseSource(kotlin, fileName, trimIndent(source)), extractionContext(kotlin, fileName));
}

function describe(block: SemanticBlock): string {
    return `${block.startLine}-${block.endLine} ${block.kind} ${block.summary}`;
}

async function assertBlocks(source: string, ...expected: readonly string[]): Promise<void> {
    assert.deepEqual((await extract(source)).map(describe), expected);
}

test('kotlin: language metadata', () => {
    assert.equal(kotlin.id, 'kotlin');
    assert.equal(kotlin.displayName, 'Kotlin');
    assert.deepEqual(kotlin.fileExtensions, ['kt', 'kts']);
    assert.equal(kotlin.commentSyntax, JVM_STYLE);
});

test('kotlin: an else-if chain belongs to the outermost if', () =>
    assertBlocks(
        `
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
        `,
        '0-12 FUNCTION fun f(...)',
        '1-11 CONTROL_FLOW if (a == 1)',
        '8-10 CONTROL_FLOW if (a == 4)',
    ));

test('kotlin: a call and its lambda share one block', () =>
    assertBlocks(
        `
        fun f() {
            scope.launch { items.collect {
                show(it)
            } }
            foo(1, {
                bar()
            })
        }
        `,
        '0-7 FUNCTION fun f(...)',
        '1-3 ASYNC scope.launch { ... }',
        '4-6 CLOSURE { ... }',
    ));

test('kotlin: an expression body is part of the function', async () => {
    const blocks = await extract(`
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
    `);
    assert.deepEqual(blocks.map(describe), [
        '0-4 FUNCTION fun load(...)',
        '6-8 FUNCTION fun read(...)',
        '10-13 FUNCTION fun later(...)',
        '11-13 ASYNC scope.async { ... }',
    ]);
    assert.equal(blocks[0]?.header, 'suspend fun load(id: String): User');
    assert.deepEqual(blocks[0]?.badges, ['dispatchers.io']);
    assert.deepEqual(blocks[1]?.details, ['Manages: open(path)']);
});

test('kotlin: blocks chained on one line do not share it', () =>
    assertBlocks(
        `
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
        `,
        '0-13 FUNCTION fun f(...)',
        '1-7 ERROR try / catch / finally',
        '3-4 ERROR catch (e: A)',
        '5-7 ERROR finally',
        '8-12 ERROR runCatching { ... }.recover { ... }.onFailure { ... }',
        '8-9 ERROR runCatching { ... }',
        '10-12 CLOSURE recover { ... }',
    ));

test('kotlin: a comment inside of the body describes blocks without a line of their own', async () => {
    const [, tryBlock, offline, report] = await extract(`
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
    `);
    assert.equal(tryBlock?.summary, 'Outer');
    assert.equal(tryBlock?.insertionLine, undefined);

    assert.equal(offline?.summary, 'Offline mode');
    assert.equal(offline?.description, 'is fine.');
    assert.deepEqual(offline?.docLines, { start: 5, end: 6 });

    assert.equal(report?.hasExplicitDescription, false);
    assert.equal(report?.summary, 'catch (e: Exception)');
    assert.equal(report?.insertionLine, 8);
    assert.equal(report?.insertionIndent, '        ');
});

test('kotlin: a comment above describes only the outermost block of a line', async () => {
    const blocks = (await extract(`
        fun f() {
            // Notify or complain
            user?.let {
                greet(it)
            } ?: run {
                complain()
            }
        }
    `)).slice(1);
    assert.deepEqual(blocks.map(describe), [
        '1-6 CONTROL_FLOW Notify or complain',
        '2-3 CONTROL_FLOW user?.let { ... }',
        '4-6 CONTROL_FLOW run { ... }',
    ]);
    assert.equal(blocks[1]?.insertionLine, 3);
});

test('kotlin: a declaration starts behind foreign comments', async () => {
    const blocks = await extract(`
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
    `);
    assert.deepEqual(blocks.map(describe), ['1-3 FUNCTION fun greet(...)', '6-12 FUNCTION Documented despite the blank line.']);
    assert.equal(blocks[1]?.header, 'internal fun old()');
    assert.deepEqual(blocks[1]?.badges, ['@Deprecated', '@JvmStatic', '@Throws']);
    assert.deepEqual(blocks[1]?.rawAnnotations, ['@Deprecated("old")', '@JvmStatic', '@Throws(IOException::class)']);
    assert.equal(blocks[1]?.annotationTargetLine, 8);
});

test('kotlin: KDoc without prose is kept when a description is added', async () => {
    const [block] = await extract(`
        /** @param id the user id */
        fun load(id: String) {
            println(id)
        }
    `);
    assert.equal(block?.hasExplicitDescription, false);
    assert.deepEqual(block?.details, ['Parameter id: the user id']);
    assert.equal(block?.commentTemplate, 'LINE_COMMENT');
    assert.equal(block?.annotationTargetLine, 1);
});

test('kotlin: KDoc between annotations and declaration', async () => {
    const [block] = await extract(`
        @Internal
        /** Explained late. */
        fun load() {
        }
    `);
    assert.equal(block?.summary, 'Explained late.');
    assert.equal(block?.startLine, 0);
    assert.deepEqual(block?.docLines, { start: 1, end: 1 });
});

test('kotlin: one-liners are not folded for their annotations or documentation', () =>
    assertBlocks(`
        /** Whether the user may vote. */
        @JvmStatic
        fun isAdult(age: Int) = age >= 18

        @Serializable
        class Marker

        abstract fun load(
            id: String,
        ): User
    `));

test('kotlin: headers keep the details of parameters and drop bodies', async () => {
    const blocks = await extract(`
        @Test fun \`returns null when empty\`() {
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
            companion object Factory : Creator {
            }
        }
    `);
    assert.deepEqual(blocks.map((block) => block.header), [
        'fun `returns null when empty`()',
        'fun <T : Any> List<T>.each(onItem: (T) -> Unit = {}, @Named("x") tag: String = "( a )"): Int where T : Comparable<T>',
        'private abstract class Base<T> @Inject constructor(val value: T) : Parent(value), Closeable by value',
        'companion object Factory : Creator',
    ]);
});

test('kotlin: delegates and accessors', async () => {
    const blocks = (await extract(`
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
    `)).slice(1);
    assert.deepEqual(blocks.map(describe), [
        '1-4 FUNCTION db by lazy { ... }',
        '8-11 FUNCTION wide get()',
        '14-17 FUNCTION twice set(value)',
        '18-22 FUNCTION fun f(...)',
        '19-21 FUNCTION local by remember { ... }',
    ]);
    assert.equal(blocks[1]?.header, 'val wide get()');
    assert.deepEqual(blocks[1]?.badges, ['@Composable']);
    assert.equal(blocks[2]?.header, 'inline var twice: Int set(value)');
    assert.deepEqual(blocks[2]?.badges, ['@Synchronized']);
    assert.deepEqual(
        blocks.map((block) => block.commentTemplate),
        ['BLOCK_DOC_LINE', 'BLOCK_DOC_LINE', 'LINE_COMMENT', 'BLOCK_DOC_LINE', 'LINE_COMMENT'],
    );
});

test('kotlin: keywords of types and entries of enums', async () => {
    const blocks = await extract(`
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
    `);
    assert.deepEqual(blocks.map(describe), [
        '0-4 TYPE sealed class Shape',
        '1-3 TYPE class Node',
        '5-10 TYPE enum class Op',
        '6-8 TYPE ADD { ... }',
        '11-13 CLOSURE object { ... }',
    ]);
    assert.equal(blocks[1]?.header, 'inner class Node(val x: Int)');
});

test('kotlin: whether a call belongs to a DSL depends on its position', async () => {
    const source = `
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
            @Suppress("x")
            annotated {
                work()
            }
        }
    `;
    const calls = (await extract(source)).filter((block) => block.header === undefined);
    assert.deepEqual(calls.map((block) => `${block.kind} ${block.summary}`), [
        'DSL get("/") { ... }',
        'CLOSURE button.setOnClickListener { ... }',
        'CLOSURE transaction { ... }',
        'CLOSURE button.onDrag { ... }',
        'DSL single { ... }',
        'CLOSURE register("x") { ... }',
        'CLOSURE annotated { ... }',
    ]);

    // In a script, calls on a receiver such as `tasks.named("x") { ... }` configure it
    const inScript = new Map((await extract(source, 'settings.gradle.kts')).map((block) => [block.summary, block.kind]));
    assert.equal(inScript.get('button.onDrag { ... }'), 'DSL');
    assert.equal(inScript.get('button.setOnClickListener { ... }'), 'CLOSURE');
});

test('kotlin: pipelines need two operators and three lines', () =>
    assertBlocks(
        `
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
        `,
        '0-14 FUNCTION fun f(...)',
        '7-9 TRANSFORM items!!.filterNotNull().sorted()',
        '11-13 CLOSURE map { ... }',
    ));

test('kotlin: badges for scopes and dispatchers', async () => {
    const blocks = (await extract(`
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
    `)).slice(1);
    assert.deepEqual(blocks.map(({ kind, badges }) => [kind, badges]), [
        ['ASYNC', ['lifecycleScope', 'Dispatchers.IO']],
        ['ASYNC', ['scope', 'mainDispatcher']],
        ['ASYNC', []],
        ['ASYNC', ['Dispatchers.Main']],
        ['CONTROL_FLOW', []],
    ]);
});

test('kotlin: long receivers and arguments are shortened', () =>
    assertBlocks(
        `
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
        `,
        '0-10 FUNCTION fun f(...)',
        '1-3 CONTROL_FLOW configuration.networking.connectionPool…?.let { ... }',
        '4-6 CONTROL_FLOW map[key].also { ... }',
        '7-9 CLOSURE retry(...) { ... }',
    ));

test('kotlin: loops and branches without braces', () =>
    assertBlocks(
        `
        fun f() {
            for (item in items)
                if (item.isValid)
                    for (part in item)
                        show(part)
                else while (item.isBusy)
                    wait()
            do {
                next()
            } while (hasNext())
        }
        `,
        '0-10 FUNCTION fun f(...)',
        '1-6 LOOP for (item in items)',
        '2-6 CONTROL_FLOW if (item.isValid)',
        '3-4 LOOP for (part in item)',
        '5-6 LOOP while (item.isBusy)',
        '7-9 LOOP do ... while (hasNext())',
    ));
