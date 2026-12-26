import assert from 'node:assert/strict';
import { existsSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { type BranchPoint, describeObstacle, findBranchPoint, readFormerVersion } from '../../../src/core/git/formerVersions.ts';
import { runGit } from '../../../src/core/git/runGit.ts';
import { createRepository, isUnix } from './repository.ts';

/** What git knows about the file at `path`, as its text or the reason why there is none. */
async function read([path, ...formerPaths]: readonly [string, ...string[]], commit?: string): Promise<string> {
    const version = await readFormerVersion([path, ...formerPaths], commit);
    if (version.status === 'found') {
        return Buffer.from(version.content).toString('utf8');
    }
    return version.status === 'failed' ? `failed: ${version.reason}` : version.status;
}

test('former versions: the last commit counts, not what is staged', async (context) => {
    const { directory, git } = createRepository(context);
    const path = join(directory, 'src', 'a file [1].ts');
    mkdirSync(dirname(path));
    writeFileSync(path, 'one\r\ntwo');
    git('init');
    assert.equal(await read([path]), 'noCommit');
    git('add', '.');
    assert.equal(await read([path]), 'noCommit');
    git('commit', '-m', 'Add');
    writeFileSync(path, 'three');
    git('add', '.');
    writeFileSync(path, 'four');
    assert.equal(await read([path]), 'one\r\ntwo');

    git('checkout', '--detach');
    assert.equal(await read([path]), 'one\r\ntwo');
    // Not only the file is gone, but its directory as well
    rmSync(dirname(path), { recursive: true });
    assert.equal(await read([path]), 'one\r\ntwo');
});

test('former versions: tells why there is none', async (context) => {
    const { directory, git } = createRepository(context);
    const path = join(directory, 'new.ts');
    writeFileSync(path, 'new');
    assert.equal(await read([path]), 'noRepository');
    git('init');
    git('commit', '--allow-empty', '-m', 'Start');
    assert.equal(await read([path]), 'new');
    writeFileSync(join(directory, '.git', 'config'), '[core');
    assert.match(await read([path]), /^failed: bad config line \d+ in file /);

    const searchPath = process.env['PATH'];
    try {
        process.env['PATH'] = directory;
        assert.equal(await read([path]), 'noGit');
        rmSync(join(directory, '.git'), { recursive: true });
        assert.equal(await read([path]), 'noRepository');
    } finally {
        process.env['PATH'] = searchPath;
    }
    assert.equal(describeObstacle({ status: 'failed', reason: 'it took too long' }), 'Git could not read the last commit: it took too long.');
});

test('former versions: follows files that were renamed since', async (context) => {
    const { directory, git } = createRepository(context);
    const [now, before, first] = ['c.ts', 'b.ts', 'old/a.ts'].map((name) => join(directory, name));
    assert.ok(now !== undefined && before !== undefined && first !== undefined);
    mkdirSync(dirname(first));
    writeFileSync(first, 'text');
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    rmSync(dirname(first), { recursive: true });
    writeFileSync(now, 'text');
    assert.equal(await read([now]), 'new');
    assert.equal(await read([now, before, first]), 'text');
});

test('former versions: says that a file missing in a partial clone cannot be read', { skip: !isUnix }, async (context) => {
    const { directory, git } = createRepository(context);
    writeFileSync(join(directory, 'a.ts'), 'text');
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    git('config', 'uploadpack.allowFilter', 'true');
    const clone = join(directory, 'clone');
    git('clone', '--no-checkout', '--filter=blob:none', `file://${directory}`, clone);
    assert.match(await read([join(clone, 'a.ts')]), /^failed: /);
});

/** Creates a commit with an empty file called `name` and returns its hash. */
async function commitFile(directory: string, git: (...args: readonly string[]) => void, name: string): Promise<string> {
    writeFileSync(join(directory, name), '');
    git('add', '.');
    git('commit', '-m', name);
    const result = await runGit(directory, ['rev-parse', 'HEAD']);
    return result.status === 'finished' ? result.output.toString().trim() : '';
}

const none = (explanation: string): BranchPoint => ({ status: 'none', explanation });

test('branch point: where the branch has left the main one', async (context) => {
    const { directory, git } = createRepository(context);
    const path = join(directory, 'a.ts');
    const pointOf = async (): Promise<unknown> => findBranchPoint(path);
    assert.deepEqual(await pointOf(), none('Git could not read the main branch.'), 'no repository');
    git('init', '--initial-branch=master');
    assert.deepEqual(await pointOf(), none('There is no main branch to compare with.'), 'no commit');
    const first = await commitFile(directory, git, 'a.ts');
    assert.deepEqual(await pointOf(), none(''), 'the main branch itself');

    git('checkout', '-b', 'feature');
    assert.deepEqual(await pointOf(), { status: 'found', commit: first, mainBranch: 'master' });
    await commitFile(directory, git, 'b.ts');
    git('checkout', 'master');
    await commitFile(directory, git, 'c.ts');
    git('checkout', 'feature');
    assert.deepEqual(await pointOf(), { status: 'found', commit: first, mainBranch: 'master' });
    git('checkout', '--detach');
    assert.deepEqual(await pointOf(), { status: 'found', commit: first, mainBranch: 'master' });

    git('checkout', 'feature');
    git('branch', 'main/old', 'feature');
    assert.deepEqual(await pointOf(), { status: 'found', commit: first, mainBranch: 'master' }, 'a branch that only begins like the main one');
    git('checkout', 'master');
    git('merge', '-m', 'Merge', 'feature');
    git('checkout', 'feature');
    const merged = await runGit(directory, ['rev-parse', 'HEAD']);
    const last = merged.status === 'finished' ? merged.output.toString().trim() : '';
    assert.deepEqual(await pointOf(), { status: 'found', commit: last, mainBranch: 'master' }, 'merged');
    await commitFile(directory, git, 'e.ts');
    assert.deepEqual(await pointOf(), { status: 'found', commit: last, mainBranch: 'master' }, 'continued after merging');
    git('checkout', '--orphan', 'other');
    await commitFile(directory, git, 'd.ts');
    assert.deepEqual(await pointOf(), none('No commit shared with master was found.'));
});

test('branch point: the remote repository decides on the main branch', async (context) => {
    const { directory, git } = createRepository(context);
    const path = join(directory, 'a.ts');
    git('init', '--initial-branch=main');
    const first = await commitFile(directory, git, 'a.ts');
    git('checkout', '-b', 'develop');
    const second = await commitFile(directory, git, 'b.ts');
    git('update-ref', 'refs/remotes/origin/develop', second);
    git('checkout', '-b', 'feature');
    await commitFile(directory, git, 'c.ts');
    assert.deepEqual(await findBranchPoint(path), { status: 'found', commit: first, mainBranch: 'main' });
    git('symbolic-ref', 'refs/remotes/origin/HEAD', 'refs/remotes/origin/develop');
    assert.deepEqual(await findBranchPoint(path), { status: 'found', commit: second, mainBranch: 'develop' });

    // Either of the two may be behind
    git('update-ref', 'refs/remotes/origin/develop', first);
    assert.deepEqual(await findBranchPoint(path), { status: 'found', commit: second, mainBranch: 'develop' });
    git('update-ref', 'refs/remotes/origin/develop', second);
    git('branch', '-f', 'develop', first);
    assert.deepEqual(await findBranchPoint(path), { status: 'found', commit: second, mainBranch: 'develop' });
    git('branch', '-D', 'develop');
    assert.deepEqual(await findBranchPoint(path), { status: 'found', commit: second, mainBranch: 'develop' });

    git('checkout', '-b', 'develop', second);
    assert.deepEqual(await findBranchPoint(path), none(''), 'the main branch itself');
});

test('former versions: a file whose content is lost is not new', { skip: !isUnix }, async (context) => {
    const { directory, git } = createRepository(context);
    const path = join(directory, 'a.ts');
    writeFileSync(path, 'text');
    writeFileSync(join(directory, 'new\nline.ts'), 'text 2');
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    assert.match(await read([join(directory, 'new\nline.ts')]), /^failed: /);
    assert.equal(await read([join(directory, '[a].ts')]), 'new', 'the name is no pattern');
    const blob = await runGit(directory, ['rev-parse', 'HEAD:./a.ts']);
    assert.equal(blob.status, 'finished');
    const hash = blob.status === 'finished' ? blob.output.toString().trim() : '';
    rmSync(join(directory, '.git', 'objects', hash.slice(0, 2), hash.slice(2)));
    assert.equal(await read([path]), 'failed: the file is missing in the repository');
    assert.equal(await read([join(directory, 'renamed.ts'), path]), 'failed: the file is missing in the repository');
    assert.equal(await read([join(directory, 'renamed.ts'), join(directory, 'gone', 'b.ts')]), 'new');
});

test('former versions: a repository that was moved is not taken for none', async (context) => {
    const { directory } = createRepository(context);
    const path = join(directory, 'a.ts');
    writeFileSync(path, 'text');
    writeFileSync(join(directory, '.git'), 'gitdir: /gone/worktrees/a\n');
    assert.match(await read([path]), /^failed: not a git repository: /);
});

test('former versions: what git has set for its editor does not matter', async (context) => {
    const { directory, git } = createRepository(context);
    const path = join(directory, 'src', 'a.ts');
    mkdirSync(dirname(path));
    writeFileSync(path, 'inner');
    writeFileSync(join(directory, 'a.ts'), 'outer');
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    try {
        process.env['GIT_DIR'] = join(directory, '.git');
        assert.equal(await read([path]), 'inner');
        process.env['GIT_WORK_TREE'] = '.';
        assert.equal(await read([path]), 'inner');
        process.env['GIT_WORK_TREE'] = directory;
        assert.equal(await read([path]), 'inner');
    } finally {
        delete process.env['GIT_DIR'];
        delete process.env['GIT_WORK_TREE'];
    }
});

test('former versions: nothing is downloaded or executed', { skip: !isUnix }, async (context) => {
    const { directory, git } = createRepository(context);
    writeFileSync(join(directory, 'a.ts'), 'text');
    git('init', '--initial-branch=main');
    git('add', '.');
    git('commit', '-m', 'Add');
    git('config', 'uploadpack.allowFilter', 'true');
    const clone = join(directory, 'clone');
    git('clone', '--filter=blob:none', `file://${directory}`, clone);
    const trace = join(directory, 'trace');
    git('-C', clone, 'config', 'remote.origin.uploadpack', `touch '${trace}'; git-upload-pack`);
    // Commits that are not there
    writeFileSync(join(clone, '.git', 'HEAD'), `${'1'.repeat(40)}\n`);
    writeFileSync(join(clone, '.git', 'refs', 'heads', 'main'), `${'2'.repeat(40)}\n`);
    assert.notEqual(await read([join(clone, 'a.ts')]), 'text');
    assert.equal((await findBranchPoint(join(clone, 'a.ts'))).status, 'none');
    assert.ok(!existsSync(trace));
});
