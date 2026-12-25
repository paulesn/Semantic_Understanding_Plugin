import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import type { ExitPoint } from '../../../src/core/exits/models.ts';
import { rustDeclarationHeader, rustLeadingComments } from '../../../src/languages/rust/comments.ts';
import { rust } from '../../../src/languages/rust.ts';
import { parseSource } from '../paritySupport.ts';
import { linesOf, trimIndent } from '../textSupport.ts';

// Ported from RustPsiBlockExtractorTest and RustPsiExtractionTest of the JetBrains plugin, plus details of the syntax tree
// that only matter here. Covers what the golden files in testdata/parity/rust do not record.

async function blocksOf(code: string): Promise<SemanticBlock[]> {
    return rust.extractBlocks(await parseSource(rust, 'sample.rs', trimIndent(code)));
}

async function labelsOf(code: string): Promise<string[]> {
    return (await blocksOf(code)).map((block) => block.summary);
}

async function exitsOf(code: string): Promise<ExitPoint[]> {
    return rust.findExitPoints(await parseSource(rust, 'sample.rs', trimIndent(code)));
}

function assertComments(lines: readonly string[], elementStartLine: number, firstCommentLine: number | undefined, ...expected: string[]): void {
    const extracted = rustLeadingComments(lines, elementStartLine, lines.length - 1);
    assert.deepEqual(extracted.lines, expected, `comments in ${JSON.stringify(lines)}`);
    assert.equal(extracted.firstCommentLine, firstCommentLine, `first comment line in ${JSON.stringify(lines)}`);
}

test('rust: doc comments at the top of an item describe it', () => {
    assertComments(
        linesOf(`
            /// Validates incoming request
            /// Checks protocol version and auth token.
            #[inline]
            fn validate() {
                true
            }
        `),
        0,
        0,
        'Validates incoming request',
        'Checks protocol version and auth token.',
    );
});

test('rust: line comments above control flow describe it', () => {
    const lines = linesOf(`
        fn run() {
            // Unrelated comment

            // Handle missing credentials
            // Returns 401 immediately.
            if !ok {
                return;
            }
        }
    `);
    assertComments(lines, 5, 3, 'Handle missing credentials', 'Returns 401 immediately.');
});

test('rust: block docs and docs behind wrapped attributes are read', () => {
    assertComments(['/**', ' * Parses a frame.', ' * Rejects empty input.', ' */', 'fn parse() {', '}'], 0, 0, 'Parses a frame.', 'Rejects empty input.');

    const wrappedAttribute = [
        '#[cfg_attr(',
        '    feature = "docs",',
        '    doc(cfg(feature = "a]b")),',
        ')]',
        '/// Only with the feature.',
        'fn gated() {',
        '}',
    ];
    assertComments(wrappedAttribute, 0, 4, 'Only with the feature.');
    assert.equal(rustDeclarationHeader(wrappedAttribute, 0, 6), 'fn gated()');
});

test('rust: docs of nested items are not read', () => {
    assertComments(['#[inline] fn outer() {', '    /// Belongs to inner', '    fn inner() {}', '}'], 0, undefined);
});

test('rust: module docs, rulers and block comments are no descriptions', () => {
    for (const above of ['//! Module docs', '////////////////', '/* note */', '/*** banner ***/', 'let a = 1; // trailing']) {
        assertComments([above, 'fn run() {', '}'], 1, undefined);
    }
});

test('rust: decorative lines and tool directives are skipped', () => {
    const banner = ['// -----', '// Parsing', '// noqa', '// Accepts tabs', '// -----', 'fn parse() {', '}'];
    assertComments(banner, 5, 1, 'Parsing', 'Accepts tabs');
    for (const line of ['// -----', '// ====', '//', '// @formatter:off', '/// -----', '/// ***']) {
        assertComments([line, 'fn parse() {', '}'], 1, undefined);
        assertComments([line, 'fn parse() {', '}'], 0, undefined);
    }
    const docs = ['/// ----', '/// Parses', '///', '/// ```', '/// |---|', '/// ```', '/// ----', 'fn parse() {', '}'];
    assertComments(docs, 0, 1, 'Parses', '', '```', '|---|', '```');
    assertComments(['// Parses', '/* noinspection A */', '// noinspection B', 'match input {', '}'], 3, 0, 'Parses');
});

test('rust: comments end at semantic markers', () => {
    for (const marker of ['// @end', '//@end', '// region Setup', '// region', '// endregion']) {
        assertComments(['// Earlier', marker, '// Current', 'if ready {', '}'], 3, 2, 'Current');
    }
});

test('rust: lines below a step marker describe the step', () => {
    for (const marker of ['// @step: Prepare', '// @step(io): Prepare', '// @desc: Details']) {
        assertComments([marker, '// More details', 'if ready {', '}'], 2, undefined);
    }
});

test('rust: plain comments are found above attributes', () => {
    const lines = ['// Hot path', '#[inline]', '#[must_use]', 'fn run() {', '}'];
    assertComments(lines, 1, 0, 'Hot path');
    assertComments(lines, 3, 0, 'Hot path');
    assertComments(['#[inline]', 'fn run() {', '}'], 0, undefined);
});

test('rust: headers skip docs and attributes and are collapsed to one line', () => {
    const documented = ['/// Finds all QASM files.', '#[inline]', 'pub fn find_qasm_files(dir: &Path) -> Vec<PathBuf> {', '    vec![]', '}'];
    assert.equal(rustDeclarationHeader(documented, 0, 4), 'pub fn find_qasm_files(dir: &Path) -> Vec<PathBuf>');

    const struct = ['#[derive(Debug, Clone)]', 'pub struct CircuitConfig {', '    pub threads: usize,', '}'];
    assert.equal(rustDeclarationHeader(struct, 0, 3), 'pub struct CircuitConfig');

    const wrapped = ['pub fn parse(', '    input: &str,', '    strict: bool,', ') -> Result<(), Error> {', '    Ok(())', '}'];
    assert.equal(rustDeclarationHeader(wrapped, 0, 5), 'pub fn parse( input: &str, strict: bool, ) -> Result<(), Error>');
});

test('rust: headers keep every parameter and drop trailing comments', () => {
    const lines = linesOf(`
        pub unsafe fn copy<T>(
            source: *const T, // must be aligned
            target: *mut T,
            count: usize,
            stride: usize,
        ) -> usize
        where
            T: Copy,
        {
    `);
    assert.equal(
        rustDeclarationHeader(lines, 0, lines.length - 1),
        'pub unsafe fn copy<T>( source: *const T, target: *mut T, count: usize, stride: usize, ) -> usize where T: Copy,',
    );
});

test('rust: markers above an item stay outside of its block', async () => {
    const [block, ...others] = await blocksOf(`
        // region Setup
        fn first() {}
        // endregion
        fn second() {
            run();
        }
    `);
    assert.equal(others.length, 0);
    assert.equal(block?.startLine, 3);
    assert.equal(block.hasExplicitDescription, false);
});

test('rust: new descriptions go above attributes', async () => {
    const [fn, statement] = await blocksOf(`
        fn before() {}

        #[inline]
        fn run() {
            #[allow(unused_unsafe)]
            unsafe {
                reset();
            }
        }
    `);
    assert.equal(fn?.summary, 'fn run(...)');
    assert.equal(fn.annotationTargetLine, 2);
    assert.deepEqual(fn.badges, ['#[inline]']);
    assert.equal(statement?.summary, 'unsafe');
    assert.equal(statement.annotationTargetLine, 4);
    assert.deepEqual(statement.badges, ['#[allow(unused_unsafe)]']);
});

test('rust: wrapped attributes become one badge', async () => {
    const [block] = await blocksOf(`
        #[cfg(all(
            unix,
            feature = "io",
        ))]
        #[values(["a", "b"])]
        struct Socket {
            fd: i32,
        }
    `);
    assert.deepEqual(block?.badges, ['#[cfg(...)]', '#[values]']);
    assert.deepEqual(block.rawAnnotations, ['#[cfg(all( unix, feature = "io", ))]', '#[values(["a", "b"])]']);
});

test('rust: attributes of match arms and closures belong to them, those of a `let` do not reach its value', async () => {
    const blocks = await blocksOf(`
        fn run() {
            #[allow(unused)]
            let on_event = |event| {
                handle(event);
            };
            match input {
                #[cfg(unix)]
                Input::Fd(fd) => {
                    read(fd);
                }
                #[cfg(windows)] Input::Handle(handle) => {
                    open(handle);
                }
            }
        }
    `);
    assert.deepEqual(
        blocks.map(({ summary, startLine, badges }) => [summary, startLine, badges]),
        [
            ['fn run(...)', 0, []],
            ['|event| { ... }', 2, []],
            ['match input', 5, []],
            ['Input::Fd(fd) => ...', 6, ['#[cfg(unix)]']],
            ['Input::Handle(handle) => ...', 10, ['#[cfg(windows)]']],
        ],
    );
});

test('rust: attributes reach the last expression of a block but not single arguments', async () => {
    const blocks = await blocksOf(`
        fn run() {
            each(
                #[inline(always)]
                |chunk| {
                    verify(chunk)
                },
            );
            #[cfg(unix)]
            unsafe {
                reset()
            }
        }
    `);
    assert.deepEqual(
        blocks.map(({ summary, startLine, badges }) => [summary, startLine, badges]),
        [
            ['fn run(...)', 0, []],
            ['|chunk| { ... }', 3, []],
            ['unsafe', 7, ['#[cfg(unix)]']],
        ],
    );
});

test('rust: docs detached from their item by blank lines or comments still belong to it', async () => {
    const [block] = await blocksOf(`
        /// Runs the job.

        // Called by the scheduler
        #[inline]
        fn run() { start() }
    `);
    assert.equal(block?.summary, 'Runs the job.');
    assert.deepEqual([block.startLine, block.endLine], [0, 4]);
});

test('rust: `else if` belongs to the outermost `if`', async () => {
    const labels = await labelsOf(`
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
    `);
    assert.deepEqual(labels, ['fn run(...)', 'if a', 'if e']);
});

test('rust: only the outermost of coinciding constructs is a block', async () => {
    const labels = await labelsOf(`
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
    `);
    assert.deepEqual(labels, [
        'fn run(...)',
        'match input',
        'Input::Raw(raw) => ...',
        'Input::Task(task) => ...',
        'input.rows().map()',
        '|| async { ... }',
    ]);
});

test('rust: struct literals and plain blocks are no blocks', async () => {
    const labels = await labelsOf(`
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
    `);
    assert.deepEqual(labels, ['fn run(...)']);
});

test('rust: closures with labelled, nested, and unsafe bodies open at their own brace', async () => {
    const blocks = await blocksOf(`
        fn run() {
            call(1, |a| 'outer: {
                { a }
            }, |b| unsafe {
                // Reads the register
                read(b)
            });
        }
    `);
    assert.deepEqual(
        blocks.slice(1).map(({ summary, insertionLine }) => [summary, insertionLine]),
        [["|a| 'outer: { ... }", undefined], ['Reads the register', 4]],
    );
    assert.deepEqual(blocks[2]?.docLines, { start: 4, end: 4 });
});

test('rust: pipelines include awaited, indexed, and macro bases', async () => {
    const labels = await labelsOf(`
        async fn run() {
            let a = vec![1, 2]
                .into_iter()
                .map(next);
            let b = fetch(url).await?
                .rows.0
                .iter()
                .collect::<Vec<_>>();
            let c = Request::builder()
                .method("GET")
                .build();
            let d = (self.make)(x)
                .lines()
                .count();
        }
    `);
    assert.deepEqual(labels, [
        'fn run(...)',
        'vec![1, 2].into_iter().map()',
        'fetch().await?.rows.0.iter().collect()',
        '(self.make)().lines().count()',
    ]);
});

test('rust: exits are anchored at their keyword or operator', async () => {
    const code = trimIndent(`
        async fn run() -> Result<(), Error> {
            let page = client
                .get(url)
                .await
                ?;
            // Give up
            #[cfg(debug_assertions)]
            anyhow::bail!("no page");
        }
    `);
    const exits = await exitsOf(code);
    assert.deepEqual(exits.map(({ kind }) => kind), ['AWAIT', 'PROPAGATE', 'THROW']);
    assert.deepEqual(exits.map(({ offset }) => /^[^:\n]*/.exec(code.slice(offset))?.[0]), ['await', '?;', 'anyhow']);
    assert.deepEqual(exits.map(({ line }) => line), [3, 4, 7]);
    assert.equal(exits.at(-1)?.label, 'anyhow::bail!("no page")');
});

test('rust: exits in macros are found only where the arguments are expressions', async () => {
    const exits = await exitsOf(`
        fn run() -> Result<(), Error> {
            println!("{}", first()?);
            let all = vec![second()?];
            custom!(third()?, return);
            matches!(fourth()?, Some(_));
            dbg!(return fifth());
        }

        macro_rules! attempt {
            ($value:expr) => { return $value? };
        }
    `);
    assert.deepEqual(exits.map(({ label }) => label), ['first()?', 'second()?', 'return fifth()']);
});

test('rust: macro arguments are searched whatever their delimiters, nesting, and spelling', async () => {
    const exits = await exitsOf(`
        fn run() -> Result<(), Error> {
            let a = vec![b';'; size()?];
            let b = std::format!("ü 🦀 {}", format_args!("{}", unknown!(skipped()?, format!("{}", no()?))), inner()?);
            println ! ["{}", spaced()?];
            let c = format! { "{}", braces()? };
            write!(out, "{}", dbg!(vec!(a, nested()?)))?;
            assert!(!(a && check!(no()?)) && last()?, "{x}", x = named()?);
            panic! { "statement" }
            todo!()
        }
    `);
    assert.deepEqual(exits.map(({ label }) => label), [
        'size()?',
        'inner()?',
        'spaced()?',
        'braces()?',
        'nested()?',
        'write!(out, "{}", dbg!(vec!(a, nested()?)))?',
        'last()?',
        'named()?',
        'panic! { "statement" }',
        'todo!()',
    ]);
});

test('rust: blocks in macro arguments are found and other code is unaffected by arguments that are no expressions', async () => {
    const code = `
        fn run() {
            println!("{}", match state {
                Idle => "idle",
                Busy => "busy",
            });
            ARGUMENTS
            if done {
                stop();
            }
        }
    `;
    assert.deepEqual(await labelsOf(code.replace('ARGUMENTS', 'assert!(ok);')), ['fn run(...)', 'match state', 'if done']);
    assert.deepEqual(await labelsOf(code.replace('ARGUMENTS', 'assert!(=> fn);')), ['fn run(...)', 'if done']);
});

test('rust: offsets are UTF-16 based', async () => {
    const code = '// Crabs 🦀🦀\nfn run() -> R {\n    let crab = "🦀"; crab?;\n    /* ü */ return;\n}';
    const exits = await exitsOf(code);
    assert.deepEqual(exits.map(({ line, offset }) => [line, offset]), [[2, code.indexOf('?')], [3, code.indexOf('return')]]);
    const [block] = await blocksOf(code);
    assert.deepEqual([block?.startLine, block?.endLine, block?.header], [0, 4, 'fn run() -> R']);
});

test('rust: incomplete code is tolerated', async () => {
    const snippets = [
        'fn', 'fn (', 'struct {\n', 'impl {\n}', 'impl for X {\n}', 'mod {\n}', 'macro_rules! {\n}', 'extern {\n}',
        'type\n= X;', 'enum {\n', 'trait {\n}', 'fn f() {\n match {\n _ =>\n\n }\n}', 'fn f() {\n if {\n }\n}',
        'fn f() {\n let Some(x) = else {\n };\n}', 'fn f() {\n for in {\n }\n while {\n }\n}',
        'fn f() {\n items\n .iter()\n .map().\n}', 'fn f() {\n |x| {\n', 'fn f() { return', "fn f() { break '; }",
        'fn f() { x.await.\n', 'fn f() { ?? }', 'fn f() { !() }', '#[', '#[a\nfn f() {\n}', '/** open', '',
        'fn f() { println!(', 'fn f() { vec![1;', 'fn f() { format!{', 'fn f() { panic!',
    ];
    for (const snippet of snippets) {
        const source = await parseSource(rust, 'sample.rs', snippet);
        for (const { startLine, endLine } of rust.extractBlocks(source)) {
            assert.ok(startLine < endLine && endLine < source.lines.length, snippet);
        }
        rust.findExitPoints(source);
    }
});
