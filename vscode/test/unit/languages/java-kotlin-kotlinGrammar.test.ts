import assert from 'node:assert/strict';
import { test } from 'node:test';
import { kotlin } from '../../../src/languages/kotlin.ts';
import { grammarTextOf } from '../../../src/languages/kotlin/grammarText.ts';
import { lexKotlin } from '../../../src/languages/kotlin/lexer.ts';
import { extractionContext, parseSource } from '../paritySupport.ts';
import { trimIndent } from '../textSupport.ts';

// The grammar only knows a part of Kotlin. The rest is rewritten first, which must not be noticeable.

function tokensOf(source: string): string[] {
    return lexKotlin(source).tokens.map((token) => token.text);
}

async function summariesOf(source: string): Promise<string[]> {
    const blocks = kotlin.extractBlocks(await parseSource(kotlin, 'a.kt', trimIndent(source)), extractionContext(kotlin, 'a.kt'));
    return blocks.map((block) => `${block.startLine}-${block.endLine} ${block.header ?? block.summary}`);
}

/** Checks the blocks within a function that starts on line 0. */
async function assertStatements(body: string, ...expected: readonly string[]): Promise<void> {
    assert.deepEqual((await summariesOf(`fun f() {\n${trimIndent(body)}\n}`)).slice(1), expected);
}

test('kotlin: strings and their templates are told apart', () => {
    assert.deepEqual(tokensOf('"a ${b("}")} \\" $c" + d'), ['"', 'a $', '{', 'b', '(', '"', '}"', ')', '}', ' \\" $c"', '+', 'd']);
    assert.deepEqual(tokensOf('"""a "b" \\""" c'), ['"""', 'a "b" \\"""', 'c']);
    assert.deepEqual(tokensOf('"""a"""" b'), ['"""', 'a""""', 'b']);
    assert.deepEqual(tokensOf("'\"' '\\'' a"), ["'\"'", "'\\''", 'a']);
    assert.deepEqual(tokensOf('$$"a ${b} $${c}"'), ['$$"', 'a ${b} $$', '{', 'c', '}', '"']);
});

test('kotlin: labels, annotations, and operators are told apart', () => {
    assert.deepEqual(tokensOf('return@a b ?: @C d?.e::f 1..<2'), ['return@', 'a', 'b', '?:', '@', 'C', 'd', '?.', 'e', '::', 'f', '1', '..<', '2']);
});

test('kotlin: comments may be nested', () => {
    const { tokens, comments } = lexKotlin('a /* b /* c */ d */ e // f\ng');
    assert.deepEqual(tokens.map((token) => token.text), ['a', 'e', 'g']);
    assert.deepEqual(comments, [
        { start: 2, end: 19 },
        { start: 22, end: 26 },
    ]);
});

test('kotlin: indentation tells which braces are missing or surplus', () => {
    const partnersOf = (source: string): (number | undefined)[] => {
        const { tokens } = lexKotlin(source);
        return tokens.filter((token) => token.text === '{').map((token) => tokens[token.partner ?? -1]?.start);
    };
    const unclosed = 'class A {\n  fun a() {\n    if (b) {\n  }\n}\n';
    assert.deepEqual(partnersOf(unclosed), [unclosed.indexOf('\n}') + 1, unclosed.indexOf('  }') + 2, undefined]);
    const surplus = 'class A {\n    }\n  fun a() {\n  }\n}\n';
    assert.deepEqual(partnersOf(surplus), [surplus.indexOf('\n}') + 1, surplus.lastIndexOf('  }') + 2]);
    assert.equal(lexKotlin('class A {\n  fun a() {').text, 'class A {\n  fun a() {\n}\n}');
});

test('kotlin: rewriting keeps all offsets', () => {
    const source = 'class A\n@Inject constructor(val `a b`: List<Int>) : B by b { // c\n  init { println($$"$x $${y}") }\n}\n';
    const { text } = grammarTextOf(source);
    assert.equal(text.length, source.length);
    assert.equal(text.indexOf('init'), source.indexOf('init'));
});

test('kotlin: soft keywords are ordinary names', () =>
    assertStatements(
        `
        data.value.let { open ->
            inner = open(value)
        }
        set(internal, get(suspend = true)) {
            by.where()
        }
        val sealed = run {
            asList()
        }
        importAll {
            in_1.elseBranch()
        }
        `,
        '1-3 data.value.let { ... }',
        '4-6 set(internal, get(suspend = true)) { ... }',
        '7-9 run { ... }',
        '10-12 importAll { ... }',
    ));

test('kotlin: type arguments are no comparisons', () =>
    assertStatements(
        `
        select<Unit> {
            a()
        }
        val b = listOf<Map<String, Int?>>(1).map {
            it
        }
        if (a < b && c > d) {
            e()
        }
        `,
        '1-3 select<Unit> { ... }',
        '4-6 listOf<Map<String, Int?>>(1).map { ... }',
        '7-9 if (a < b && c > d)',
    ));

test('kotlin: guards of when', () =>
    assertStatements(
        `
        when (shape) {
            is Circle if shape.radius > 0 && !shape.isHidden -> {
                a()
            }
            else if isDefault -> {
                b()
            }
            !in known -> {
                c()
            }
        }
        `,
        '1-11 when (shape)',
        '2-4 is Circle if shape.radius > 0 && !shape. -> ...',
        '5-7 else if isDefault -> ...',
        '8-10 !in known -> ...',
    ));

test('kotlin: context parameters belong to the header', async () => {
    assert.deepEqual(
        await summariesOf(`
            context(logger: Logger, _: Tracer)
            @Audited("x")
            private fun save(
                action: context(Scope) () -> Unit,
            ) {
            }
        `),
        ['0-5 context(logger: Logger, _: Tracer) private fun save(action: context(Scope) () -> Unit)'],
    );
});

test('kotlin: destructuring by position and by name', () =>
    assertStatements(
        `
        val [a, b] = pair
        (val c, val d = first) = pair
        for ([key, value] in map) {
            use(key)
        }
        map.forEach { [key, value] ->
            use(value)
        }
        `,
        '3-5 for ([key, value] in map)',
        '6-8 map.forEach { ... }',
    ));

test('kotlin: lines that do not continue the one before', () =>
    assertStatements(
        `
        val a = b
        (c as? D)?.let {
            e()
        }
        try {
            f()
        }
        // On a line of its own
        catch (g: H) {
        }
        catch (i: J) {
        }
        `,
        '2-4 (c as? D)?.let { ... }',
        '5-12 try / catch',
        '8-10 On a line of its own',
        '11-12 catch (i: J)',
    ));

test('kotlin: members on a single line', async () => {
    assert.deepEqual(
        await summariesOf(`
            val task = object : Task { override fun run() { go() } }.apply {
                start()
            }
            class A {
                val b = object : B { override fun c() { d() }}
                var e = 1; private set
            }
        `),
        ['0-2 object : Task { override fun run() { go….apply { ... }', '3-6 class A'],
    );
});

test('kotlin: a statement being typed leaves the others alone', async () => {
    for (const unfinished of ['foo.', 'val x = ', 'if (', 'if (a) {', '"abc', 'return', 'foo(1, ', 'fun ', '@', 'when (x) {', 'a ?: ', 'for (', '}', 'class', 'val = )']) {
        const summaries = await summariesOf(`
            class Service {
                fun first() {
                    items.forEach {
                        use(it)
                    }
                    ${unfinished}
                }

                /** Runs last. */
                fun last(name: String) {
                    while (true) {
                        next()
                    }
                }
            }
        `);
        for (const expected of ['0-14 class Service', '1-6 fun first()', '2-4 items.forEach { ... }', '8-13 fun last(name: String)', '10-12 while (true)']) {
            assert.ok(summaries.includes(expected), `${expected} next to ${unfinished}: ${summaries.join(', ')}`);
        }
    }
});

test('kotlin: a file ending with an annotation is parsed', async () => {
    // The scanner of the grammar loops forever on these unless a line break is added
    for (const source of ['val x = 1\n@X', 'class A {\nval x = 1\n@X(1)}', '@', '']) {
        await assert.doesNotReject(async () => kotlin.extractBlocks(await parseSource(kotlin, 'a.kt', source)));
    }
});
