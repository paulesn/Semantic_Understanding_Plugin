import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newBlock } from '../../../src/core/blocks/models.ts';
import { evaluateFreshness, type FreshnessInput, type Judgement } from '../../../src/core/freshness/evaluate.ts';
import { blockBodyHash, codeKeyOf } from '../../../src/core/freshness/hasher.ts';
import { C_STYLE, HASH_STYLE } from '../../../src/core/lang/commentSyntax.ts';

const lines = ['// Adds.', 'fn add() {', '    a + b', '}'];
const block = newBlock({ startLine: 0, endLine: 3, summary: 'Adds.', kind: 'FUNCTION' });
const hash = blockBodyHash(block, lines, C_STYLE);
const KEY = 'a.rs::add::1#0';
const CODE = codeKeyOf(KEY, hash);

function evaluate(input: Partial<FreshnessInput>) {
    const { blocks, verified, known, needsBlame } = evaluateFreshness({
        blocks: [block],
        keys: [KEY],
        lines,
        syntax: C_STYLE,
        storedHashes: new Map(),
        unsavedHashes: new Map(),
        blame: undefined,
        known: () => undefined,
        previous: new Map(),
        ...input,
    });
    return { status: blocks[0]?.freshness, baselines: [...verified], needsBlame, known: known.get(CODE) };
}

test('evaluate: a verified hash decides', () => {
    const verified = { text: '// Adds.', verifiedHash: hash };
    assert.deepEqual(evaluate({ storedHashes: new Map([[KEY, hash]]) }), { status: 'FRESH', baselines: [], needsBlame: false, known: verified });
    const outdated = { ...verified, verifiedHash: 'other' };
    assert.deepEqual(evaluate({ storedHashes: new Map([[KEY, 'other']]) }), { status: 'STALE', baselines: [], needsBlame: false, known: outdated });
});

test('evaluate: the age of the lines decides about descriptions that were never verified', () => {
    const trusted = { status: 'FRESH', baselines: [[KEY, hash]], needsBlame: false, known: { text: '// Adds.', verifiedHash: hash } };
    assert.deepEqual(evaluate({ blame: new Map([[1, 20], [2, 10], [3, 10], [4, 10]]) }), trusted);
    const stale = new Map([[1, 10], [2, 10], [3, 20], [4, 10]]);
    assert.deepEqual(evaluate({ blame: stale }), { status: 'STALE', baselines: [], needsBlame: false, known: { time: 10, text: '// Adds.' } });
    // Files without a history
    assert.deepEqual(evaluate({ blame: new Map() }), trusted);
});

test('evaluate: newer comments inside of a block do not make its description stale', () => {
    const annotated = ['// Adds.', 'fn add() {', '    // @step: Sum', '    a + b', '    /* The end of', '       the step */', '    // @end', '}'];
    const evaluateAt = (codeTime: number) =>
        evaluate({
            blocks: [{ ...block, endLine: 7 }],
            lines: annotated,
            blame: new Map([[1, 10], [2, 10], [3, 30], [4, codeTime], [5, 30], [6, 30], [7, Infinity], [8, 10]]),
        });
    assert.deepEqual(evaluateAt(10), { status: 'FRESH', baselines: [[KEY, hash]], needsBlame: false, known: { text: '// Adds.', verifiedHash: hash } });
    assert.equal(evaluateAt(20).status, 'STALE');
});

test('evaluate: changed strings inside of brackets make a description stale', () => {
    const list = ['cursor.execute(', '    # @step: Select the open orders', '    "SELECT id FROM orders "', '    "WHERE open"', '    # @end', ')'];
    const step = newBlock({ startLine: 1, endLine: 4, summary: 'Select the open orders', kind: 'STEP' });
    const blame = new Map([[1, 10], [2, 10], [3, 10], [4, 20], [5, 10], [6, 10]]);
    assert.equal(evaluate({ blocks: [step], lines: list, syntax: HASH_STYLE, blame }).status, 'STALE');
});

test('evaluate: moving or indenting a block does not verify its description', () => {
    const outdated = { time: 10, text: '// Adds.' };
    const known = (code: string) => (code === CODE ? outdated : undefined);
    const stale = { status: 'STALE', baselines: [], needsBlame: false, known: outdated };
    const moved = new Map([1, 2, 3, 4].map((line) => [line, Infinity]));
    assert.equal(evaluate({ blame: moved }).status, 'FRESH');
    assert.deepEqual(evaluate({ blame: moved, known, lines: lines.map((line) => `\t${line}`) }), stale);
    const committed = new Map([1, 2, 3, 4].map((line) => [line, 30]));
    assert.deepEqual(evaluate({ blame: committed, known }), stale);
    assert.deepEqual(evaluate({ blame: new Map(), known }), stale, 'no history');
    // The change of the code was taken back
    const reverted = new Map([1, 2, 3, 4].map((line) => [line, 10]));
    assert.equal(evaluate({ blame: reverted, known }).status, 'FRESH');
    // Other parts of the comment were adapted
    assert.equal(evaluate({ blame: moved, known: () => ({ time: 10, text: '// Subtracts.' }) }).status, 'FRESH');
});

test('evaluate: keeps the last status until the age of the lines is known', () => {
    assert.deepEqual(evaluate({}), { status: 'UNKNOWN', baselines: [], needsBlame: true, known: undefined });
    assert.deepEqual(evaluate({ previous: new Map([[KEY, { bodyHash: hash, status: 'STALE' }]]) }), { status: 'STALE', baselines: [], needsBlame: true, known: undefined });
});

test('evaluate: a verified hash follows a block that is renamed', () => {
    const FORMER = 'a.rs::sum::1#0';
    const stale = new Map([[1, 10], [2, 20], [3, 10], [4, 10]]);
    const former: Judgement = { bodyHash: 'former', status: 'FRESH' };
    const storedHashes = new Map([[FORMER, 'former']]);
    const baselinesAfter = (previous: FreshnessInput['previous'], hashes = storedHashes): unknown => {
        const { status, baselines } = evaluate({ previous, storedHashes: hashes, blame: stale });
        assert.equal(status, 'STALE');
        return baselines;
    };
    assert.deepEqual(baselinesAfter(new Map([[FORMER, former]])), [[KEY, 'former']]);
    assert.deepEqual(baselinesAfter(new Map([[FORMER, former]]), new Map([[FORMER, hash]])), [], 'only the name is another one');
    // Git answers later, and by then the block may have been renamed again
    const waiting = evaluateFreshness({
        blocks: [block],
        keys: ['a.rs::total::1#0'],
        lines,
        syntax: C_STYLE,
        storedHashes,
        unsavedHashes: new Map(),
        blame: undefined,
        known: () => undefined,
        previous: new Map([[FORMER, former]]),
    });
    assert.deepEqual([...waiting.judgements.values()], [{ bodyHash: hash, status: 'UNKNOWN', formerHash: 'former' }]);
    assert.deepEqual(baselinesAfter(waiting.judgements), [[KEY, 'former']]);
    // Nobody can tell in these cases
    assert.deepEqual(baselinesAfter(new Map([[FORMER, former], ['a.rs::plus::1#0', former]])), [], 'several have disappeared');
    assert.deepEqual(baselinesAfter(new Map([['a.rs::sum::2#0', former]])), [], 'it had another text');
    assert.deepEqual(baselinesAfter(new Map([[FORMER, former], [KEY, { bodyHash: hash, status: 'STALE' }]])), [], 'the other one was deleted');
});

test('evaluate: blocks without a description of their own have no status', () => {
    const undescribed = { ...block, hasExplicitDescription: false };
    assert.deepEqual(evaluate({ blocks: [undescribed], storedHashes: new Map([[KEY, hash]]) }), { status: 'UNKNOWN', baselines: [], needsBlame: false, known: undefined });
});
