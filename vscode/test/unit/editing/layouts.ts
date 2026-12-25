import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { PARITY_ROOT } from '../paritySupport.ts';

/** A source file whose blocks are moved in every possible way. */
export interface Layout {
    readonly name: string;
    readonly fileName: string;
    readonly text: string;
    /** First lines of the blocks around the interesting part of the file, which can be moved past it. */
    readonly above: number;
    readonly below: number;
}

/** Stands for what may be written between a statement and its next clause. */
const GAP = '~';

/** Statements, members, or items to be combined with others. All code is given as a list of lines. */
interface Fragments {
    readonly fileName: string;
    /** The file around the fragments, which stand where the `~` is and are indented like it. */
    readonly frame: readonly string[];
    /** Blocks above and below each fragment. */
    readonly neighbours: readonly [readonly string[], readonly string[]];
    /** What is put into the gaps of a fragment, as complete lines. */
    readonly gaps: readonly (readonly string[])[];
    readonly fragments: Readonly<Record<string, readonly string[]>>;
}

/** Shared with the JetBrains plugin, see `MoveSamples` there. */
const FRAGMENTS = JSON.parse(readFileSync(join(PARITY_ROOT, 'moves', 'layouts.json'), 'utf8')) as Record<string, readonly Fragments[]>;

/** Every fragment of a language with every way to fill its gaps or only the first `limit` ones, between two blocks. */
export function* layoutsOf(languageId: string, limit = Infinity): Generator<Layout> {
    for (const { fileName, frame, neighbours, gaps, fragments } of FRAGMENTS[languageId] ?? []) {
        for (const [name, fragment] of Object.entries(fragments)) {
            for (const gap of fragment.some((line) => line.trim() === GAP) ? gaps.slice(0, limit) : [['']]) {
                const text = fill(frame, [...neighbours[0], ...fill(fragment, gap), ...neighbours[1]]);
                const lines = text.map((line) => line.trim());
                const [above, below] = neighbours.map((neighbour) => neighbour.find((line) => line !== ''));
                yield {
                    name: `${name}, with ${JSON.stringify(gap.join('\n'))}`,
                    fileName,
                    text: text.join('\n'),
                    above: lines.indexOf(above ?? ''),
                    below: lines.lastIndexOf(below ?? ''),
                };
            }
        }
    }
}

/** Preprocessor directives are usually not indented. */
const DIRECTIVE = /^#(?:if|ifdef|elif|else|endif|define|undef|pragma)\b/;

/** Replaces each line consisting of the gap mark by `lines`, indented like it, or removes it if there are none. */
function fill(template: readonly string[], lines: readonly string[]): readonly string[] {
    return template.flatMap((line) => {
        if (line.trim() !== GAP) {
            return [line];
        }
        const indent = line.slice(0, line.indexOf(GAP));
        const isEmpty = lines.length === 1 && lines[0] === '';
        return isEmpty ? [] : lines.map((inserted) => (DIRECTIVE.test(inserted) || inserted === '' ? inserted : indent + inserted));
    });
}
