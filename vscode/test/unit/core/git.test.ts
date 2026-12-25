import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test, type TestContext } from 'node:test';
import { pathToFileURL } from 'node:url';
import { parseGitObjects, readGitObjects } from '../../../src/core/git/objects.ts';
import { type GitOptions, type GitResult, locateForGit, runGit } from '../../../src/core/git/runGit.ts';

const isUnix = process.platform !== 'win32';

/** Creates an empty directory, and a function preparing it with git. */
function setUp(context: TestContext): { readonly directory: string; readonly git: (...args: readonly string[]) => void } {
    const directory = mkdtempSync(join(tmpdir(), 'semantic-git-'));
    context.after(() => rmSync(directory, { recursive: true, force: true }));
    const identity = ['-c', 'user.name=Test', '-c', 'user.email=test@example.com', '-c', 'commit.gpgsign=false'];
    // Whatever the developer has configured for all repositories
    const defaults = ['core.autocrlf=false', 'core.safecrlf=false', 'core.excludesFile=', 'core.hooksPath='].flatMap((value) => ['-c', value]);
    const git = (...args: readonly string[]): void =>
        void execFileSync('git', [...identity, ...defaults, ...args], { cwd: directory, stdio: 'ignore' });
    return { directory, git };
}

async function finished(directory: string, args: readonly string[], options?: GitOptions): Promise<Extract<GitResult, { status: 'finished' }>> {
    const result = await runGit(directory, args, options);
    assert.equal(result.status, 'finished');
    return result as Extract<GitResult, { status: 'finished' }>;
}

test('git: returns the output of git and what went wrong', async (context) => {
    const { directory, git } = setUp(context);
    const failure = await finished(directory, ['rev-parse', 'HEAD']);
    assert.equal(failure.exitCode, 128);
    assert.match(failure.errors, /^fatal: not a git repository/);
    git('init');
    assert.equal((await finished(directory, ['rev-parse', '--is-inside-work-tree'])).output.toString(), 'true\n');
    const { output } = await finished(directory, ['hash-object', '--stdin'], { input: 'hello\n' });
    assert.equal(output.toString(), 'ce013625030ba8dba906f756967f9e9ca394464a\n');
});

test('git: neither waits for others nor asks the user', { skip: !isUnix }, async (context) => {
    const { directory, git } = setUp(context);
    git('init');
    git('config', 'alias.show-environment', '!echo $GIT_OPTIONAL_LOCKS $GIT_TERMINAL_PROMPT $LC_ALL');
    assert.equal((await finished(directory, ['show-environment'])).output.toString(), '0 0 C\n');
});

test('git: tells why git did not come to its end', async (context) => {
    const { directory, git } = setUp(context);
    assert.deepEqual(await runGit(join(directory, 'missing'), ['version']), { status: 'notFound' });
    writeFileSync(join(directory, 'file'), '');
    assert.deepEqual(await runGit(join(directory, 'file'), ['version']), { status: 'notFound' });
    assert.deepEqual(await runGit(directory, ['version'], { signal: AbortSignal.abort() }), { status: 'aborted' });
    if (isUnix) {
        git('init');
        git('config', 'alias.hang', '!touch started; exec sleep 60');
        assert.deepEqual(await runGit(directory, ['hang'], { timeoutMs: 500 }), { status: 'timedOut' });
        rmSync(join(directory, 'started'), { force: true });

        const abortion = new AbortController();
        const result = runGit(directory, ['hang'], { signal: abortion.signal });
        while (!existsSync(join(directory, 'started'))) {
            await new Promise((resolve) => setTimeout(resolve, 10));
        }
        abortion.abort();
        assert.deepEqual(await result, { status: 'aborted' });
    }
});

test('git: does not wait for commands that outlive it', { skip: !isUnix }, async (context) => {
    const { directory, git } = setUp(context);
    git('init');
    git('config', 'alias.fail', '!(sleep 10 >/dev/null &); echo Oops >&2; sleep 0.3; exit 3');
    const start = performance.now();
    const { exitCode, errors } = await finished(directory, ['fail']);
    assert.equal(exitCode, 3);
    assert.match(errors, /^Oops/);
    assert.ok(performance.now() - start < 5000);
});

test('git: reads files from the history', async (context) => {
    const { directory, git } = setUp(context);
    const nested = join(directory, 'src', 'in ner');
    mkdirSync(nested, { recursive: true });
    const bytes = Buffer.from([0, 255, 13, 10, 10]);
    writeFileSync(join(nested, 'a b[1].bin'), bytes);
    writeFileSync(join(nested, 'empty.txt'), '');
    const read = async (...names: readonly string[]): Promise<unknown> => (await readGitObjects(nested, names)).contents;
    git('init');
    assert.deepEqual(await read('HEAD:./empty.txt'), [undefined], 'no commit');
    git('add', '.');
    git('commit', '-m', 'Add');
    writeFileSync(join(nested, 'empty.txt'), 'changed');

    const names = ['HEAD:./a b[1].bin', 'HEAD:./gone.txt', 'HEAD:./a\nb', 'HEAD:./empty.txt', 'HEAD^{tree}', 'HEAD:src/in ner/a b[1].bin'];
    assert.deepEqual(await read(...names), [bytes, undefined, undefined, Buffer.alloc(0), undefined, bytes]);
    assert.deepEqual(await read(), []);
});

test('git: answers that are longer than git waits for do not block it', async (context) => {
    const { directory, git } = setUp(context);
    writeFileSync(join(directory, 'large.txt'), 'x'.repeat(1_000_000));
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    const names = Array.from({ length: 3000 }, (_, index) =>
        index % 1000 === 0 ? 'HEAD:./large.txt' : 'HEAD:./there-is-no-file-with-this-name.txt',
    );
    const { contents } = await readGitObjects(directory, names);
    assert.deepEqual(contents.flatMap((content) => content?.length ?? []), [1_000_000, 1_000_000, 1_000_000]);
    // Makes git write a warning for each name
    git('update-ref', 'refs/heads/HEAD', 'HEAD');
    assert.deepEqual(await readGitObjects(directory, names, { timeoutMs: 20_000 }).then(({ contents: { length } }) => length), 3000);
});

test('git: reading files does not run what the repository configures', { skip: !isUnix }, async (context) => {
    const { directory, git } = setUp(context);
    const trace = join(directory, 'trace');
    writeFileSync(join(directory, '.gitattributes'), '*.txt filter=spy diff=spy text\n');
    writeFileSync(join(directory, 'a.txt'), 'a\n');
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    for (const key of ['filter.spy.smudge', 'filter.spy.clean', 'filter.spy.process', 'diff.spy.textconv', 'core.fsmonitor']) {
        git('config', key, `touch '${trace}'; cat`);
    }
    assert.deepEqual((await readGitObjects(directory, ['HEAD:./a.txt'])).contents, [Buffer.from('a\n')]);
    assert.ok(!existsSync(trace));
});

test('git: files missing in a partial clone are not downloaded', { skip: !isUnix }, async (context) => {
    const { directory, git } = setUp(context);
    const trace = join(directory, 'trace');
    git('init', 'origin');
    const origin = join(directory, 'origin');
    writeFileSync(join(origin, 'a.txt'), 'old\n');
    git('-C', 'origin', 'config', 'uploadpack.allowFilter', 'true');
    git('-C', 'origin', 'add', '.');
    git('-C', 'origin', 'commit', '-m', 'Add');
    writeFileSync(join(origin, 'a.txt'), 'new\n');
    git('-C', 'origin', 'commit', '-am', 'Change');
    git('clone', '--filter=blob:none', pathToFileURL(origin).href, 'clone');
    const clone = join(directory, 'clone');
    const readMissing = async (): Promise<void> => {
        const { result, contents } = await readGitObjects(clone, ['HEAD^:./a.txt']);
        assert.equal(result.status === 'finished' && result.exitCode, 128);
        assert.deepEqual(contents, []);
        assert.ok(!existsSync(trace));
        assert.deepEqual((await readGitObjects(clone, ['HEAD:./a.txt'])).contents, [Buffer.from('new\n')], 'what is there can be read');
    };
    git('-C', 'clone', 'config', 'remote.origin.uploadpack', `touch '${trace}'; git-upload-pack`);
    await readMissing();
    // An alias can take the place of the program for an unknown protocol
    git('-C', 'clone', 'config', 'remote.origin.url', 'none::x');
    git('-C', 'clone', 'config', 'alias.remote-none', `!touch '${trace}'`);
    await readMissing();
    git('-C', 'clone', 'config', 'remote.origin.vcs', '\n');
    await readMissing();
});

test('git: failing git reads nothing', async (context) => {
    const { directory } = setUp(context);
    const { result, contents } = await readGitObjects(directory, ['HEAD:./a.txt']);
    assert.equal(result.status === 'finished' && result.exitCode, 128);
    assert.deepEqual(contents, []);
    assert.deepEqual(parseGitObjects(Buffer.from('HEAD:./a.txt mis')), [undefined], 'cut off');
});

test('git: locates files that do not exist', (context) => {
    const { directory } = setUp(context);
    assert.deepEqual(locateForGit(join(directory, 'gone', 'too', 'a.txt')), { directory, relativePath: 'gone/too/a.txt' });
    if (isUnix) {
        assert.equal(locateForGit(join(directory, 'a\\b.txt')).relativePath, 'a\\b.txt', 'a file name may contain backslashes');
    }
});
