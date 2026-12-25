import { JVM_STYLE } from '../core/lang/commentSyntax.ts';
import type { GrammarName, LanguageSupport } from '../core/lang/languageSupport.ts';
import { extractKotlinBlocks } from './kotlin/blockExtractor.ts';
import { findKotlinExitPoints } from './kotlin/exitPoints.ts';
import { grammarTextOf } from './kotlin/grammarText.ts';

export const kotlin: LanguageSupport = {
    id: 'kotlin',
    displayName: 'Kotlin',
    fenceTag: 'kotlin',
    fileExtensions: ['kt', 'kts'],
    languageIds: ['kotlin'],
    commentSyntax: JVM_STYLE,
    grammarFor: (_extension): GrammarName | undefined => 'kotlin',
    toGrammarText: (text) => grammarTextOf(text).text,
    extractBlocks: extractKotlinBlocks,
    findExitPoints: findKotlinExitPoints,
};
