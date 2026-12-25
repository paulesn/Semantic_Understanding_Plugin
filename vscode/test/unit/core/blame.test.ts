import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test, type TestContext } from 'node:test';
import { freshnessFromBlame, parsePorcelainTimestamps } from '../../../src/core/freshness/blame.ts';
import { blameLines } from '../../../src/core/freshness/gitBlame.ts';

/** Status of a description on the first line of a block with the given code. */
const statusOf = (timestamps: ReadonlyMap<number, number>, codeLines: readonly number[] = [1, 2]): string =>
    freshnessFromBlame(timestamps, { start: 0, end: 0 }, codeLines);

test('blame: parses committed and uncommitted porcelain timestamps', () => {
    const porcelain = [
        ...[`${'1'.repeat(40)} 1 1 1`, 'author Alice', 'author-time 1700000000', '\t/// Old doc comment'],
        ...[`${'2'.repeat(40)} 2 2 1`, 'author Bob', 'author-time 1700005000', '\tfn foo() {'],
        ...[`${'0'.repeat(40)} 3 3 1`, 'author Not Committed Yet', 'author-time 1700009000', '\t    let x = 2;'],
        ...[`${'2'.repeat(40)} 4 4`, 'author Bob', 'author-time 1700005000', '\tauthor-time 1'],
    ].join('\n');
    assert.deepEqual([...parsePorcelainTimestamps(porcelain)], [[1, 1700000000], [2, 1700005000], [3, Infinity], [4, 1700005000]]);
});

test('blame: git describes every commit only once, and repositories may use longer hashes', () => {
    for (const length of [40, 64]) {
        const [first, second] = ['1'.repeat(length), '2'.repeat(length)];
        const porcelain = [
            ...[`${first} 1 1 1`, 'author-time 1700000000', '\t/// Doc comment'],
            ...[`${second} 2 2 1`, 'author-time 1700005000', '\tfn foo() {'],
            ...[`${first} 3 3 2`, '\t    let x = 2;', `${first} 4 4`, '\t}'],
        ].join('\n');
        assert.deepEqual([...parsePorcelainTimestamps(porcelain)], [[1, 1700000000], [2, 1700005000], [3, 1700000000], [4, 1700000000]]);
    }
});

test('blame: a block is stale when its body is newer than its comment', () => {
    // Comment, unchanged declaration, edited body line
    assert.equal(statusOf(new Map([[1, 100], [2, 100], [3, 500]])), 'STALE');
});

test('blame: a block is fresh when its comment is at least as new as its body', () => {
    assert.equal(statusOf(new Map([[1, 500], [2, 500], [3, 100]])), 'FRESH');
    assert.equal(statusOf(new Map([[1, Infinity], [2, 500], [3, Infinity]])), 'FRESH');
    assert.equal(statusOf(new Map()), 'FRESH');
});

test('blame: only lines of code can make a description stale', () => {
    // Another comment, or the end of a docstring sharing its line with code
    assert.equal(statusOf(new Map([[1, 100], [2, 500], [3, 100]]), [2]), 'FRESH');
    assert.equal(statusOf(new Map([[1, 100], [2, 100], [3, 100]]), [0, 1, 2]), 'FRESH');
    assert.equal(freshnessFromBlame(new Map([[1, 100], [2, 500]]), undefined, [0, 1]), 'FRESH', 'no description');
});

type Git = (date: number, ...args: readonly string[]) => void;

/** Creates an empty directory, and a function running git in it at the given time. */
function setUp(context: TestContext): { readonly directory: string; readonly git: Git } {
    const directory = mkdtempSync(join(tmpdir(), 'semantic-blame-'));
    context.after(() => rmSync(directory, { recursive: true, force: true }));
    const git: Git = (date, ...args) => {
        const identity = ['-c', 'user.name=Test', '-c', 'user.email=test@example.com', '-c', 'commit.gpgsign=false'];
        const env = { ...process.env, GIT_AUTHOR_DATE: `${date} +0000`, GIT_COMMITTER_DATE: `${date} +0000` };
        execFileSync('git', [...identity, ...args], { cwd: directory, env, stdio: 'ignore' });
    };
    return { directory, git };
}

const { signal } = new AbortController();

test('blame: reads the history of a file with unsaved changes', async (context) => {
    const { directory, git } = setUp(context);
    const file = join(directory, 'a.rs');

    writeFileSync(file, '// One\na();\n');
    assert.deepEqual(await blameLines(file, 'x', signal), new Map(), 'no repository');
    git(0, 'init');
    assert.deepEqual(await blameLines(file, 'x', signal), new Map(), 'no commit');

    git(1700000000, 'add', '.');
    git(1700000000, 'commit', '-m', 'first');
    writeFileSync(file, '// One\nb();\n');
    git(1700005000, 'commit', '-am', 'second');
    assert.deepEqual([...((await blameLines(file, '// One\nb();\nc();\n', signal)) ?? [])], [[1, 1700000000], [2, 1700005000], [3, Infinity]]);
    assert.equal(await blameLines(file, 'x', AbortSignal.abort()), undefined);
    writeFileSync(join(directory, 'new.rs'), 'x');
    assert.deepEqual(await blameLines(join(directory, 'new.rs'), 'x', signal), new Map(), 'untracked file');

    // Whatever keeps git from reading the history says nothing about it
    git(0, 'config', 'blame.ignoreRevsFile', '.git-blame-ignore-revs');
    assert.equal(await blameLines(file, 'x', signal), undefined);
    writeFileSync(join(directory, '.git-blame-ignore-revs'), '');
    assert.equal((await blameLines(file, 'x', signal))?.size, 1);
    writeFileSync(join(directory, '.git', 'config'), '[broken');
    assert.equal(await blameLines(file, 'x', signal), undefined);
});

test('blame: without git, nothing is known about files in repositories', async (context) => {
    const { directory, git } = setUp(context);
    const nested = join(directory, 'src', 'nested');
    mkdirSync(nested, { recursive: true });
    const { PATH } = process.env;
    const blameWithoutGit = async (): Promise<unknown> => {
        process.env['PATH'] = directory;
        try {
            return await blameLines(join(nested, 'a.rs'), 'x', signal);
        } finally {
            process.env['PATH'] = PATH;
        }
    };
    assert.deepEqual(await blameWithoutGit(), new Map(), 'no repository');
    // As in worktrees and submodules
    writeFileSync(join(directory, 'src', '.git'), 'gitdir: elsewhere');
    assert.equal(await blameWithoutGit(), undefined);
    rmSync(join(directory, 'src', '.git'));
    git(0, 'init');
    assert.equal(await blameWithoutGit(), undefined);
});

test('blame: finds the history of renamed files that git does not know about', async (context) => {
    const { directory, git } = setUp(context);
    const lines = ['// One', 'a();', 'b();', 'c();', 'd();'];
    mkdirSync(join(directory, 'src'));
    writeFileSync(join(directory, 'src', 'a.rs'), lines.join('\n'));
    writeFileSync(join(directory, 'other.rs'), 'unrelated\n');
    git(1700000000, 'init');
    git(1700000000, 'add', '.');
    git(1700000000, 'commit', '-m', 'first');
    const former = [join(directory, 'lib', 'a.rs'), join(directory, 'src', 'a.rs')];
    const ages = async (name: string, content: readonly string[], formerPaths = former): Promise<unknown> => {
        const timestamps = await blameLines(join(directory, name), content.join('\n'), signal, formerPaths);
        return timestamps && [...timestamps.values()].map((time) => time === Infinity ? 'new' : time);
    };
    const old = 1700000000;

    renameSync(join(directory, 'src'), join(directory, 'lib'));
    renameSync(join(directory, 'lib', 'a.rs'), join(directory, 'lib', 'b.rs'));
    assert.deepEqual(await ages('lib/b.rs', lines, []), []);
    assert.deepEqual(await ages('lib/b.rs', ['// One', 'z();', ...lines.slice(2)]), [old, 'new', old, old, old]);
    assert.deepEqual(await ages('lib/b.rs', lines, [join(directory, 'gone', 'x.rs')]), [], 'no former path is known to git');

    // Git does not find the origin of files that were changed a lot
    git(0, 'add', '.');
    const rewritten = ['// One', 'z();', ...Array.from({ length: 20 }, (_, index) => `new${index}();`)];
    writeFileSync(join(directory, 'lib', 'b.rs'), rewritten.join('\n'));
    assert.deepEqual(await ages('lib/b.rs', rewritten), [old, ...rewritten.slice(1).map(() => 'new')]);

    // A file taking the place of another one that is in the repository
    assert.deepEqual(await ages('other.rs', lines), lines.map(() => old));

    // Once the renamed file is committed, its former path may be used by another one
    writeFileSync(join(directory, 'lib', 'b.rs'), lines.join('\n'));
    mkdirSync(join(directory, 'src'));
    writeFileSync(join(directory, 'src', 'a.rs'), 'a();\n');
    git(1700005000, 'add', '.');
    git(1700005000, 'commit', '-m', 'second');
    assert.deepEqual(await ages('lib/b.rs', lines), lines.map(() => 1700005000));
});
