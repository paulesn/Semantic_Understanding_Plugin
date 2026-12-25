import { codeSpan } from '../ui/markdown.ts';
import { EXIT_KIND_ORDER, EXIT_KINDS, type ExitPoint, type ExitPointKind } from './models.ts';

/** All exit points sharing one source line, shown as a single gutter icon. */
export interface ExitMarker {
    /** 0-based source line. */
    readonly line: number;
    /** The line's exit points in source order (never empty). */
    readonly exits: readonly ExitPoint[];
    /** The exit whose kind determines the icon. */
    readonly primary: ExitPoint;
}

/**
 * Kinds ordered by how far control leaves the current position: abandoning the function comes before leaving a loop, and
 * suspension points (which resume right here) come last.
 */
const SEVERITY_ORDER: readonly ExitPointKind[] = [
    'THROW',
    'RETURN',
    'PROPAGATE',
    'GOTO',
    'BREAK',
    'CONTINUE',
    'FINALLY',
    'YIELD',
    'AWAIT',
];

/** Orders exit points by their position; several at the same offset by kind. */
export function compareExitPoints(a: ExitPoint, b: ExitPoint): number {
    return a.offset - b.offset || EXIT_KIND_ORDER.indexOf(a.kind) - EXIT_KIND_ORDER.indexOf(b.kind);
}

/**
 * Groups exit points by line, ordered by line. The most severe exit of a line becomes its `primary` one; among equally
 * severe ones the first in source order wins.
 *
 * @param includeSuspensions Whether `await`/`yield` style suspension points are kept.
 */
export function groupExitPoints(exitPoints: readonly ExitPoint[], includeSuspensions: boolean): ExitMarker[] {
    const byLine = new Map<number, ExitPoint[]>();
    const shown = exitPoints.filter((exit) => includeSuspensions || !EXIT_KINDS[exit.kind].isSuspension);
    for (const exit of shown.sort((a, b) => a.offset - b.offset)) {
        byLine.set(exit.line, [...(byLine.get(exit.line) ?? []), exit]);
    }
    return [...byLine]
        .sort(([a], [b]) => a - b)
        .map(([line, exits]) => ({
            line,
            exits,
            primary: exits.reduce((primary, exit) =>
                SEVERITY_ORDER.indexOf(exit.kind) < SEVERITY_ORDER.indexOf(primary.kind) ? exit : primary,
            ),
        }));
}

/** Path of the 12x12 gutter icon of `kind` for a light or dark theme, relative to the extension's root directory. */
export function exitIconPath(kind: ExitPointKind, theme: 'light' | 'dark'): string {
    return `media/icons/exits/${kind.toLowerCase()}${theme === 'dark' ? '_dark' : ''}.svg`;
}

/** Markdown tooltip with one row per exit in source order, listing exits that read exactly the same only once. */
export function exitTooltip(exits: readonly ExitPoint[]): string {
    const rows = exits.map(({ kind, label }) => `**${EXIT_KINDS[kind].displayName}** ${codeSpan(label)}`);
    return [...new Set(rows)].join('  \n');
}
