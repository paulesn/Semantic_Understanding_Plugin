import * as vscode from 'vscode';
import { hasSameLines, textVersion, type TextVersion } from '../../core/changes/textVersion.ts';
import { describeObstacle, findBranchPoint, readFormerVersion } from '../../core/git/formerVersions.ts';
import type { LanguageSupport } from '../../core/lang/languageSupport.ts';
import type { AnalysisService } from '../../services.ts';
import { decodeFromGit } from '../gitText.ts';

/** What the text of a document can be compared with, or an `obstacle` to tell the user about. */
export type FormerText =
    | {
          readonly version: TextVersion;
          /** When that version was current, as the end of a sentence with "since". */
          readonly base: string;
      }
    | { readonly obstacle: string };

/**
 * Looks for the version of `document` that the user probably wants to compare it with: that of the last commit, or of the last
 * one shared with the main branch if the file was not touched since. Whoever has written the changes, such as an agent, may have
 * committed them already.
 */
export async function findFormerText(document: vscode.TextDocument, language: LanguageSupport, analysis: AnalysisService): Promise<FormerText> {
    const paths = analysis.gitPaths(document.uri);
    if (paths === undefined) {
        return { obstacle: 'Git is only used for files in trusted workspaces.' };
    }
    const text = normalized(document.getText());
    const linesOf = (version: string): TextVersion => textVersion(version.split('\n'), [], language.commentSyntax);
    const isDifferent = (version: string): boolean => version !== text && !hasSameLines(linesOf(version), linesOf(text));
    const prepare = async (version: string, base: string): Promise<FormerText> => {
        const former = await analysis.analyzeOther(document, version);
        return former === undefined
            ? { obstacle: 'The former version could not be analyzed.' }
            : { version: textVersion(former.lines, former.blocks, language.commentSyntax), base };
    };

    const last = await readFormerVersion(paths);
    if (last.status !== 'found') {
        return { obstacle: describeObstacle(last) };
    }
    const committed = normalized(await decodeFromGit(last.content, document));
    if (isDifferent(committed)) {
        return prepare(committed, 'the last commit');
    }
    const nothing = 'No code or comment has changed since the last commit';
    const branch = await findBranchPoint(paths[0]);
    if (branch.status === 'none') {
        return { obstacle: `${nothing}. ${branch.explanation}`.trimEnd() };
    }
    const shared = await readFormerVersion(paths, branch.commit);
    if (shared.status === 'found') {
        const original = normalized(await decodeFromGit(shared.content, document));
        return isDifferent(original) ? prepare(original, `the last commit shared with ${branch.mainBranch}`) : { obstacle: `${nothing} shared with ${branch.mainBranch}.` };
    }
    return shared.status === 'new'
        ? { obstacle: `${nothing}, and all of this file is new since the last commit shared with ${branch.mainBranch}.` }
        : { obstacle: `${nothing}. The version shared with ${branch.mainBranch} could not be read.` };
}

function normalized(text: string): string {
    return text.replace(/\r\n?/g, '\n');
}
