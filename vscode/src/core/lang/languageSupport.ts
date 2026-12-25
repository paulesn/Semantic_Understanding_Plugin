import type { SemanticBlock } from '../blocks/models.ts';
import type { ExitPoint } from '../exits/models.ts';
import type { ParsedSource } from '../source.ts';
import type { CommentSyntax } from './commentSyntax.ts';

/** Tree-sitter grammars shipped in `dist/grammars`. */
export type GrammarName = 'rust' | 'java' | 'kotlin' | 'python' | 'typescript' | 'tsx';

/** Half-open offset range into the normalized source text. */
export interface OffsetRange {
    readonly start: number;
    readonly end: number;
}

/** Everything a language contributes; the counterpart of the JetBrains `SemanticLanguageSupport` SPI. */
export interface LanguageSupport {
    /** Same identifier as the JetBrains module, e.g. `rust` or `tsjs`. */
    readonly id: string;
    /** Name used in the UI and in LLM prompts. */
    readonly displayName: string;
    /** Markdown code fence tag used in LLM prompts. */
    readonly fenceTag: string;
    /** Lowercase file extensions without the dot. */
    readonly fileExtensions: readonly string[];
    /** VS Code language identifiers handled in addition to the file extensions. */
    readonly languageIds: readonly string[];
    readonly commentSyntax: CommentSyntax;
    /** Grammar parsing files with `extension`, or `undefined` for text-based languages. */
    grammarFor(extension: string): GrammarName | undefined;
    /** Rewrites source at equal length so that the grammar understands it. The syntax tree then stems from this text. */
    toGrammarText?(text: string): string;
    extractBlocks(source: ParsedSource, context?: ExtractionContext): SemanticBlock[];
    findExitPoints(source: ParsedSource): ExitPoint[];
    /** Syntax for markers inserted at `offset`; languages mixing several syntaxes override this. */
    commentSyntaxAt?(source: ParsedSource, offset: number): CommentSyntax;
    /** Occurrences of the symbol at `offset`, or `null` to fall back to generic resolution. */
    findRelatedOccurrences?(source: ParsedSource, offset: number): OffsetRange[] | null;
}

/** Access to neighbouring files, needed e.g. to read documentation from C++ headers. */
export interface ExtractionContext {
    readonly fileName: string;
    /** Returns the text of a file relative to the analyzed file, or `undefined` when it does not exist. */
    readRelative(relativePath: string): string | undefined;
}
