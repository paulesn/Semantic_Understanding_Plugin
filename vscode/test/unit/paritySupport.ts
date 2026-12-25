import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { extractBlocks, type Extraction } from '../../src/core/blocks/extraction.ts';
import type { SemanticBlock } from '../../src/core/blocks/models.ts';
import { compareExitPoints } from '../../src/core/exits/grouping.ts';
import { blockBodyHash, identityKeys } from '../../src/core/freshness/hasher.ts';
import type { ExtractionContext, LanguageSupport } from '../../src/core/lang/languageSupport.ts';
import { ParsedSource } from '../../src/core/source.ts';
import { extractInlineComments, type SyntaxAtOffset } from '../../src/core/split/inlineComments.ts';
import { extensionOf } from '../../src/languages/registry.ts';
import { GrammarLoader } from '../../src/languages/treeSitter.ts';

/** Golden files shared with the JetBrains plugin, one directory per language. */
export const PARITY_ROOT = join(import.meta.dirname, '..', '..', '..', 'testdata', 'parity');

const GRAMMARS = join(import.meta.dirname, '..', '..', 'dist', 'grammars');
const grammarLoader = new GrammarLoader(GRAMMARS);

/** The part of a golden file describing one block. */
export interface GoldenBlock {
    readonly startLine: number;
    readonly endLine: number;
    readonly kind: string;
    readonly summary: string;
    readonly description: string;
    readonly explicit: boolean;
    readonly template: string;
    readonly header?: string;
    readonly symbolName?: string;
    readonly insertionLine?: number;
    readonly docLines?: readonly [number, number];
    readonly annotations: readonly string[];
    readonly details: readonly string[];
    readonly identityKey: string;
    readonly bodyHash: string;
}

/** Content of a golden file. */
export interface GoldenFile {
    readonly language: string;
    readonly blocks: readonly GoldenBlock[];
    readonly exitPoints: readonly { readonly line: number; readonly kind: string; readonly label: string }[];
    readonly inlineComments: readonly { readonly line: number; readonly text: string; readonly standalone: boolean }[];
}

/** A source file with the output both products must produce for it. */
export interface Fixture {
    readonly fileName: string;
    readonly text: string;
    readonly golden: GoldenFile;
}

/** Reads the golden sources of a language, sorted by name. */
export function readFixtures(languageId: string): Fixture[] {
    const directory = join(PARITY_ROOT, languageId);
    return readdirSync(directory)
        .filter((name) => !name.endsWith('.expected.json'))
        .sort()
        .map((fileName) => ({
            fileName,
            text: readFileSync(join(directory, fileName), 'utf8'),
            golden: JSON.parse(readFileSync(join(directory, `${fileName.replace(/\.[^.]+$/, '')}.expected.json`), 'utf8')) as GoldenFile,
        }));
}

/** Parses `text` like the extension does. The syntax tree lives as long as the test process. */
export async function parseSource(language: LanguageSupport, fileName: string, text: string): Promise<ParsedSource> {
    const normalized = text.replace(/\r\n?/g, '\n');
    const grammar = language.grammarFor(extensionOf(fileName));
    if (grammar !== undefined) {
        requireGrammars();
    }
    const grammarText = language.toGrammarText?.(normalized) ?? normalized;
    return new ParsedSource(normalized, grammar && (await grammarLoader.parse(grammar, grammarText)));
}

/** Finds the blocks of `text` like the extension does. Fails if the language does not cope with it. */
export async function extractLikeEditor(language: LanguageSupport, fileName: string, text: string): Promise<Extraction> {
    requireGrammars();
    return extractBlocks(text, {
        language,
        grammar: language.grammarFor(extensionOf(fileName)),
        context: extractionContext(language, fileName),
        recognizeRegions: true,
        parse: (grammar, grammarText) => grammarLoader.parse(grammar, grammarText),
        onError: (step, error) => {
            throw new Error(`${step} of ${fileName} failed`, { cause: error });
        },
    });
}

function requireGrammars(): void {
    if (!existsSync(GRAMMARS)) {
        throw new Error('The tree-sitter grammars are missing. Run `npm run build` first.');
    }
}

/** Gives an extractor access to the files next to a golden source. */
export function extractionContext(language: LanguageSupport, fileName: string): ExtractionContext {
    return {
        fileName,
        readRelative: (relativePath) => {
            const path = join(PARITY_ROOT, language.id, relativePath);
            return existsSync(path) ? readFileSync(path, 'utf8') : undefined;
        },
    };
}

/** Comment syntax in effect at each offset of `source`, for languages mixing several. */
export function syntaxResolver(language: LanguageSupport, source: ParsedSource): SyntaxAtOffset {
    return (offset) => language.commentSyntaxAt?.(source, offset) ?? language.commentSyntax;
}

/**
 * Describes everything both products must agree on for one file, in the format of the golden files. The counterpart in the
 * JetBrains plugin is `ParityFixtures.describe`.
 */
export async function describeForParity(language: LanguageSupport, fileName: string, text: string): Promise<GoldenFile> {
    const { source, blocks } = await extractLikeEditor(language, fileName, text);
    const syntax = language.commentSyntax;
    const keys = identityKeys(fileName, blocks);
    return {
        language: language.id,
        blocks: blocks.map((block, index) => ({
            ...describeBlock(block),
            identityKey: keys[index] ?? '',
            bodyHash: blockBodyHash(block, source.lines, syntax),
        })),
        exitPoints: language
            .findExitPoints(source)
            .sort(compareExitPoints)
            .map(({ line, kind, label }) => ({ line, kind, label })),
        inlineComments: extractInlineComments(source, syntax, {
            includeStandalone: true,
            syntaxAt: syntaxResolver(language, source),
        }).map(({ line, text: comment, isStandalone }) => ({ line, text: comment, standalone: isStandalone })),
    };
}

/** The properties of a block recorded in golden files, leaving out those that are not set. */
export function describeBlock(block: SemanticBlock): Omit<GoldenBlock, 'identityKey' | 'bodyHash'> {
    const { header, symbolName, insertionLine, docLines } = block;
    return {
        startLine: block.startLine,
        endLine: block.endLine,
        kind: block.kind,
        summary: block.summary,
        description: block.description,
        explicit: block.hasExplicitDescription,
        template: block.commentTemplate,
        ...(header !== undefined && { header }),
        ...(symbolName !== undefined && { symbolName }),
        ...(insertionLine !== undefined && { insertionLine }),
        ...(docLines !== undefined && { docLines: [docLines.start, docLines.end] as const }),
        annotations: block.rawAnnotations,
        details: block.details,
    };
}
