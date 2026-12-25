import { JS_STYLE, JSX_STYLE } from '../core/lang/commentSyntax.ts';
import type { LanguageSupport } from '../core/lang/languageSupport.ts';
import { extractTsJsBlocks } from './tsjs/blockExtractor.ts';
import { findTsJsExitPoints } from './tsjs/exitPointFinder.ts';
import { isInJsxChildren } from './tsjs/jsxContext.ts';
import { syntaxTreeOf } from './tsjs/syntax.ts';

/** Extensions for which `<T>value` is a type assertion and not JSX. */
const TYPESCRIPT_ONLY: ReadonlySet<string> = new Set(['ts', 'mts', 'cts']);

/** TypeScript and JavaScript, including JSX. */
export const tsjs: LanguageSupport = {
    id: 'tsjs',
    displayName: 'TypeScript / JavaScript',
    fenceTag: 'tsx',
    fileExtensions: ['ts', 'tsx', 'js', 'jsx', 'mjs', 'cjs', 'mts', 'cts'],
    languageIds: ['typescript', 'typescriptreact', 'javascript', 'javascriptreact'],
    commentSyntax: JS_STYLE,
    grammarFor: (extension) => (TYPESCRIPT_ONLY.has(extension) ? 'typescript' : 'tsx'),
    extractBlocks: extractTsJsBlocks,
    findExitPoints: findTsJsExitPoints,
    // Between JSX tags only `{/* ... */}` is a comment; `//` would become text of the page
    commentSyntaxAt: (source, offset) => (isInJsxChildren(syntaxTreeOf(source), offset) ? JSX_STYLE : JS_STYLE),
};
