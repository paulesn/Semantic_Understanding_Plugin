import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { Tree } from 'web-tree-sitter';
import { extractBlocks, type ExtractionOptions } from '../../../src/core/blocks/extraction.ts';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { cpp } from '../../../src/languages/cpp.ts';
import { rust } from '../../../src/languages/rust.ts';
import { extractLikeEditor } from '../paritySupport.ts';

const TEXT = '// @step: Read\nfn load() {\n    a();\n}\n// @end\n\n// region Rest\nb!();\n// endregion';

/** Extracts the blocks of `text`, and returns them with the steps that failed. */
async function extract(language: LanguageSupport, text: string, options: Partial<ExtractionOptions> = {}) {
    const failed: string[] = [];
    const { blocks, isComplete } = await extractBlocks(text, {
        language,
        grammar: undefined,
        context: { fileName: 'a', readRelative: () => undefined },
        recognizeRegions: true,
        parse: () => Promise.reject(new Error('no grammar')),
        onError: (step) => failed.push(step),
        ...options,
    });
    return { blocks: blocks.map(({ startLine, endLine, summary }) => `${startLine}-${endLine} ${summary}`), isComplete, failed };
}

test('extraction: finds comment-delimited and structural blocks', async () => {
    const summaries = async (text: string) => (await extractLikeEditor(rust, 'a.rs', text)).blocks.map(({ summary }) => summary);
    assert.deepEqual(await summaries(TEXT), ['Read', 'fn load(...)', 'Rest']);
    assert.deepEqual(await summaries(TEXT.replaceAll('\n', '\r\n')), ['Read', 'fn load(...)', 'Rest'], 'Windows line breaks');
    assert.deepEqual(await summaries(''), []);
});

test('extraction: comment-delimited blocks are found even if the language fails', async () => {
    const onlyComments = { blocks: ['0-4 Read', '6-8 Rest'], isComplete: false };
    assert.deepEqual(await extract(rust, TEXT, { grammar: 'rust' }), { ...onlyComments, failed: ['parsing'] });
    const fail = (): never => {
        throw new Error('unexpected');
    };
    const parse = (): Promise<Tree> => Promise.resolve({} as Tree);
    const unprepared: LanguageSupport = { ...rust, toGrammarText: fail };
    assert.deepEqual(await extract(unprepared, TEXT, { grammar: 'rust', parse }), { ...onlyComments, failed: ['parsing'] });
    const failing: LanguageSupport = { ...rust, extractBlocks: fail };
    assert.deepEqual(await extract(failing, TEXT, { grammar: 'rust', parse }), { ...onlyComments, failed: ['analysis'] });
});

test('extraction: regions can be left out, and languages without a grammar are complete', async () => {
    assert.deepEqual(await extract(cpp, '// region A\nint a;\n// endregion', { recognizeRegions: false }), { blocks: [], isComplete: true, failed: [] });
    assert.deepEqual(await extract(cpp, 'void f() {\n    g();\n}'), { blocks: ['0-2 f(...)'], isComplete: true, failed: [] });
});
