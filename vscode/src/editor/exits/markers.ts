import { containsLine, type SemanticBlock } from '../../core/blocks/models.ts';
import type { ExitMarker } from '../../core/exits/grouping.ts';
import type { ExitPoint, ExitPointKind } from '../../core/exits/models.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';

/** Colors of the icons in `media/icons/exits`, repeated for the overview ruler. */
export const EXIT_COLORS: Readonly<Record<ExitPointKind, { readonly light: string; readonly dark: string }>> = {
    RETURN: { light: '#3574F0', dark: '#6B9BFA' },
    THROW: { light: '#DB3B4B', dark: '#F2707E' },
    PROPAGATE: { light: '#E0561B', dark: '#FF9466' },
    BREAK: { light: '#B87503', dark: '#E0A83E' },
    CONTINUE: { light: '#208A3C', dark: '#5FB865' },
    GOTO: { light: '#C2388F', dark: '#E77FC4' },
    FINALLY: { light: '#6C707E', dark: '#A8ADBD' },
    YIELD: { light: '#834DF0', dark: '#B189F5' },
    AWAIT: { light: '#834DF0', dark: '#B189F5' },
};

/** Keyword, optionally preceded by Kotlin's `?:`, or Rust's `?` operator. */
const KEYWORD = /(?:\?:[ \t]*)?[\p{L}\p{N}_$]+|\?:?/uy;
/** Like `KEYWORD`, but including the full name of functions and macros that never return, such as `sys.exit` or `anyhow::bail!`. */
const CALLEE = /(?:\?:[ \t]*)?[\p{L}\p{N}_$]+(?:(?:::|\.)[\p{L}\p{N}_$]+)*!?|\?:?/uy;

/** Range of the keyword, operator, or function name in `text` that makes `exit` leave the control flow. Never spans lines. */
export function exitKeyword(text: string, { offset, kind }: ExitPoint): OffsetRange {
    const pattern = kind === 'THROW' ? CALLEE : KEYWORD;
    pattern.lastIndex = offset;
    const length = pattern.exec(text)?.[0].length ?? 1;
    return { start: offset, end: Math.min(offset + length, text.length) };
}

/** Leaves out markers of lines that are hidden behind one of `cards`. */
export function markersBesideCards(markers: readonly ExitMarker[], cards: readonly SemanticBlock[]): ExitMarker[] {
    return markers.filter(({ line }) => !cards.some(({ startLine, endLine }) => containsLine({ start: startLine, end: endLine }, line)));
}
