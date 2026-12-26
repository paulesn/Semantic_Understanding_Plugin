import { basename } from 'node:path';
import * as vscode from 'vscode';
import { type Baseline, findFormerBlock, type OutdatedBlock, versionsToSearch } from '../core/freshness/baseline.ts';
import { SEARCH_SECONDS, type SearchOutcome } from '../core/freshness/searchOutcome.ts';
import { listVersions } from '../core/git/formerVersions.ts';
import { readGitObjects } from '../core/git/objects.ts';
import { locateForGit } from '../core/git/runGit.ts';
import type { LanguageSupport } from '../core/lang/languageSupport.ts';
import type { AnalysisService } from '../services.ts';
import { decodeFromGit } from './gitText.ts';

/** What to look for. */
export interface FormerCodeQuery {
    readonly document: vscode.TextDocument;
    readonly language: LanguageSupport;
    readonly baseline: Baseline;
    readonly outdated: OutdatedBlock;
    readonly signal: AbortSignal;
    /** How long to read versions from the history. */
    readonly maxSeconds?: number;
}

/**
 * Looks for the code that an outdated description did match, first among the copies on this computer and then in the history.
 * Resolves to `undefined` if the search was aborted.
 */
export async function findFormerCode(analysis: AnalysisService, query: FormerCodeQuery): Promise<SearchOutcome | undefined> {
    const { document, language, baseline, outdated, signal, maxSeconds = SEARCH_SECONDS } = query;
    const copy = baseline.status === 'verified' ? await analysis.verifiedCode(document, outdated.key, baseline.bodyHash) : undefined;
    if (copy !== undefined) {
        return { status: 'found', code: copy, version: undefined };
    }
    const missing = { status: 'missing', searched: 0, unreadable: 0 } as const;
    const paths = analysis.gitPaths(document.uri);
    if (paths === undefined) {
        return {
            ...missing,
            obstacle: vscode.workspace.isTrusted ? 'nothing is recorded about files outside of the workspace' : 'Git is only used for files in trusted workspaces',
        };
    }
    const history = await listVersions(paths, { signal });
    if (signal.aborted) {
        return undefined;
    }
    const fileName = basename(document.uri.path);
    if (history.status === 'failed') {
        return { ...missing, obstacle: `Git could not read the history of ${fileName}: ${history.reason}` };
    }
    const versions = versionsToSearch(history.versions, baseline);
    const { directory } = locateForGit(paths[0]);
    let unreadable = 0;
    const deadline = Date.now() + maxSeconds * 1000;
    for (const [index, version] of versions.entries()) {
        if (Date.now() > deadline) {
            return { status: 'missing', unfinished: versions.length, searched: index - unreadable, unreadable };
        }
        const { contents } = await readGitObjects(directory, [version.blob], { signal });
        const [content] = contents;
        const former = content && (await analysis.analyzeOther(document, await decodeFromGit(content, document)));
        if (signal.aborted) {
            return undefined;
        }
        if (content === undefined) {
            unreadable++;
        }
        const block = former && findFormerBlock(former.lines, former.blocks, language.commentSyntax, baseline, outdated);
        if (former !== undefined && block !== undefined) {
            return { status: 'found', code: former.lines.slice(block.startLine, block.endLine + 1), version };
        }
    }
    if (!history.isComplete) {
        return { ...missing, obstacle: `Git has taken too long to find all versions of ${fileName}` };
    }
    return { status: 'missing', searched: versions.length - unreadable, unreadable };
}
