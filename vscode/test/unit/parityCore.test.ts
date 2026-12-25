import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newBlock, type CommentTemplate, type SemanticBlock, type SemanticBlockKind } from '../../src/core/blocks/models.ts';
import { parseVirtualBlocks } from '../../src/core/blocks/parser.ts';
import { blockBodyHash, identityKeys } from '../../src/core/freshness/hasher.ts';
import { LANGUAGES } from '../../src/languages/registry.ts';
import { describeBlock, describeForParity, type GoldenBlock, readFixtures } from './paritySupport.ts';
import { SourceText } from '../../src/core/source.ts';

// Checks the language-independent part of the golden files on its own, so that a mismatch found by parity.test.ts can be
// attributed to either the core or a language.

for (const language of LANGUAGES) {
    for (const { fileName, text, golden } of readFixtures(language.id)) {
        const source = new SourceText(text);
        const goldenBlocks = golden.blocks.map(toBlock);

        test(`${language.id}: ${fileName}: keys and hashes of the golden blocks`, () => {
            assert.deepEqual(identityKeys(fileName, goldenBlocks), golden.blocks.map((block) => block.identityKey));
            assert.deepEqual(
                goldenBlocks.map((block) => blockBodyHash(block, source.lines, language.commentSyntax)),
                golden.blocks.map((block) => block.bodyHash),
            );
        });

        test(`${language.id}: ${fileName}: comment-delimited blocks`, () => {
            const expected = goldenBlocks.filter((block) => isMarkerLine(source.line(block.startLine)));
            assert.deepEqual(
                parseVirtualBlocks(source, language.commentSyntax).map(describeBlock),
                expected.map(describeBlock),
            );
        });

        // Which delimiters start a comment depends on the syntax tree in languages mixing several
        const needsLanguage = language.commentSyntax.alternates.length > 0 && language.commentSyntaxAt === undefined;
        test(`${language.id}: ${fileName}: inline comments`, { skip: needsLanguage }, async () => {
            assert.deepEqual((await describeForParity(language, fileName, text)).inlineComments, golden.inlineComments);
        });
    }
}

function toBlock(golden: GoldenBlock): SemanticBlock {
    const { startLine, endLine, summary, description, header, symbolName, insertionLine, docLines } = golden;
    return newBlock({
        startLine,
        endLine,
        summary,
        description,
        kind: golden.kind as SemanticBlockKind,
        hasExplicitDescription: golden.explicit,
        commentTemplate: golden.template as CommentTemplate,
        rawAnnotations: golden.annotations,
        details: golden.details,
        ...(header !== undefined && { header }),
        ...(symbolName !== undefined && { symbolName }),
        ...(insertionLine !== undefined && { insertionLine }),
        ...(docLines !== undefined && { docLines: { start: docLines[0], end: docLines[1] } }),
    });
}

function isMarkerLine(line: string): boolean {
    return /^\s*(?:\/\/|#|\{\/\*)\s*(?:@step\b|#?region\b)/.test(line);
}
