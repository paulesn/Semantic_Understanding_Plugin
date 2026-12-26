import { isTwoLineCard, type SemanticBlock } from '../blocks/models.ts';
import { isIdentifierPart } from '../text.ts';
import { type Hunk, type Place, placesIn } from './hunks.ts';
import { codeOf, type TextVersion } from './textVersion.ts';

/** What was found out about blocks that are not at their former place anymore. */
export interface MissingBlocks {
    /** See `BlockChanges.removed`. */
    readonly removed: readonly string[];
    /** See `BlockChanges.isRearranged`. */
    readonly isRearranged: boolean;
}

/** Whether a former block is still there with all of its code, with other code, or not at all. */
type State = 'whole' | 'changed' | 'missing';

/**
 * Looks for each block of the `former` version at its place in the `current` one, as next to new blocks a missing one would go
 * unnoticed if they were only counted. Functions and types may also be found by their name.
 *
 * @param isChanged Whether a current block is new or different.
 */
export function findMissingBlocks(
    former: TextVersion,
    current: TextVersion,
    hunks: readonly Hunk[],
    isChanged: (block: SemanticBlock) => boolean,
): MissingBlocks {
    const places = placesIn(hunks, former.lines.length);
    const firstLines = former.blocks.map((block) => firstLineOf(block, former));
    const blocksAt = new Map<number, SemanticBlock[]>();
    current.blocks.forEach((block) => {
        const line = firstLineOf(block, current);
        blocksAt.set(line, [...(blocksAt.get(line) ?? []), block]);
    });
    const replacements = hunks.map((hunk) => new Replacement(hunk, current, blocksAt, isChanged));
    const stateAt = (place: Place | undefined, block: SemanticBlock, code: string): State => {
        if (place === undefined || 'hunk' in place) {
            return replacements[place?.hunk ?? -1]?.take(block, code) ?? 'missing';
        }
        const blocks = blocksAt.get(place.line) ?? [];
        if (blocks.some((other) => codeOf(current, other) === code)) {
            return 'whole';
        }
        // If no block begins there, the code cannot be parsed at the moment, or is on a single line without its annotation
        return blocks.length === 0 || blocks.some(isChanged) ? 'changed' : 'missing';
    };

    /** Whether something inside of a block is still at its place, for example because only the outer one was renamed. */
    const isAnyLeftIn = (index: number): boolean => {
        const end = former.blocks[index]?.endLine ?? -1;
        for (let inner = index + 1; (former.blocks[inner]?.startLine ?? Infinity) <= end; inner++) {
            const place = places[firstLines[inner] ?? -1];
            if (place !== undefined && 'line' in place && (former.blocks[inner]?.endLine ?? Infinity) <= end) {
                return true;
            }
        }
        return false;
    };

    const codes = new Set(current.blocks.map((block) => codeOf(current, block)));
    const newLines = new Set(hunks.flatMap(({ start, end }) => current.lines.slice(start, end)));
    const formerNames = new QualifiedNames(former);
    const names = new QualifiedNames(current);
    const removed: (SemanticBlock & Named)[] = [];
    let isRearranged = false;
    let settledEnd = -1;
    former.blocks.forEach((block, index) => {
        if (block.endLine <= settledEnd) {
            return;
        }
        const code = codeOf(former, block);
        const firstLine = firstLines[index] ?? -1;
        let state = stateAt(places[firstLine], block, code);
        if (state === 'missing' && isNamed(block) && !codes.has(code) && names.count(formerNames.of(block)) >= formerNames.count(formerNames.of(block))) {
            // No fewer of that name in the same type than before: it has another first line, or was moved and changed
            state = 'changed';
        }
        if (state === 'whole' || (state === 'missing' && !isAnyLeftIn(index))) {
            // That settles it for all blocks inside
            settledEnd = block.endLine;
        }
        if (state === 'missing') {
            // One that was only moved must not be called removed
            const isMoved = codes.has(code) || newLines.has(former.lines[firstLine] ?? '');
            isNamed(block) && !isMoved ? removed.push(block) : (isRearranged = true);
        }
    });
    return { removed: removed.map((block) => describe(block, removed, formerNames, current)), isRearranged };
}

/** The lines that have taken the place of others. What was found in them has only taken the place of a single block. */
class Replacement {
    /** How often each code occurs. */
    readonly #codes = new Map<string, number>();
    readonly #lines: string[];
    #unnamedBlocks = 0;

    constructor({ start, end }: Hunk, current: TextVersion, blocksAt: ReadonlyMap<number, readonly SemanticBlock[]>, isChanged: (block: SemanticBlock) => boolean) {
        this.#lines = current.lines.slice(start, end);
        const blocks = this.#lines.flatMap((_, index) => blocksAt.get(start + index) ?? []);
        // Blocks may have been put on a single line
        for (const code of [...blocks.map((block) => codeOf(current, block)), ...this.#lines].map(withoutSpace)) {
            this.#codes.set(code, (this.#codes.get(code) ?? 0) + 1);
        }
        this.#unnamedBlocks = blocks.filter((block) => !isNamed(block) && isChanged(block)).length;
    }

    /** Looks for a former `block` with the given `code`. */
    take(block: SemanticBlock, code: string): State {
        const wanted = withoutSpace(code);
        const count = this.#codes.get(wanted) ?? 0;
        if (count > 0) {
            this.#codes.set(wanted, count - 1);
            return 'whole';
        }
        if (isNamed(block)) {
            // The name may be in a line that is no block, but whoever looks for it will find it there
            const index = this.#lines.findIndex((line) => hasWord(line, block.symbolName));
            return index >= 0 && this.#lines.splice(index, 1).length > 0 ? 'changed' : 'missing';
        }
        return this.#unnamedBlocks-- > 0 ? 'changed' : 'missing';
    }
}

interface Named {
    readonly symbolName: string;
}

/** Whether the user knows `block` by its name, as a function or type. */
function isNamed(block: SemanticBlock): block is SemanticBlock & Named {
    return isTwoLineCard(block) && block.symbolName !== undefined;
}

/** The names of all functions and types of a file together with the type around them. */
class QualifiedNames {
    readonly #types = new Map<SemanticBlock, string>();
    readonly #counts = new Map<string, number>();

    constructor({ blocks }: TextVersion) {
        const enclosing: (SemanticBlock & Named)[] = [];
        for (const block of blocks.filter(isNamed)) {
            while ((enclosing.at(-1)?.endLine ?? Infinity) < block.endLine) {
                enclosing.pop();
            }
            const type = enclosing.at(-1)?.symbolName;
            if (type !== undefined) {
                this.#types.set(block, type);
            }
            enclosing.push(block);
            this.#counts.set(this.of(block), this.count(this.of(block)) + 1);
        }
    }

    of(block: SemanticBlock & Named): string {
        // An implementation shares the name of its type
        const name = block.kind === 'IMPL' ? block.header : block.symbolName;
        return [block.kind, this.typeAround(block) ?? '', name].join('\n');
    }

    typeAround(block: SemanticBlock): string | undefined {
        return this.#types.get(block);
    }

    count(name: string): number {
        return this.#counts.get(name) ?? 0;
    }
}

/** The name of a removed `block`, with more than that if there are others of the same name. */
function describe(block: SemanticBlock & Named, removed: readonly SemanticBlock[], names: QualifiedNames, { blocks }: TextVersion): string {
    const { symbolName, header = symbolName, kind } = block;
    if (kind === 'IMPL') {
        return header;
    }
    if (![...removed, ...blocks].some((other) => other !== block && isNamed(other) && other.symbolName === symbolName)) {
        return symbolName;
    }
    const type = names.typeAround(block);
    return type === undefined ? header : `${header} in ${type}`;
}

/** Index of the line on which the code of `block` begins: that with its name if it has one, or else that below its comment. */
function firstLineOf(block: SemanticBlock, { lines, lineNumbers }: TextVersion): number {
    let start = 0;
    let end = lineNumbers.length;
    while (start < end) {
        const middle = (start + end) >> 1;
        (lineNumbers[middle] ?? 0) < block.annotationTargetLine ? (start = middle + 1) : (end = middle);
    }
    if (isNamed(block)) {
        for (let line = start; (lineNumbers[line] ?? Infinity) <= block.endLine; line++) {
            if (hasWord(lines[line] ?? '', block.symbolName)) {
                return line;
            }
        }
    }
    return start;
}

/** Whether `text` contains `word` on its own rather than as a part of another one. */
function hasWord(text: string, word: string): boolean {
    for (let start = text.indexOf(word); start >= 0; start = text.indexOf(word, start + 1)) {
        if (!isIdentifierPart(text.charAt(start - 1)) && !isIdentifierPart(text.charAt(start + word.length))) {
            return true;
        }
    }
    return false;
}

function withoutSpace(code: string): string {
    return code.replace(/[ \t-\r]+/g, '');
}
