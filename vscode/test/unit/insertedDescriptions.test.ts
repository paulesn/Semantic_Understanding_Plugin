import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock } from '../../src/core/blocks/models.ts';
import { parseVirtualBlocks } from '../../src/core/blocks/parser.ts';
import { planDescription } from '../../src/core/edit/insertion.ts';
import type { LanguageSupport } from '../../src/core/lang/languageSupport.ts';
import { isDirectiveForCodeBelow } from '../../src/core/lang/toolDirectives.ts';
import type { ParsedSource } from '../../src/core/source.ts';
import { LANGUAGES } from '../../src/languages/registry.ts';
import { extractionContext, parseSource, readFixtures } from './paritySupport.ts';

const SUMMARY = 'Inserted summary';
const DETAIL = 'Inserted detail';

// Verifies that a description written for any undescribed block of the golden sources ends up as the description of
// exactly that block, and that the others keep theirs: below `@step` markers, between shared lines, next to existing
// comments, and inside of bodies. Tool directives have to stay directly above their code.
for (const language of LANGUAGES) {
    for (const { fileName, text } of readFixtures(language.id)) {
        test(`${language.id}: ${fileName}: inserted descriptions are found again`, async () => {
            const original = await parseSource(language, fileName, text);
            const syntax = language.commentSyntax;
            const blocks = extract(language, fileName, original);
            for (const block of blocks.filter(({ hasExplicitDescription }) => !hasExplicitDescription)) {
                assert.ok(block.isDescribable, `${fileName}:${block.startLine + 1} ${block.summary}`);
                const live = { start: block.startLine, end: block.endLine };
                const insertion = planDescription({ block, live, lines: original.lines, syntax }, [SUMMARY, DETAIL]);
                assert.ok(insertion);
                const described = original.lines.toSpliced(insertion.line, 0, insertion.text.slice(0, -1)).join('\n');
                const source = await parseSource(language, fileName, described);
                const place = `${fileName}:${block.startLine + 1} ${block.summary}\n${described}`;

                assert.ok(!isDirectiveForCodeBelow(original.lines[insertion.line - 1] ?? ''), place);
                assert.equal(countSyntaxErrors(source), countSyntaxErrors(original), place);
                assert.deepEqual(stepsOf(source, language), stepsOf(original, language), place);
                const after = extract(language, fileName, source);
                assert.deepEqual(descriptionsOf(after), [...descriptionsOf(blocks), `${SUMMARY}\n${DETAIL}`].sort(), place);
                const found = after.filter(({ summary }) => summary === SUMMARY);
                assert.deepEqual(
                    found.map(({ kind, description, symbolName, startLine, endLine }) => ({ kind, description, symbolName, startLine, endLine })),
                    [
                        {
                            kind: block.kind,
                            description: DETAIL,
                            symbolName: block.symbolName,
                            startLine: insertion.blockLines.start,
                            endLine: insertion.blockLines.end,
                        },
                    ],
                    place,
                );
            }
        });
    }
}

function extract(language: LanguageSupport, fileName: string, source: ParsedSource): SemanticBlock[] {
    return language.extractBlocks(source, extractionContext(language, fileName));
}

function descriptionsOf(blocks: readonly SemanticBlock[]): string[] {
    const described = blocks.filter(({ hasExplicitDescription }) => hasExplicitDescription);
    return described.map(({ summary, description }) => `${summary}\n${description}`).sort();
}

/** The comment-delimited blocks, which must not absorb anything inserted. */
function stepsOf(source: ParsedSource, language: LanguageSupport): string[] {
    return parseVirtualBlocks(source, language.commentSyntax).map(({ summary, description }) => `${summary}\n${description}`);
}

function countSyntaxErrors(source: ParsedSource): number {
    return source.tree?.rootNode.descendantsOfType('ERROR').length ?? 0;
}
