import { collapseWhitespace, ellipsized, trim } from '../text.ts';

/** Metadata for each category of construct that leaves or suspends the surrounding control flow. */
export const EXIT_KINDS = {
    RETURN: { displayName: 'Early return', isSuspension: false },
    THROW: { displayName: 'Throws', isSuspension: false },
    PROPAGATE: { displayName: 'Propagates error', isSuspension: false },
    BREAK: { displayName: 'Breaks out', isSuspension: false },
    CONTINUE: { displayName: 'Continues loop', isSuspension: false },
    GOTO: { displayName: 'Jumps', isSuspension: false },
    FINALLY: { displayName: 'Always runs on exit', isSuspension: false },
    YIELD: { displayName: 'Yields', isSuspension: true },
    AWAIT: { displayName: 'Suspends', isSuspension: true },
} as const;

export type ExitPointKind = keyof typeof EXIT_KINDS;

/** Kinds in declaration order, which is also the tie-break order for exits at the same offset. */
export const EXIT_KIND_ORDER = Object.keys(EXIT_KINDS) as readonly ExitPointKind[];

/** A single exit or suspension point; `line` is 0-based, `offset` indexes the normalized source text. */
export interface ExitPoint {
    readonly line: number;
    readonly offset: number;
    readonly kind: ExitPointKind;
    readonly label: string;
}

const MAX_LABEL_LENGTH = 60;

/** Collapses whitespace in `source` and clips it to a tooltip-friendly length. */
export function exitLabel(source: string): string {
    return ellipsized(trim(collapseWhitespace(source)), MAX_LABEL_LENGTH);
}
