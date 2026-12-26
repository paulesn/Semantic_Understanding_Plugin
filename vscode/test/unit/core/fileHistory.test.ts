import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test, type TestContext } from 'node:test';
import { pathToFileURL } from 'node:url';
import { parseFileLog } from '../../../src/core/git/fileHistory.ts';
import { listVersions } from '../../../src/core/git/formerVersions.ts';
import { readGitObjects } from '../../../src/core/git/objects.ts';
import { PARITY_ROOT } from '../paritySupport.ts';
import { createRepository, isUnix } from './repository.ts';

// The counterpart of `FileHistoryTest` in the JetBrains plugin

/** What git writes, and what has to be read from it. */
interface LogCase {
    /** What git writes, split at the null characters. */
    readonly log: readonly string[];
    readonly versions: readonly string[];
    readonly names: readonly string[];
}

const LOG_CASES = JSON.parse(readFileSync(join(PARITY_ROOT, 'history', 'log.json'), 'utf8')) as Record<string, LogCase>;

for (const [name, { log, versions, names }] of Object.entries(LOG_CASES)) {
    test(`output of git: ${name}`, () => {
        const actual = parseFileLog(log.join('\0'));
        assert.deepEqual(actual.versions.map(({ commit, time, blob }) => `${commit} ${time} ${blob}`), versions);
        assert.deepEqual([...actual.names], names);
    });
}

interface History {
    readonly directory: string;
    readonly git: (...args: readonly string[]) => void;
    /** Commits `content` as the file called `name` at the given time. */
    readonly commit: (name: string, content: string, time?: number) => void;
}

function createHistory(context: TestContext): History {
    const { directory, git } = createRepository(context);
    git('init', '--initial-branch=main');
    const commit = (name: string, content: string, time = 1000): void => {
        mkdirSync(dirname(join(directory, name)), { recursive: true });
        writeFileSync(join(directory, name), content);
        git('add', name);
        git('commit', '-m', 'Change', `--date=@${time} +0000`);
    };
    return { directory, git, commit };
}

/** Content of each version of the first of `paths`, with its time unless that is 1000. Without duplicates and in alphabetical order. */
async function contentsOf(directory: string, ...paths: readonly [string, ...string[]]): Promise<string> {
    const [path, ...formerPaths] = paths;
    const history = await listVersions([join(directory, path), ...formerPaths.map((name) => join(directory, name))]);
    assert.equal(history.status, 'found', JSON.stringify(history));
    const versions = history.status === 'found' ? history.versions : [];
    const contents = await Promise.all(
        versions.map(async ({ blob, time }) => {
            const [content] = (await readGitObjects(directory, [blob])).contents;
            return `${content?.toString().split('\n').at(-1) ?? '?'}${time === 1000 ? '' : `@${time}`}`;
        }),
    );
    return [...new Set(contents)].sort().join(' ');
}

/** Lines that let git recognize a file under another name, with `version` at the end. */
const versionOf = (version: string): string => `${Array.from({ length: 20 }, (_, index) => `line ${index}`).join('\n')}\n${version}`;

test('file history: files that were renamed, also without git knowing', async (context) => {
    const { directory, git, commit } = createHistory(context);
    commit('[a].ts', versionOf('1'));
    commit('a.ts', 'another file');
    commit('[a].ts', versionOf('2'));
    mkdirSync(join(directory, 'src'));
    git('mv', '[a].ts', 'src/ü b.ts');
    commit('src/ü b.ts', versionOf('3'));
    assert.equal(await contentsOf(directory, 'src/ü b.ts'), '1 2 3');
    renameSync(join(directory, 'src'), join(directory, 'lib'));
    renameSync(join(directory, 'lib', 'ü b.ts'), join(directory, 'lib', 'c.ts'));
    assert.equal(await contentsOf(directory, 'lib/c.ts'), '');
    assert.equal(await contentsOf(directory, 'lib/c.ts', 'lib/ü b.ts', 'src/ü b.ts'), '1 2 3');
});

test('file history: branches that did not know the new name yet', async (context) => {
    const { directory, git, commit } = createHistory(context);
    commit('a.ts', versionOf('1'));
    git('checkout', '-b', 'side');
    commit('other.ts', 'x');
    git('checkout', 'main');
    git('mv', 'a.ts', 'b.ts');
    commit('b.ts', versionOf('2'));
    commit('b.ts', versionOf('3'));
    git('merge', '--no-edit', 'side');
    git('commit', '--amend', '--no-edit', '--date=@1000 +0000');
    commit('b.ts', versionOf('4'));
    assert.equal(await contentsOf(directory, 'b.ts'), '1 2 3 4');

    // The result of a merge may be neither of both versions
    git('checkout', '-b', 'topic');
    commit('b.ts', versionOf('5'));
    git('checkout', 'main');
    commit('b.ts', versionOf('6'));
    git('merge', '--no-commit', '--strategy=ours', 'topic');
    commit('b.ts', versionOf('7'));
    assert.equal(await contentsOf(directory, 'b.ts'), '1 2 3 4 5 6 7');
});

test('file history: branches with edits under several former names', async (context) => {
    const { directory, git, commit } = createHistory(context);
    const merge = (branch: string): void => {
        git('merge', '--no-edit', '--strategy=ours', branch);
        git('commit', '--amend', '--no-edit', '--date=@1000 +0000');
    };
    ['one', 'two', 'three'].forEach((name) => mkdirSync(join(directory, name)));
    commit('one/a.ts', versionOf('1'));
    git('branch', 'first');
    git('mv', 'one/a.ts', 'two/b.ts');
    commit('two/b.ts', versionOf('2'));
    git('branch', 'second');
    git('mv', 'two/b.ts', 'three/c.ts');
    commit('three/c.ts', versionOf('3'));
    git('checkout', 'first');
    commit('one/a.ts', versionOf('4'));
    git('checkout', 'main');
    merge('first');
    git('checkout', 'second');
    commit('two/b.ts', versionOf('5'));
    git('checkout', 'main');
    merge('second');
    assert.equal(await contentsOf(directory, 'three/c.ts'), '1 2 3 4 5');
});

test('file history: does not depend on settings', async (context) => {
    const { directory, git, commit } = createHistory(context);
    commit('a.ts', versionOf('1'));
    git('checkout', '-b', 'side');
    commit('a.ts', versionOf('2'));
    git('checkout', 'main');
    git('merge', '--no-ff', '--no-commit', 'side');
    commit('a.ts', versionOf('3'));
    mkdirSync(join(directory, 'moved'));
    git('mv', 'a.ts', 'moved/b.ts');
    commit('moved/b.ts', versionOf('4'));
    const settings = {
        'log.showRoot': 'false',
        'log.diffMerges': 'off',
        'diff.relative': 'true',
        'diff.orderFile': '/missing',
        'diff.renames': 'false',
        'i18n.logOutputEncoding': 'UTF-16',
        'color.ui': 'always',
        'format.pretty': 'oneline',
        'log.date': 'relative',
    };
    Object.entries(settings).forEach(([name, value]) => git('config', name, value));
    assert.equal(await contentsOf(directory, 'moved/b.ts'), '1 2 3 4');
});

test('file history: starts no program that the repository chooses', { skip: !isUnix }, async (context) => {
    const { directory, git, commit } = createHistory(context);
    const marker = join(directory, 'executed');
    const program = join(directory, 'program');
    // Pretends to sign something
    writeFileSync(program, `#!/bin/sh\ncat > /dev/null\ntouch '${marker}'\necho '[GNUPG:] SIG_CREATED ' >&2\nprintf -- '-----BEGIN PGP SIGNATURE-----\\n\\nx\\n-----END PGP SIGNATURE-----\\n'\n`);
    chmodSync(program, 0o755);
    git('config', 'gpg.program', program);
    commit('a.ts', versionOf('1'));
    git('commit', '--amend', '--no-edit', '-S');
    for (const name of ['core.fsmonitor', 'core.pager', 'diff.external', 'diff.x.command', 'diff.x.textconv', 'filter.x.clean', 'filter.x.smudge']) {
        git('config', name, program);
    }
    git('config', 'pager.log', 'true');
    git('config', 'log.showSignature', 'true');
    writeFileSync(join(directory, '.gitattributes'), '*.ts diff=x filter=x\n');
    rmSync(marker);
    assert.equal(await contentsOf(directory, 'a.ts'), '1');
    assert.equal(existsSync(marker), false);
    git('log');
    assert.equal(existsSync(marker), true, 'the trap must work');
});

test('file history: what can be read of a partial clone', { skip: !isUnix }, async (context) => {
    const { directory, git, commit } = createHistory(context);
    commit('b.ts', 'another file');
    commit('a.ts', versionOf('1'));
    commit('a.ts', versionOf('2'));
    commit('a.ts', versionOf('3'));
    git('config', 'uploadpack.allowFilter', 'true');
    git('clone', '--filter=blob:none', pathToFileURL(directory).href, 'blobless');
    // The one checked out is there
    assert.equal(await contentsOf(join(directory, 'blobless'), 'a.ts'), '3 ?');
    git('clone', '--filter=tree:0', '--no-checkout', pathToFileURL(directory).href, 'treeless');
    const history = await listVersions([join(directory, 'treeless', 'a.ts')]);
    assert.deepEqual(history, { status: 'failed', reason: 'parts of the repository were not downloaded yet' });
});

test('file history: all versions of a file that was changed very often', async (context) => {
    const { directory } = createHistory(context);
    const commits = Array.from({ length: 1200 }, (_, index) => `commit refs/heads/main\ncommitter T <t@example.com> ${index + 1} +0000\ndata 0\nM 644 inline a.ts\ndata ${String(index).length}\n${index}\n`);
    execFileSync('git', ['fast-import', '--quiet'], { cwd: directory, input: commits.join('') });
    const history = await listVersions([join(directory, 'a.ts')]);
    assert.deepEqual(history.status === 'found' && new Set(history.versions.map(({ time }) => time)).size, 1200);
});

test('file history: says if git has taken too long', { skip: !isUnix }, async (context) => {
    const { directory, git, commit } = createHistory(context);
    commit('a.ts', versionOf('1'));
    const slow = join(directory, 'slow');
    mkdirSync(slow);
    const { PATH } = process.env;
    context.after(() => (process.env['PATH'] = PATH));
    const real = execFileSync('which', ['git'], { encoding: 'utf8' }).trim();
    // Only looking for former names takes long
    writeFileSync(join(slow, 'git'), `#!/bin/sh\ncase "$*" in *--follow*) exec sleep 30;; esac\nexec '${real}' "$@"\n`, { mode: 0o755 });
    process.env['PATH'] = `${slow}:${PATH}`;
    const history = await listVersions([join(directory, 'a.ts')], { timeoutMs: 500 });
    process.env['PATH'] = PATH;
    git('status');
    assert.deepEqual(history.status === 'found' && [history.versions.length, history.isComplete], [1, false]);
});

test('file history: nothing to be told', async (context) => {
    const { directory, git } = createRepository(context);
    writeFileSync(join(directory, 'a.ts'), 'x');
    assert.deepEqual(await listVersions([join(directory, 'a.ts')]), { status: 'found', versions: [], isComplete: true });
    git('init');
    assert.deepEqual(await listVersions([join(directory, 'a.ts')]), { status: 'found', versions: [], isComplete: true });
    git('commit', '--allow-empty', '-m', 'Start');
    assert.deepEqual(await listVersions([join(directory, 'a.ts')]), { status: 'found', versions: [], isComplete: true });
    writeFileSync(join(directory, '.git', 'config'), '[core');
    const failure = await listVersions([join(directory, 'a.ts')]);
    assert.match(failure.status === 'failed' ? failure.reason : '', /^bad config line/);
    const aborted = await listVersions([join(directory, 'a.ts')], { signal: AbortSignal.abort() });
    assert.equal(aborted.status, 'failed');
});
