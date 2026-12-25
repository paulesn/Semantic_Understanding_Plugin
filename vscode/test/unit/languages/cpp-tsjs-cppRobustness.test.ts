import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ParsedSource } from '../../../src/core/source.ts';
import { cpp } from '../../../src/languages/cpp.ts';
import { readFixtures } from '../paritySupport.ts';

// The scanner runs on every keystroke, so it must cope with any intermediate state of a file

const SPECIAL_CHARACTERS = '{}()[]<>;:,"\'#/*\\\n';

/** Checks the invariants the editor relies on: lines inside of the file, and blocks nested or disjoint. */
function analyze(text: string): void {
    const source = new ParsedSource(text);
    const enclosingEnds: number[] = [];
    for (const { startLine, endLine } of cpp.extractBlocks(source)) {
        assert.ok(0 <= startLine && startLine < endLine && endLine < source.lines.length, text);
        while ((enclosingEnds.at(-1) ?? Number.MAX_VALUE) < startLine) {
            enclosingEnds.pop();
        }
        assert.ok(endLine <= (enclosingEnds.at(-1) ?? Number.MAX_VALUE), `${startLine}-${endLine} overlaps its predecessor in:\n${text}`);
        enclosingEnds.push(endLine);
    }
    for (const { offset, line } of cpp.findExitPoints(source)) {
        assert.equal(source.lineAt(offset), line);
    }
}

test('cpp: accepts every prefix of a file', () => {
    for (const { text } of readFixtures('cpp')) {
        for (let length = 0; length <= text.length; length++) {
            analyze(text.slice(0, length));
        }
    }
});

test('cpp: accepts files with characters missing or doubled', () => {
    let seed = 42;
    /** A reproducible pseudo-random integer below `limit` (Mulberry32). */
    const random = (limit: number): number => {
        seed = (seed + 0x6d2b79f5) | 0;
        let mixed = Math.imul(seed ^ (seed >>> 15), 1 | seed);
        mixed = (mixed + Math.imul(mixed ^ (mixed >>> 7), 61 | mixed)) ^ mixed;
        return ((mixed ^ (mixed >>> 14)) >>> 0) % limit;
    };
    for (const { text } of readFixtures('cpp')) {
        for (let round = 0; round < 100; round++) {
            let mutated = text;
            for (let count = random(5); count >= 0; count--) {
                const position = random(mutated.length);
                const char = mutated.charAt(position);
                const special = SPECIAL_CHARACTERS.charAt(random(SPECIAL_CHARACTERS.length));
                const replacement = ['', char + char, char + special][random(3)] ?? '';
                mutated = mutated.slice(0, position) + replacement + mutated.slice(position + 1);
            }
            analyze(mutated);
        }
    }
});

test('cpp: handles extreme nesting and length in linear time', { timeout: 60_000 }, () => {
    const count = 10_000;
    const units = [
        ...['{', '(', '[', 'if (a) ', 'if (a) {', 'else ', 'a<', 'a::', '[&]{', '[a = ', '({;', 'a, ', 'x ? ', 'case 1: ', 'return '],
        ...['A(x)\n', '#ifdef A\nif (x) {\n#endif\n', "'", 'struct A { void f() { if (a) [&] { for (;;) ', 'template <class T> '],
    ];
    for (const unit of units) {
        analyze(unit.repeat(count));
        analyze(unit.repeat(count) + '}'.repeat(count));
        analyze(`void f() {${unit.repeat(count)}}`);
    }
    analyze('('.repeat(count) + ')'.repeat(count));
    analyze('[a = '.repeat(count) + '] {}'.repeat(count));
    analyze('void f() {\n    if (a) { b(); } else { c(); }\n}\n'.repeat(count));
});
