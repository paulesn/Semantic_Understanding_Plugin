import { JAVA_STYLE } from '../core/lang/commentSyntax.ts';
import type { GrammarName, LanguageSupport } from '../core/lang/languageSupport.ts';
import { extractJavaBlocks } from './java/blockExtractor.ts';
import { findJavaExitPoints } from './java/exitPoints.ts';

export const java: LanguageSupport = {
    id: 'java',
    displayName: 'Java',
    fenceTag: 'java',
    fileExtensions: ['java'],
    languageIds: ['java'],
    commentSyntax: JAVA_STYLE,
    grammarFor: (_extension): GrammarName | undefined => 'java',
    extractBlocks: extractJavaBlocks,
    findExitPoints: findJavaExitPoints,
};
