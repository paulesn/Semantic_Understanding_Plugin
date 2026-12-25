import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newBlock } from '../../../src/core/blocks/models.ts';
import { evaluateFreshness, type Judgement, type KnownDescription } from '../../../src/core/freshness/evaluate.ts';
import { blockBodyHash, identityKeys } from '../../../src/core/freshness/hasher.ts';
import type { HiddenDescription } from '../../../src/core/freshness/hidden.ts';
import { C_STYLE } from '../../../src/core/lang/commentSyntax.ts';

/** When the description and the code were last changed, if they have a history. */
type Ages = (code: string) => readonly number[];

function textOf(codes: string): string[] {
    return codes.split(' ').flatMap((code) => ['// Creates it.', `fn new() { ${code} }`]);
}

/** The blocks of those ending with a question mark are not found because they are incomplete, a hyphen only hides the name. */
function blocksOf(codes: string) {
    return codes.split(' ').flatMap((code, index) => {
        const block = newBlock({ startLine: 2 * index, endLine: 2 * index + 1, summary: 'Creates it.', kind: 'FUNCTION' });
        return code.endsWith('?') ? [] : [code.endsWith('-') ? block : { ...block, symbolName: 'new' }];
    });
}

function hashOf(code: string): string {
    const [block] = blocksOf(code);
    assert.ok(block);
    return blockBodyHash(block, textOf(code), C_STYLE);
}

/** Judges a file with functions of the same name and wording, whose identity keys only differ in a counter. */
class SiblingFile {
    /** Verified hashes in the hash file by identity key. */
    readonly #stored = new Map<string, string>();
    readonly #unsaved = new Map<string, string | undefined>();
    readonly #known = new Map<string, KnownDescription>();
    #previous: ReadonlyMap<string, Judgement> = new Map();
    #hidden: readonly HiddenDescription[] = [];

    /** Starts with a saved file in which all functions are verified. */
    constructor(codes: string) {
        this.show(codes);
        this.save();
        assert.equal(this.storedCodes(codes), codes);
    }

    /**
     * Evaluates a file with one function for each of `codes`, and returns their statuses.
     *
     * @param ages By default none, so that everything not known to be outdated is trusted.
     */
    show(codes: string, ages: Ages | 'unknown' = () => []): string {
        const lines = textOf(codes);
        const blocks = blocksOf(codes);
        const result = evaluateFreshness({
            blocks,
            keys: identityKeys('a.rs', blocks),
            lines,
            syntax: C_STYLE,
            storedHashes: this.#stored,
            unsavedHashes: this.#unsaved,
            blame: ages === 'unknown' ? undefined : new Map(codes.split(' ').flatMap((code) => ages(code)).map((time, index) => [index + 1, time])),
            known: (code) => this.#known.get(code),
            previous: this.#previous,
            hidden: this.#hidden,
        });
        result.known.forEach((description, code) => this.#known.set(code, description));
        result.verified.forEach((hash, key) => this.#unsaved.set(key, hash));
        this.#previous = result.judgements;
        this.#hidden = result.hidden;
        return result.blocks.map(({ freshness }) => freshness).join(' ');
    }

    save(): void {
        this.#unsaved.forEach((hash, key) => (hash === undefined ? this.#stored.delete(key) : this.#stored.set(key, hash)));
        this.#unsaved.clear();
    }

    discard(): void {
        this.#unsaved.clear();
    }

    /** Forgets everything but the hash file. */
    restart(): void {
        this.#unsaved.clear();
        this.#known.clear();
        this.#previous = new Map();
        this.#hidden = [];
    }

    markFresh(index: number, code: string): void {
        this.#unsaved.set(`${identityKeys('a.rs', blocksOf(code))[0]?.slice(0, -1)}${index}`, hashOf(code));
    }

    /** A description of `code` was inserted, but the block is not found. */
    expectGenerated(code: string): void {
        this.#hidden = [...this.#hidden, { known: { text: '// Creates it.', verifiedHash: hashOf(code) }, count: Infinity }];
    }

    /** The verified ones of `candidates` in the order of their counters. */
    storedCodes(candidates: string): string {
        const names = new Map(candidates.split(' ').map((code) => [hashOf(code), code]));
        return [...this.#stored].sort(([a], [b]) => (a < b ? -1 : 1)).map(([, hash]) => names.get(hash) ?? hash).join(' ');
    }
}

/** Runs `scenario` without saving in between, and with saving and even restarting after each step. */
function inEachWay(codes: string, scenario: (file: SiblingFile, step: () => void, name: string) => void): void {
    const steps: Readonly<Record<string, (file: SiblingFile) => void>> = {
        unsaved: () => undefined,
        saved: (file) => file.save(),
        restarted: (file) => {
            file.save();
            file.restart();
        },
    };
    for (const [name, step] of Object.entries(steps)) {
        const file = new SiblingFile(codes);
        scenario(file, () => step(file), name);
    }
}

test('siblings: adding and removing some does not affect the others', () => {
    inEachWay('a b c', (file, step, name) => {
        assert.equal(file.show('d a b c'), 'FRESH FRESH FRESH FRESH', name);
        step();
        assert.equal(file.show('d a c'), 'FRESH FRESH FRESH', name);
        step();
        assert.equal(file.show('d a c e'), 'FRESH FRESH FRESH FRESH', name);
        step();
        assert.equal(file.show('d2 a c e2'), 'STALE FRESH FRESH STALE', name);
        file.save();
        assert.equal(file.storedCodes('a b c d e'), 'd a c e', name);
    });
});

test('siblings: swapped ones stay verified and can become outdated', () => {
    inEachWay('a b', (file, step, name) => {
        assert.equal(file.show('b a'), 'FRESH FRESH', name);
        step();
        assert.equal(file.show('b a2'), 'FRESH STALE', name);
        step();
        assert.equal(file.show('b a'), 'FRESH FRESH', name);
        file.save();
        assert.equal(file.storedCodes('a b'), 'b a', name);
    });
});

test('siblings: an outdated one stays outdated wherever it goes', () => {
    for (const isSaving of [false, true]) {
        const file = new SiblingFile('a b c');
        const check = (codes: string, expected: string): void => {
            assert.equal(file.show(codes), expected, `${codes}, saving: ${isSaving}`);
            if (isSaving) {
                file.save();
            }
        };
        check('a2 b c', 'STALE FRESH FRESH');
        check('d a2 b c', 'FRESH STALE FRESH FRESH');
        check('d b c a2', 'FRESH FRESH FRESH STALE');
        // Cut and pasted
        check('d b c', 'FRESH FRESH FRESH');
        check('d a2 b c', 'FRESH STALE FRESH FRESH');
        check('d a2 b2 c', 'FRESH STALE STALE FRESH');
        check('d b2 a2 c', 'FRESH STALE STALE FRESH');
        file.save();
        file.restart();
        check('d b2 a2 c', 'FRESH STALE STALE FRESH');
        check('d b a c', 'FRESH FRESH FRESH FRESH');
    }
});

test('siblings: a change of one of several equal ones is noticed', () => {
    inEachWay('a a', (file, step, name) => {
        assert.equal(file.show('a2 a'), 'STALE FRESH', name);
        step();
        assert.equal(file.show('a2 a'), 'STALE FRESH', name);
        assert.equal(file.show('a a'), 'FRESH FRESH', name);
        step();
        assert.equal(file.show('a a2'), 'FRESH STALE', name);
        assert.equal(file.show('b a a'), 'FRESH FRESH FRESH', name);
        step();
        assert.equal(file.show('b a a2'), 'FRESH FRESH STALE', name);
    });
});

test('siblings: a copy with the former code does not take the place of the outdated original', () => {
    inEachWay('a', (file, step, name) => {
        assert.equal(file.show('a2'), 'STALE', name);
        assert.equal(file.show('a2 a'), 'STALE FRESH', name);
        step();
        assert.equal(file.show('a2 a'), 'STALE FRESH', name);
    });
});

test('siblings: changes are noticed while git has not answered yet', () => {
    const file = new SiblingFile('a b');
    assert.equal(file.show('c a b', 'unknown'), 'UNKNOWN FRESH FRESH');
    assert.equal(file.show('c a2 b', 'unknown'), 'UNKNOWN STALE FRESH');
    assert.equal(file.show('c a2 b'), 'FRESH STALE FRESH');
    file.save();
    assert.equal(file.storedCodes('a b c'), 'c a b');
});

test('siblings: the age of the lines decides about those that were never verified', () => {
    const file = new SiblingFile('a');
    file.restart();
    const ages: Ages = (code) => (code.startsWith('old') ? [10, 20] : [10, 10]);
    // Moved code is as new as its description
    const moved: Ages = (code) => (code.startsWith('old') ? [30, 30] : [10, 10]);
    assert.equal(file.show('a old b', ages), 'FRESH STALE FRESH');
    assert.equal(file.show('a b old', moved), 'FRESH FRESH STALE');
    assert.equal(file.show('a b', moved), 'FRESH FRESH');
    assert.equal(file.show('c a b', ages), 'FRESH FRESH FRESH');
    assert.equal(file.show('old c a b', moved), 'STALE FRESH FRESH FRESH');
    assert.equal(file.show('old old2 c a b', ages), 'STALE STALE FRESH FRESH FRESH');
    assert.equal(file.show('d old old2 c a b', 'unknown'), 'UNKNOWN STALE STALE FRESH FRESH FRESH');
    assert.equal(file.show('d old old2 c a b', moved), 'FRESH STALE STALE FRESH FRESH FRESH');
});

test('siblings: what was verified for one counts for it only', () => {
    const file = new SiblingFile('a b');
    assert.equal(file.show('a2 b'), 'STALE FRESH');
    file.markFresh(0, 'a2');
    assert.equal(file.show('a2 b'), 'FRESH FRESH');
    assert.equal(file.show('a2 b2'), 'FRESH STALE');
    assert.equal(file.show('b2 a2'), 'STALE FRESH');
    // Generated for code equal to that of a sibling, but changed since
    file.show('c b2 a2', 'unknown');
    file.markFresh(0, 'a2');
    assert.equal(file.show('c b2 a2'), 'STALE STALE FRESH');
});

test('siblings: a generated description counts for the one that is found later', () => {
    const file = new SiblingFile('a b');
    file.expectGenerated('c');
    assert.equal(file.show('a b c?'), 'FRESH FRESH');
    // Another one is added in the meantime
    assert.equal(file.show('d a b c?'), 'FRESH FRESH FRESH');
    assert.equal(file.show('d a b c2', 'unknown'), 'FRESH FRESH FRESH STALE');
    assert.equal(file.show('d a b c'), 'FRESH FRESH FRESH FRESH');
    // It does not count twice
    assert.equal(file.show('d a b c e'), 'FRESH FRESH FRESH FRESH FRESH');
});

test('siblings: changes of code that is incomplete for a moment are noticed', () => {
    for (const isSaving of [false, true]) {
        const file = new SiblingFile('a b c');
        const check = (codes: string, expected: string): void => {
            assert.equal(file.show(codes), expected, `${codes}, saving: ${isSaving}`);
            if (isSaving) {
                file.save();
            }
        };
        check('a? b c', 'FRESH FRESH');
        check('a2 b c', 'STALE FRESH FRESH');
        check('a2? b c', 'FRESH FRESH');
        check('d a2? b c', 'FRESH FRESH FRESH');
        check('d a3 b c', 'FRESH STALE FRESH FRESH');
        // An unclosed string can hide all of them
        check('d? a3? b? c?', '');
        check('d a3 b2 c', 'FRESH STALE STALE FRESH');
        check('d a b c', 'FRESH FRESH FRESH FRESH');
        check('d- a b c', 'FRESH FRESH FRESH FRESH');
        check('d2 a b c', 'STALE FRESH FRESH FRESH');
        check('d a b c', 'FRESH FRESH FRESH FRESH');
        // The incomplete one is removed
        check('d a b? c', 'FRESH FRESH FRESH');
        check('d a c', 'FRESH FRESH FRESH');
        check('d a e c', 'FRESH FRESH FRESH FRESH');
        file.save();
        assert.equal(file.storedCodes('a b c d e d-'), 'd- d a e c');
    }
});

test('siblings: one that was cut stays verified when it is pasted after saving', () => {
    const file = new SiblingFile('a b');
    // Git often takes the comment of a moved function for that of another one
    const misjudged: Ages = () => [10, 20];
    assert.equal(file.show('b', misjudged), 'FRESH');
    file.save();
    assert.equal(file.show('b a', misjudged), 'FRESH FRESH');
    assert.equal(file.show('a', misjudged), 'FRESH');
    file.save();
    assert.equal(file.show('a b', misjudged), 'FRESH FRESH');
});

test('siblings: an outdated one stays outdated if another is removed while git has not answered yet', () => {
    const file = new SiblingFile('a');
    assert.equal(file.show('a2'), 'STALE');
    assert.equal(file.show('c a2', 'unknown'), 'UNKNOWN STALE');
    assert.equal(file.show('a2', 'unknown'), 'STALE');
    assert.equal(file.show('a2'), 'STALE');

    // The same without a verified hash
    file.restart();
    const ages: Ages = (code) => (code === 'old' ? [10, 20] : [10, 10]);
    assert.equal(file.show('a old b', ages), 'FRESH STALE FRESH');
    file.save();
    assert.equal(file.show('a c old b', ages), 'FRESH FRESH STALE FRESH');
    file.discard();
    assert.equal(file.show('a old b', 'unknown'), 'FRESH STALE FRESH');
});

test('siblings: undoing a change restores what was verified', () => {
    const file = new SiblingFile('a b c');
    const outdated: Ages = () => [10, 20];
    assert.equal(file.show('a c'), 'FRESH FRESH');
    // Something else was changed, so the text is still unsaved
    assert.equal(file.show('a b c', outdated), 'FRESH FRESH FRESH');
    file.discard();
    assert.equal(file.show('a b c', outdated), 'FRESH FRESH FRESH');
    file.save();
    assert.equal(file.storedCodes('a b c'), 'a b c');
});
