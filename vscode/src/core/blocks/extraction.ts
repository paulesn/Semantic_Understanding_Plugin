import type { Tree } from 'web-tree-sitter';
import type { ExtractionContext, GrammarName, LanguageSupport } from '../lang/languageSupport.ts';
import { ParsedSource } from '../source.ts';
import { mergeBlocks } from './merger.ts';
import type { SemanticBlock } from './models.ts';
import { parseVirtualBlocks } from './parser.ts';

/** How to find the blocks of a text. */
export interface ExtractionOptions {
    readonly language: LanguageSupport;
    /** Grammar of the text, see `LanguageSupport.grammarFor`. */
    readonly grammar: GrammarName | undefined;
    /** Name of the file and access to the ones next to it. */
    readonly context: ExtractionContext;
    /** Whether `region` comments delimit blocks as well. */
    readonly recognizeRegions: boolean;
    readonly parse: (grammar: GrammarName, text: string) => Promise<Tree>;
    /** Is told when a part of the language does not cope with the text. The comment-delimited blocks are found nevertheless. */
    readonly onError: (step: 'parsing' | 'analysis', error: unknown) => void;
}

/** A text with its blocks. */
export interface Extraction {
    /** Has no syntax tree if the text could not be parsed. Otherwise, the caller owns the tree and must `delete()` it. */
    readonly source: ParsedSource;
    /** Merged comment-delimited and structural blocks, ordered by start line, then larger blocks first. */
    readonly blocks: readonly SemanticBlock[];
    /** Whether the language has coped with the text. Otherwise, the structural blocks are missing. */
    readonly isComplete: boolean;
}

/** Finds the blocks of `rawText`, be it that of an editor or another version of a file. Its line breaks do not matter. */
export async function extractBlocks(rawText: string, options: ExtractionOptions): Promise<Extraction> {
    const { language, grammar, context, recognizeRegions, parse, onError } = options;
    const text = rawText.replace(/\r\n?/g, '\n');
    let tree: Tree | undefined;
    if (grammar !== undefined) {
        try {
            tree = await parse(grammar, language.toGrammarText?.(text) ?? text);
        } catch (error) {
            onError('parsing', error);
        }
    }
    const source = new ParsedSource(text, tree);

    let blocks: readonly SemanticBlock[] = parseVirtualBlocks(source, language.commentSyntax, recognizeRegions);
    let isComplete = grammar === undefined || tree !== undefined;
    if (isComplete) {
        try {
            blocks = mergeBlocks(blocks, language.extractBlocks(source, context));
        } catch (error) {
            onError('analysis', error);
            isComplete = false;
        }
    }
    const isInFile = (block: SemanticBlock): boolean =>
        block.startLine >= 0 && block.endLine >= block.startLine && block.endLine < source.lines.length;
    return { source, blocks: blocks.filter(isInFile), isComplete };
}
