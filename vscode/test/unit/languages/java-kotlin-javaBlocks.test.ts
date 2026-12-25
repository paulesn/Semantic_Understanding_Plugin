import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock, SemanticBlockKind } from '../../../src/core/blocks/models.ts';
import { JAVA_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { java } from '../../../src/languages/java.ts';
import { parseSource } from '../paritySupport.ts';
import { trimIndent } from '../textSupport.ts';

async function blocksOf(source: string): Promise<SemanticBlock[]> {
    return java.extractBlocks(await parseSource(java, 'Sample.java', trimIndent(source)));
}

/** Blocks within a method whose first line is line 2. */
async function blocksInMethod(body: string): Promise<SemanticBlock[]> {
    return (await blocksOf(`class A {\nvoid m() {\n${trimIndent(body)}\n}\n}`)).slice(2);
}

function spans(blocks: readonly SemanticBlock[]): string[] {
    return blocks.map((block) => `${block.startLine}..${block.endLine}`);
}

function summaries(blocks: readonly SemanticBlock[]): string[] {
    return blocks.map((block) => block.summary);
}

test('java: language metadata', () => {
    assert.equal(java.id, 'java');
    assert.equal(java.displayName, 'Java');
    assert.deepEqual(java.fileExtensions, ['java']);
    assert.equal(java.commentSyntax, JAVA_STYLE);
});

test('java: an annotation on the same line keeps the header, and comments of members are ignored', async () => {
    const [type, method] = await blocksOf(`
        @Service class A {
            /** Describes only the method. */
            @Override public void x() {
            }
        }
    `);
    assert.equal(type?.header, 'class A');
    assert.deepEqual(type?.badges, ['@Service']);
    assert.equal(type?.hasExplicitDescription, false);
    assert.equal(method?.header, 'public void x()');
    assert.deepEqual(method?.badges, ['@Override']);
    assert.equal(method?.summary, 'Describes only the method.');
});

test('java: a new Javadoc comment goes above all annotations', async () => {
    const method = (await blocksOf(`
        class A {
            @Transactional
            @Cacheable(
                "orders"
            )
            public void x() {
            }
        }
    `)).at(-1);
    assert.equal(method?.annotationTargetLine, 1);
    assert.equal(method?.startLine, 1);
    assert.equal(method?.commentTemplate, 'BLOCK_DOC_LINE');
    assert.deepEqual(method?.badges, ['@Transactional', '@Cacheable']);
    assert.equal(method?.rawAnnotations.at(-1), '@Cacheable( "orders" )');
});

test('java: comments around a declaration are not part of the code', async () => {
    const method = (await blocksOf(`
        class A {
            // Closes the door
            @Override
            void close() {
            } /* spans
                 lines */
        }
    `)).at(-1);
    assert.equal(method?.summary, 'Closes the door');
    assert.deepEqual([method?.startLine, method?.endLine], [1, 4]);
    assert.equal(method?.annotationTargetLine, 2);
});

test('java: a Javadoc comment with nothing but tags is never doubled', async () => {
    const method = (await blocksOf(`
        class A {
            /** @param x the x */
            @Deprecated
            void x(int x) {
            }
        }
    `)).at(-1);
    assert.equal(method?.hasExplicitDescription, false);
    assert.equal(method?.annotationTargetLine, 2);
    assert.equal(method?.commentTemplate, 'LINE_COMMENT');
});

test('java: Markdown documentation comments', async () => {
    const method = (await blocksOf('class A {\n/// Runs *fast*.\n/// @return nothing\n@Fast\nvoid x() {\n}\n}')).at(-1);
    assert.equal(method?.summary, 'Runs *fast*.');
    assert.equal(method?.description, '');
    assert.equal(method?.startLine, 1);
});

test('java: other comments may lie between Javadoc and declaration', async () => {
    const method = (await blocksOf(`
        class A {
            /** Closes the door. */

            // @formatter:off
            void close() {
            }
        }
    `)).at(-1);
    assert.equal(method?.summary, 'Closes the door.');
    assert.equal(method?.annotationTargetLine, 4);
});

test('java: the outermost block owns the comment above', async () => {
    const blocks = await blocksInMethod(`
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
    `);
    assert.deepEqual(summaries(blocks), ['Notify every listener', 'Load the order', 'x -> { ... }']);
    assert.deepEqual(spans(blocks), ['2..6', '7..11', '8..10']);
    assert.equal(blocks[1]?.insertionLine, undefined);
    assert.equal(blocks[2]?.insertionLine, 9);
    assert.equal(blocks[2]?.insertionIndent, '    ');
});

test('java: the description of a catch clause lies inside of it', async () => {
    const blocks = await blocksInMethod(`
        try {
            read();
            // belongs to the try body
        } catch (IOException e) {
            // Use the cached copy
            fallBack();
        } catch (RuntimeException e) {
        } finally {
        }
    `);
    assert.deepEqual(spans(blocks), ['2..10', '5..7', '9..10']);
    assert.deepEqual(summaries(blocks), ['try / catch / finally', 'Use the cached copy', 'finally']);
    assert.deepEqual(blocks[1]?.docLines, { start: 6, end: 6 });
    assert.equal(blocks[1]?.insertionLine, 6);
    assert.equal(blocks[2]?.docLines, undefined);
    assert.equal(blocks[2]?.insertionLine, 10);
    assert.equal(blocks[2]?.insertionIndent, '    ');
});

test('java: blocks never share a boundary line', async () => {
    const blocks = await blocksInMethod(`
        run(() -> {
            a();
        }, () -> {
            b();
        }, new Task() {
            int c;
        });
    `);
    assert.deepEqual(spans(blocks), ['2..3', '4..5', '6..8']);
});

test('java: chains need two calls and three lines', async () => {
    const blocks = await blocksInMethod(`
        single(a,
            b,
            c);
        twoLines.a()
            .b();
        a.b(1,
            2).c(
            3);
    `);
    assert.deepEqual(summaries(blocks), ['a.b().c()']);
});

test('java: kinds of chains', async () => {
    const kinds: readonly (readonly [string, SemanticBlockKind])[] = [
        ['orders.stream().map(f).toList()', 'TRANSFORM'],
        ['Comparator.comparing(f).thenComparing(g)', 'TRANSFORM'],
        ['load(id).thenCompose(f).whenComplete(g)', 'ASYNC'],
        ['Mono.just(1).map(f).filter(g)', 'ASYNC'],
        ['client.newBuilder().build().sendAsync(r)', 'ASYNC'],
        ['User.builder().name(n).build()', 'DSL'],
    ];
    for (const [chain, kind] of kinds) {
        assert.equal((await blocksInMethod(`var x = ${chain.replaceAll('.', '\n.')};`))[0]?.kind, kind, chain);
    }
});

test('java: labels of chains leave out arguments', async () => {
    const labels: readonly (readonly [string, string])[] = [
        ['Stream.<String>of(a, b)\n.map(x -> { return x; })\n.toList()', 'Stream.of().map().toList()'],
        ['new Foo<String>(1)\n.bar()\n.baz()', 'new Foo().bar().baz()'],
        ['"a b"\n.chars()\n.sum()', '"a b".chars().sum()'],
        ['(a + /* c */ b)\n.foo()\n.bar()', '(a + b).foo().bar()'],
        ['super\n.foo()\n.bar()', 'super.foo().bar()'],
        ['Outer.super\n.foo()\n.bar()', 'Outer.super.foo().bar()'],
        ['Outer.this\n.foo()\n.bar()', 'Outer.this.foo().bar()'],
        ['a.b\n.foo()\n.c.bar()', 'a.b.foo().c.bar()'],
        ['a()[0]\n.foo()\n.bar()', 'a()[0].foo().bar()'],
    ];
    for (const [chain, label] of labels) {
        assert.equal((await blocksInMethod(`var x = ${chain};`))[0]?.summary, label);
    }
});

test('java: a labeled statement replaces its body', async () => {
    const blocks = await blocksInMethod(`
        retry: try {
            a();
        } finally {
            b();
        }
        first: second: while (x) {
            break first;
        }
    `);
    assert.deepEqual(summaries(blocks), ['retry: try / finally', 'finally', 'first: second: while (x)']);
});

test('java: groups of old-style cases', async () => {
    const blocks = (await blocksInMethod(`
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
    `)).slice(1);
    assert.deepEqual(summaries(blocks), ['case 1, 2, default: ...', 'remark after the group']);
    assert.deepEqual(spans(blocks), ['3..5', '6..9']);
});

test('java: rules of a switch', async () => {
    const blocks = (await blocksInMethod(`
        var y = switch (x) {
            case null, default -> {
                yield 1;
            }
            case Point(int a, var b) when a > b -> {
                yield 2;
            }
        };
    `)).slice(1);
    assert.deepEqual(summaries(blocks), ['case null, default -> ...', 'case Point(int a, var b) when a > b -> ...']);
});

test('java: initializers and synchronized methods', async () => {
    const blocks = (await blocksOf(`
        class A {
            static {
                a();
            }
            {
                b();
            }
            static synchronized void c() {
            }
            synchronized void d() {
            }
        }
    `)).slice(1);
    assert.deepEqual(summaries(blocks), ['static initializer', 'instance initializer', 'c(...)', 'd(...)']);
    assert.deepEqual(blocks.map((block) => block.kind), ['IMPL', 'IMPL', 'FUNCTION', 'FUNCTION']);
    assert.deepEqual(blocks.map((block) => block.details), [[], [], ['Synchronized on: A.class'], ['Synchronized on: this']]);
});

test('java: syntax that the grammar does not know', async () => {
    const blocks = await blocksOf(`
        class A {
            void first(Object @NotNull ... args) {
            }
            void second(Object o) {
                switch (o) {
                    case Foo(@Nullable String s) -> {
                    }
                }
            }
        }
    `);
    assert.deepEqual(blocks.map((block) => block.header ?? block.summary), [
        'class A',
        'void first(Object @NotNull ... args)',
        'void second(Object o)',
        'switch (o)',
        'case Foo(@Nullable String s) -> ...',
    ]);
});
