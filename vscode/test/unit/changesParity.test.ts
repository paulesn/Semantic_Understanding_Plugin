import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { describeChanges } from '../../src/core/changes/blockChanges.ts';
import { findChangedBlocks } from '../../src/core/changes/changedBlocks.ts';
import { hasSameLines, textVersion, type TextVersion } from '../../src/core/changes/textVersion.ts';
import type { LanguageSupport } from '../../src/core/lang/languageSupport.ts';
import { LANGUAGES } from '../../src/languages/registry.ts';
import { rangesOf } from './lineRanges.ts';
import { extractLikeEditor, PARITY_ROOT } from './paritySupport.ts';

/** What an edit does to the blocks of a file, in the format of the golden files. */
interface DescribedChanges {
    readonly message: string;
    /** Lines, state, and name of each block, all 1-based like in an editor. */
    readonly blocks?: readonly string[];
    readonly openLines?: string;
}

const DIRECTORY = join(PARITY_ROOT, 'changes');

// `ChangedSamples` in the JetBrains plugin describes the format and writes the files
for (const language of LANGUAGES) {
    test(`${language.id}: edits change the same blocks as in the JetBrains plugin`, async () => {
        const read = (name: string): unknown => JSON.parse(readFileSync(join(DIRECTORY, name), 'utf8'));
        const edits = read(`${language.id}.edits.json`) as Record<string, readonly (readonly [from: string, to: string])[]>;
        const fileName = readdirSync(DIRECTORY).find((name) => name.startsWith(`${language.id}.`) && !name.endsWith('.json')) ?? '';
        const text = readFileSync(join(DIRECTORY, fileName), 'utf8');
        const former = await analyze(language, fileName, text);
        const actual: Record<string, DescribedChanges> = {};
        for (const [name, replacements] of Object.entries(edits)) {
            const edited = replacements.reduce((before, [from, to]) => {
                assert.equal(before.split(from).length, 2, `${name}: "${from}" must occur once`);
                return before.replace(from, () => to);
            }, text);
            actual[name] = describe(former, await analyze(language, fileName, edited));
        }
        assert.deepEqual(actual, read(`${language.id}.json`));
    });
}

async function analyze(language: LanguageSupport, fileName: string, text: string): Promise<TextVersion> {
    const { source, blocks } = await extractLikeEditor(language, fileName, text);
    source.tree?.delete();
    return textVersion(source.lines, blocks, language.commentSyntax);
}

function describe(former: TextVersion, current: TextVersion): DescribedChanges {
    if (hasSameLines(former, current)) {
        return { message: 'Nothing has changed.' };
    }
    const changes = findChangedBlocks(former, current);
    const { cards, changed, openLines } = changes;
    const range = (start: number, end: number): string => (start === end ? `${start + 1}` : `${start + 1}-${end + 1}`);
    return {
        message: describeChanges(changes, 'the last commit'),
        blocks: current.blocks.map((block) => {
            const state = changed.includes(block) ? 'open' : cards.includes(block) ? 'card' : 'code';
            return `${range(block.startLine, block.endLine)} ${state} ${block.symbolName ?? block.summary}`;
        }),
        openLines: rangesOf(openLines).map(({ start, end }) => range(start, end)).join(' '),
    };
}
