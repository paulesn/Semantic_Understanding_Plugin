import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import type { LineRange, SemanticBlock } from '../../../src/core/blocks/models.ts';
import { parseVirtualBlocks } from '../../../src/core/blocks/parser.ts';
import { type Baseline, findFormerBlock, versionsToSearch, withFormerCode } from '../../../src/core/freshness/baseline.ts';
import { identityKeys, linesHash } from '../../../src/core/freshness/hasher.ts';
import { describeMissing, describeOrigin } from '../../../src/core/freshness/searchOutcome.ts';
import type { FileVersion } from '../../../src/core/git/fileHistory.ts';
import { C_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { SourceText } from '../../../src/core/source.ts';
import { PARITY_ROOT } from '../paritySupport.ts';

// `BaselineSearchTest` in the JetBrains plugin reads the same file. All line numbers in it are 1-based.

interface OrderCase {
    /** Time at which the code was verified, `null` if that is not stored yet, or at which the description was written. */
    readonly baseline: { readonly verifiedAt: number | null } | { readonly writtenAt: number };
    /** Commit, time, and content of each version. */
    readonly versions: readonly string[];
    readonly expected: readonly string[];
}

interface BlockCase {
    /** Line on which the outdated block starts. */
    readonly block: number;
    /** Lines of the former text that were verified. */
    readonly baseline: 'written' | { readonly verified: string };
    readonly former: readonly string[];
    readonly current: readonly string[];
    readonly found: string | null;
    readonly left?: readonly string[];
}

interface SearchCases {
    readonly order: Readonly<Record<string, OrderCase>>;
    readonly blocks: Readonly<Record<string, BlockCase>>;
    readonly messages: Readonly<Record<string, { baseline: Baseline['status']; missing: Partial<Missing>; expected: string }>>;
    readonly origins: Readonly<Record<string, { baseline: Baseline['status']; version: string | null; expected: string }>>;
}

type Missing = Parameters<typeof describeMissing>[2];

const { order, blocks, messages, origins } = JSON.parse(readFileSync(join(PARITY_ROOT, 'history', 'search.json'), 'utf8')) as SearchCases;

for (const [name, { baseline, versions, expected }] of Object.entries(order)) {
    test(`versions to search: ${name}`, () => {
        const wanted: Baseline =
            'writtenAt' in baseline
                ? { status: 'written', time: baseline.writtenAt }
                : { status: 'verified', bodyHash: '', time: baseline.verifiedAt ?? undefined };
        assert.deepEqual(versionsToSearch(versions.map(parseVersion), wanted).map(({ commit }) => commit), expected);
    });
}

for (const [name, { block, baseline, former, current, found, left }] of Object.entries(blocks)) {
    test(`former block: ${name}`, () => {
        const currentBlocks = blocksOf(current);
        const index = currentBlocks.findIndex(({ startLine }) => startLine === block - 1);
        const { startLine, endLine } = currentBlocks[index] ?? assert.fail('There is no such block.');
        const outdated = { key: identityKeys('', currentBlocks)[index] ?? '', code: current.slice(startLine, endLine + 1) };
        const wanted: Baseline =
            baseline === 'written'
                ? { status: 'written', time: 1 }
                : { status: 'verified', bodyHash: linesHash(former, rangeOf(baseline.verified), C_STYLE), time: undefined };
        const result = findFormerBlock(former, blocksOf(former), C_STYLE, wanted, outdated);
        assert.equal(result === undefined ? null : `${result.startLine + 1}-${result.endLine + 1}`, found);
        if (result !== undefined) {
            const code = former.slice(result.startLine, result.endLine + 1);
            assert.deepEqual(withFormerCode(current, { start: startLine, end: endLine }, code), left);
        }
    });
}

for (const [name, { baseline, missing, expected }] of Object.entries(messages)) {
    test(`message: ${name}`, () =>
        assert.equal(describeMissing(baselineFor(baseline), 'a.rs', { searched: 0, unreadable: 0, ...missing }), expected));
}

for (const [name, { baseline, version, expected }] of Object.entries(origins)) {
    test(`origin: ${name}`, () =>
        assert.equal(describeOrigin(baselineFor(baseline), version === null ? undefined : parseVersion(version)), expected));
}

function baselineFor(status: Baseline['status']): Baseline {
    return status === 'written' ? { status, time: 1 } : { status, bodyHash: '', time: undefined };
}

function parseVersion(version: string): FileVersion {
    const [commit = '', time, blob = ''] = version.split(' ');
    return { commit, time: Number(time), blob };
}

function blocksOf(lines: readonly string[]): readonly SemanticBlock[] {
    return parseVirtualBlocks(new SourceText(lines.join('\n')), C_STYLE);
}

function rangeOf(lines: string): LineRange {
    const [start = 0, end = 0] = lines.split('-').map(Number);
    return { start: start - 1, end: end - 1 };
}
