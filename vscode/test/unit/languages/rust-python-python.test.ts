import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import type { ExitPoint } from '../../../src/core/exits/models.ts';
import { type ExtractedComments, NO_COMMENTS } from '../../../src/core/lang/blockDocComments.ts';
import { PythonLineComments } from '../../../src/languages/python/lineComments.ts';
import { python } from '../../../src/languages/python.ts';
import { resolveLanguage } from '../../../src/languages/registry.ts';
import { parseSource } from '../paritySupport.ts';
import { linesOf, trimIndent } from '../textSupport.ts';

// Ported from PythonPsiExtractionTest and PythonLineCommentsTest of the JetBrains plugin, plus details of the syntax tree
// that only matter here. Covers what the golden files in testdata/parity/python do not record.

async function blocksOf(code: string): Promise<SemanticBlock[]> {
    return python.extractBlocks(await parseSource(python, 'sample.py', trimIndent(code)));
}

async function labelsOf(code: string): Promise<string[]> {
    return (await blocksOf(code)).map((block) => block.summary);
}

async function exitsOf(code: string): Promise<ExitPoint[]> {
    return python.findExitPoints(await parseSource(python, 'sample.py', trimIndent(code)));
}

test('python: a tab behind spaces advances to the next multiple of eight columns', async () => {
    const lines = [
        'def options(group):',
        '    for option in group:',
        '    \tif option.hidden:',
        '            continue',
        '\tyield option',
        '    if verbose:',
        '  \tprint("done")',
        '            \t',
        '\t    ',
        '    return True',
    ];
    const source = await parseSource(python, 'sample.py', lines.join('\n'));
    assert.equal(source.root.hasError, false);
    assert.deepEqual(
        python.extractBlocks(source).map(({ startLine, endLine, summary }) => `${startLine}-${endLine} ${summary}`),
        ['0-9 def options(...)', '1-4 for option in group', '2-3 if option.hidden', '5-6 if verbose'],
    );
});

test('python: docstrings go above the first line of the body', async () => {
    const [outer, method, inline] = await blocksOf(`
        class Job:

        # Oddly indented
            # Retries
            attempts = 3

            def run(self):  # never raises
                self.start()

            def stop(
                self,
            ): self.cancel()
    `);
    assert.equal(outer?.commentTemplate, 'DOCSTRING');
    assert.equal(outer.insertionLine, 2);
    assert.equal(outer.insertionIndent, '    ');
    assert.equal(method?.insertionLine, 7);
    assert.equal(method.insertionIndent, '        ');
    assert.equal(inline?.commentTemplate, 'HASH_COMMENT');
    assert.equal(inline.insertionLine, undefined);
    assert.equal(inline.insertionIndent, undefined);
});

test('python: docstrings keep tab indentation', async () => {
    const [block] = await blocksOf('def run():\n\treturn 1\n');
    assert.equal(block?.insertionIndent, '\t');
});

test('python: blocks with a docstring start at their code', async () => {
    const [block] = await blocksOf(`
        # Superseded by the docstring
        @cached
        def run():
            '''Start.'''
    `);
    assert.equal(block?.summary, 'Start.');
    assert.equal(block.startLine, 1);
    assert.equal(block.annotationTargetLine, 1);
    assert.deepEqual(block.docLines, { start: 3, end: 3 });
});

test('python: literals without the role of a docstring', async () => {
    for (const literal of ["f'x'", "b'x'", "rb'x'", "'a' 'b'", "('x')", "x = 'x'", "'x'.strip()", "'x',"]) {
        const [block] = await blocksOf(`def run():\n    ${literal}\n    pass`);
        assert.equal(block?.hasExplicitDescription, false, literal);
        assert.equal(block.commentTemplate, 'DOCSTRING', literal);
    }
});

test('python: a docstring may be followed by a semicolon or have a prefix', async () => {
    for (const literal of ['"Runs.";', 'r"""Runs."""', "u'Runs.'", '"Runs."; x = 1']) {
        const [block] = await blocksOf(`def run():\n    ${literal}\n    pass`);
        assert.equal(block?.summary, 'Runs.', literal);
    }
});

test('python: a docstring without prose is not replaced', async () => {
    for (const docstring of ['""""""', '"""\n    :param x: Input.\n    """']) {
        const [block] = await blocksOf(`# Runs.\ndef run(x):\n    ${docstring}\n    pass`);
        assert.equal(block?.summary, 'Runs.');
        assert.equal(block.startLine, 0);
        assert.equal(block.docLines, undefined);
        assert.equal(block.insertionLine, undefined);
        assert.equal(block.commentTemplate, 'HASH_COMMENT');
    }
});

test('python: decorators keep their qualified names', async () => {
    const [block, ...others] = await blocksOf(`
        @app.route("/", methods=["GET"])
        @app.route("/", methods=["GET"])
        @staticmethod
        @plugins["auth"].required(role="admin")
        def index():
            pass
    `);
    assert.equal(others.length, 0);
    assert.deepEqual(block?.badges, ['@app.route', '@staticmethod', '@plugins["auth"].required']);
    assert.equal(block.rawAnnotations[0], '@app.route("/", methods=["GET"])');
});

test('python: one-liners are no blocks', async () => {
    const labels = await labelsOf(`
        @overload
        def load(path: str) -> str: ...
        def documented(): "Does nothing."
        class Empty(Exception): pass
        if ready: run()
        # Trailing remark, but no suite
            # with several lines
        names = [name for name in people]
        key = lambda person: person.name
    `);
    assert.deepEqual(labels, []);
});

test('python: only the outermost of coinciding constructs is a block', async () => {
    const labels = await labelsOf(`
        def total(rows): return sum(
            row.price for row in rows
        )
        matrix = [[
            cell for cell in row
        ] for row in rows]
        names = rows.filter(lambda row: (
            row.name
        )).map(str).unique()
    `);
    assert.deepEqual(labels, ['def total(...)', '[… for row in rows]', 'rows.filter().map().unique()']);
});

test('python: a shared line belongs to the expression it starts', async () => {
    const blocks = await blocksOf(`
        merged = merge([
            item
            for item in left
        ], [
            item
            for item in right
        ])
    `);
    assert.deepEqual(blocks.map(({ startLine, endLine }) => [startLine, endLine]), [[0, 2], [3, 6]]);
});

test('python: comments describe only the outermost block of a line', async () => {
    const [assignment, call] = await blocksOf(`
        # Squares
        squares = apply(lambda x: (
            x * x
        ), [
            n for n in numbers
        ])
    `);
    assert.equal(assignment?.summary, 'Squares');
    assert.equal(call?.hasExplicitDescription, false);
});

test('python: pipelines call methods on several lines', async () => {
    const labels = await labelsOf(`
        logging.getLogger(__name__).info(
            "%s",
            name,
        )
        requests.get(
            url,
        ).json()
        path = (Path(__file__)
            .resolve()
            .parent.joinpath("data")
            .samples)
        result = (
            handlers["load"]("a.csv")
            .sort()
            .head()
        )
        @retry(times=3).on(
            Timeout,
        ).build()
        def run():
            pass
    `);
    assert.deepEqual(labels, [
        'requests.get().json()',
        'Path().resolve().parent.joinpath().samples',
        'handlers[…]().sort().head()',
        'def run(...)',
    ]);
});

test('python: conditions lose their wrapping parentheses', async () => {
    const labels = await labelsOf(`
        if (
            a  # first
            or b
        ):
            pass
        while ((a, b)):
            pass
        if (a) and (b):
            pass
        if (a, b):
            pass
    `);
    assert.deepEqual(labels, ['if a or b', 'while ((a, b))', 'if (a) and (b)', 'if (a, b)']);
});

test('python: `with` items lose the parentheses around all of them', async () => {
    const blocks = await blocksOf(`
        with (
            open(source) as reader,  # closed first
            open(target, "w") as writer,
        ):
            pass
        with (
            open(source) as reader
        ):
            pass
        with (lock):
            pass
        with (a).b as c, (d):
            pass
        with (yield lock) as (x, y):
            pass
        with (open(source) as reader,):
            pass
        with (yield lock):
            pass
        with ((a, b)):
            pass
    `);
    assert.deepEqual(
        blocks.map(({ summary, details }) => [summary, ...details]),
        [
            ['with open(source) as reader, open(target, "w") as writer', 'Manages: reader, writer'],
            ['with open(source) as reader', 'Manages: reader'],
            ['with lock', 'Manages: lock'],
            ['with (a).b as c, (d)', 'Manages: c, (d)'],
            ['with (yield lock) as (x, y)', 'Manages: (x, y)'],
            ['with open(source) as reader', 'Manages: reader'],
            ['with (yield lock)', 'Manages: (yield lock)'],
            ['with (a, b)', 'Manages: (a, b)'],
        ],
    );
});

test('python: `except` clauses are normalized', async () => {
    const blocks = await blocksOf(`
        try:
            run()
        except (
            KeyError,  # missing
            OSError
        ) as e:
            pass
        except (ValueError):
            pass
        except errors.Timeout as e:
            pass
        except:
            pass
        try:
            run()
        except* A as group:
            pass
        except* (B, C):
            pass
    `);
    assert.deepEqual(blocks.map(({ summary }) => summary), [
        'try / except',
        'except (KeyError, OSError) as e',
        'except (ValueError)',
        'except errors.Timeout as e',
        'except',
        'try / except',
        'except* A as group',
        'except* (B, C)',
    ]);
    assert.deepEqual(blocks[0]?.details, ['Catches: KeyError, OSError, ValueError, errors.Timeout, BaseException']);
    assert.deepEqual(blocks[5]?.details, ['Catches: A, B, C']);
});

test('python: subjects and patterns without parentheses keep all of their parts', async () => {
    const labels = await labelsOf(`
        match command, arguments:
            case "move", [x, y] if x > 0:
                pass
            case Point(x=0) | None:
                pass
            case {"name": str(name), **rest} as person:
                pass
    `);
    assert.deepEqual(labels, [
        'match command, arguments',
        'case "move", [x, y] if x > 0',
        'case Point(x=0) | None',
        'case {"name": str(name), **rest} as person',
    ]);
});

test('python: large literals assigned to a name are blocks', async () => {
    const literal = '{\n    "a": 1,\n    "b": 2,\n    "c": 3,\n}';
    const labels = async (statement: string): Promise<string[]> => labelsOf(statement.replace('LITERAL', literal));
    assert.deepEqual(await labels('CONFIG: dict[str, int] = LITERAL'), ['CONFIG = {…}']);
    assert.deepEqual(await labels('a = self.b = (LITERAL)'), ['self.b = {…}']);
    for (const other of ['a, b = LITERAL', 'a[0] = LITERAL', 'a |= LITERAL', 'a = LITERAL, 1', 'f(a=LITERAL)', 'a = LITERAL["a"]']) {
        assert.deepEqual(await labels(other), [], other);
    }
});

test('python: exits are anchored at their keyword', async () => {
    const code = trimIndent(`
        async def run():
            async  with lock:
                async for x in xs:
                    yield await \\
                        x.load()  # slow
            return [y  # last
                    async for y in ys]  # done
    `);
    const exits = await exitsOf(code);
    assert.deepEqual(exits.map(({ kind }) => kind), ['AWAIT', 'AWAIT', 'YIELD', 'AWAIT', 'RETURN', 'AWAIT']);
    assert.deepEqual(exits.map(({ offset }) => /^[a-z]*/.exec(code.slice(offset))?.[0]), ['async', 'async', 'yield', 'await', 'return', 'async']);
    assert.deepEqual(exits.map(({ line }) => line), [1, 2, 3, 3, 5, 6]);
    assert.deepEqual(exits.map(({ label }) => label), [
        'async with lock',
        'async for x in xs',
        'yield await x.load()',
        'await x.load()',
        'return [y async for y in ys]',
        'async for y in ys',
    ]);
});

test('python: labels contain neither comments nor line continuations, but strings are kept', async () => {
    const exits = await exitsOf(`
        def run():
            return "a # b"\\
                "c" \\
                'd'  # e
            return join(  # opens
                """\\
                x""",
                f"{a  }#",
            )
    `);
    assert.deepEqual(exits.map(({ label }) => label), ['return "a # b" "c" \'d\'', 'return join( """\\ x""", f"{a }#", )']);
});

test('python: only functions ending the process are exits', async () => {
    const exits = await exitsOf(`
        sys.exit(1)
        os._exit(1)
        exit()
        quit()
        parser.exit()
        app.sys.exit()
        exit
        exits()
        (sys).exit()
        (exit)(2)
    `);
    assert.deepEqual(exits.map(({ label }) => label), ['sys.exit(1)', 'os._exit(1)', 'exit()', 'quit()', '(exit)(2)']);
    assert.ok(exits.every(({ kind }) => kind === 'THROW'));
});

test('python: exits in f-strings and calls that look like statements are found', async () => {
    const exits = await exitsOf(`
        async def run():
            print(yield 1)
            log(f"🦀 {await load()!r:>{width}} {{await no}}")
            s = "await no"  # return
    `);
    assert.deepEqual(exits.map(({ line, label }) => [line, label]), [[1, 'yield 1'], [2, 'await load()']]);
});

test('python: incomplete code is tolerated', async () => {
    const snippets = [
        'def', 'def f(', 'def f(\n', 'def f():\n', 'def f()\n    pass', 'async', 'async def\n\n',
        'class\n', 'class A(\n    B', '@', '@app.\ndef f():\n    pass', '@x\n@y\n',
        'if\n', 'if x:\n\nelse:\n', 'for x\n  in\n', 'for\n    x\nelse:\n    y', 'while\n    x',
        'try:\n    a\n', 'try:\n    a\nexcept', 'try:\n    a\nexcept (\n    A,', 'finally:\n    x',
        'with\n    a', 'with (a as\n  b', 'match x:\n    case\n', 'match x:\n    case [\n        1,\n',
        '[x\n for', '[x\n for y\n if', 'f(x\n  for x', '{a:\n for b in c}', 'x = {\n1:\n\n\n\n',
        'x = lambda\n', 'x = lambda a,\n    b', 'a\\\n.b(\n).c(\n).', "x = '''\n# a",
        "def f():\n    '''", 'def f():\n    """Doc', 'return', 'yield from', 'await', 'raise from',
        '#', '', '\n\n',
    ];
    for (const snippet of snippets) {
        const source = await parseSource(python, 'sample.py', snippet);
        for (const { startLine, endLine } of python.extractBlocks(source)) {
            assert.ok(startLine < endLine && endLine < source.lines.length, snippet);
        }
        python.findExitPoints(source);
    }
});

test('python: sources, stubs, and scripts are supported', () => {
    for (const name of ['a.py', 'a.pyi', 'a.pyw', 'A.PY']) {
        assert.equal(resolveLanguage(name)?.id, 'python', name);
    }
    assert.equal(resolveLanguage('a.txt'), undefined);
    assert.equal(resolveLanguage('bin/deploy', 'python')?.id, 'python');
    assert.equal(python.commentSyntax.linePrefix, '#');
});

/** Registers everything that looks like a comment in `lines`. */
function commentsOf(lines: readonly string[]): PythonLineComments {
    const comments = new PythonLineComments(lines);
    for (const [line, text] of lines.entries()) {
        if (text.includes('#')) {
            comments.add(line, text.indexOf('#'));
        }
    }
    return comments;
}

/** Comments describing the last line of `lines`. */
function describing(...lines: readonly string[]): ExtractedComments {
    return commentsOf(lines).describing(lines.length - 1);
}

test('python: contiguous comments with the indentation of the statement describe it', () => {
    assert.deepEqual(
        describing('        # end of the suite above', '    ## Close the file', '    #: before moving it.', '    file.close()'),
        { lines: ['Close the file', 'before moving it.'], firstCommentLine: 1 },
    );
});

test('python: blank lines and code separate comments from a statement', () => {
    assert.deepEqual(describing('# Unrelated', '', 'run()'), NO_COMMENTS);
    assert.deepEqual(describing('setup()  # Unrelated', '# Related', 'run()'), { lines: ['Related'], firstCommentLine: 1 });
});

test('python: separators, directives, and file headers are skipped', () => {
    const lines = linesOf(`
        #!/usr/bin/env python
        # vim: set fileencoding=utf-8 :
        # ---------
        # Main loop
        # ---------
        # type: ignore[attr-defined]
        # pylint: disable=all
        # noqa
        run()
    `);
    assert.deepEqual(describing(...lines), { lines: ['Main loop'], firstCommentLine: 3 });
    assert.deepEqual(describing('#!/usr/bin/env python', '# -*- coding: utf-8 -*-', 'run()'), NO_COMMENTS);
});

test('python: block markers end the search for comments', () => {
    const described = { lines: ['Describes run'], firstCommentLine: 1 };
    assert.deepEqual(describing('# @end', '# Describes run', 'run()'), described);
    assert.deepEqual(describing('# region Setup', '# Describes run', 'run()'), described);
    assert.deepEqual(describing('# @step(io): Load', '# Belongs to the step', 'run()'), NO_COMMENTS);
    assert.deepEqual(describing('# Unrelated', '# endregion', 'run()'), NO_COMMENTS);
});

test('python: lines that were not registered are no comments', () => {
    assert.deepEqual(new PythonLineComments(["x = '''", "# text'''", 'run()']).describing(2), NO_COMMENTS);
});

test('python: a suite includes deeper comments following it', () => {
    const lines = linesOf(`
        if ready:
            run()

            # @end

                # deeper still
        # not in the suite
            # unreachable
    `);
    assert.equal(commentsOf(lines).endOfSuite(1, 0), 5);
    assert.equal(commentsOf(['if a:', '    b()', '', '']).endOfSuite(1, 0), 1);
    assert.equal(commentsOf(['if a:', '    b()', '    c()']).endOfSuite(1, 0), 1);
});
