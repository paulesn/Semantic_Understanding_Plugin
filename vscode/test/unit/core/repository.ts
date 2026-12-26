import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { TestContext } from 'node:test';

export const isUnix = process.platform !== 'win32';

/** Creates an empty directory, and a function preparing it with git. */
export function createRepository(context: TestContext): { readonly directory: string; readonly git: (...args: readonly string[]) => void } {
    const directory = mkdtempSync(join(tmpdir(), 'semantic-git-'));
    context.after(() => rmSync(directory, { recursive: true, force: true }));
    const identity = ['-c', 'user.name=Test', '-c', 'user.email=test@example.com', '-c', 'commit.gpgsign=false'];
    // Whatever the developer has configured for all repositories
    const defaults = ['core.autocrlf=false', 'core.safecrlf=false', 'core.excludesFile=', 'core.hooksPath='].flatMap((value) => ['-c', value]);
    const git = (...args: readonly string[]): void =>
        void execFileSync('git', [...identity, ...defaults, ...args], { cwd: directory, stdio: 'ignore' });
    return { directory, git };
}
