import { HASH_STYLE } from '../core/lang/commentSyntax.ts';
import type { LanguageSupport } from '../core/lang/languageSupport.ts';
import { findPythonExitPoints } from './python/exitPoints.ts';
import { extractPythonBlocks } from './python/extractor.ts';

/**
 * Rewrites indentation with tabs behind spaces. Python advances to the next multiple of eight columns at a tab, whereas the
 * grammar always adds eight and restarts at a form feed.
 */
function toGrammarText(text: string): string {
    return text.replace(/^[ \t]*\t/gm, (indentation) => {
        let tabs = 0;
        for (const [spaces] of indentation.matchAll(/ *\t/g)) {
            tabs += Math.floor((spaces.length - 1) / 8) + 1;
        }
        return '\f'.repeat(indentation.length - tabs) + '\t'.repeat(tabs);
    });
}

export const python: LanguageSupport = {
    id: 'python',
    displayName: 'Python',
    fenceTag: 'python',
    fileExtensions: ['py', 'pyi', 'pyw'],
    // Scripts without an extension are recognized by VS Code from their `#!/usr/bin/env python` line
    languageIds: ['python'],
    commentSyntax: HASH_STYLE,
    grammarFor: () => 'python',
    toGrammarText,
    extractBlocks: extractPythonBlocks,
    findExitPoints: findPythonExitPoints,
};
