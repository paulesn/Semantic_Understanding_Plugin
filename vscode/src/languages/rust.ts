import { RUST_STYLE } from '../core/lang/commentSyntax.ts';
import type { LanguageSupport } from '../core/lang/languageSupport.ts';
import { extractRustBlocks } from './rust/extractor.ts';
import { findRustExitPoints } from './rust/exitPoints.ts';

export const rust: LanguageSupport = {
    id: 'rust',
    displayName: 'Rust',
    fenceTag: 'rust',
    fileExtensions: ['rs'],
    languageIds: ['rust'],
    commentSyntax: RUST_STYLE,
    grammarFor: () => 'rust',
    extractBlocks: extractRustBlocks,
    findExitPoints: findRustExitPoints,
};
