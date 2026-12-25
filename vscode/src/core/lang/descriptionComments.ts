import { type CommentTemplate, TEMPLATE_PREFIXES } from '../blocks/models.ts';
import { trimEnd } from '../text.ts';
import type { CommentSyntax } from './commentSyntax.ts';

const TRIPLE_QUOTE = '"""';

/** An unescaped quote at the end, after any escaped backslashes. */
const TRAILING_QUOTE = /(?<!\\)((?:\\\\)*)"$/;

/** An empty comment ready to be typed into. */
export interface EmptyComment {
    /** Complete comment lines, ending with a line break. */
    readonly text: string;
    /** Offset within `text` where the summary is typed. */
    readonly caretOffset: number;
}

/** Builds an empty comment for `template`, indented by `indent`. */
export function emptyDescriptionComment(indent: string, template: CommentTemplate, syntax: CommentSyntax): EmptyComment {
    const [before, after] = surroundingsOf(indent, template, syntax);
    return { text: `${before}${after}\n`, caretOffset: before.length };
}

/** Text around the summary of an empty comment, without the final line break. */
function surroundingsOf(indent: string, template: CommentTemplate, syntax: CommentSyntax): readonly [string, string] {
    if (template === 'BLOCK_DOC_LINE') {
        return [`${indent}/**\n${indent}${TEMPLATE_PREFIXES[template]}`, `\n${indent} */`];
    }
    if (template === 'DOCSTRING') {
        return [`${indent}${TRIPLE_QUOTE}`, TRIPLE_QUOTE];
    }
    const [prefix, suffix] = lineDelimiters(template, syntax);
    return [`${indent}${prefix}`, suffix];
}

/**
 * Formats plain text `lines` (summary first) as a comment for `template`, indented by `indent` and ending with a line
 * break. Text that would end the comment early is escaped. Returns an empty string for no lines.
 */
export function formatDescriptionComment(
    lines: readonly string[],
    indent: string,
    template: CommentTemplate,
    syntax: CommentSyntax,
): string {
    if (lines.length === 0) {
        return '';
    }
    if (template === 'BLOCK_DOC_LINE') {
        const body = lines.map((line) => `${indent}${TEMPLATE_PREFIXES[template]}${escapeCommentText(line, syntax, true)}\n`);
        return `${indent}/**\n${body.join('')}${indent} */\n`;
    }
    if (template === 'DOCSTRING') {
        return formatDocstring(lines.map(escapeDocstring), indent);
    }
    const [prefix, suffix] = lineDelimiters(template, syntax);
    return lines.map((line) => `${indent}${prefix}${escapeCommentText(line, syntax, suffix !== '')}${suffix}\n`).join('');
}

/** PEP 257: a one-liner stays on one line; otherwise the summary is followed by a blank line. */
function formatDocstring([summary = '', ...details]: readonly string[], indent: string): string {
    if (details.length === 0) {
        // A quote right before the closing delimiter would be read as part of it
        const text = summary.replace(TRAILING_QUOTE, '$1\\"');
        return `${indent}${TRIPLE_QUOTE}${text}${TRIPLE_QUOTE}\n`;
    }
    const body = details.map((line) => `${indent}${line}\n`).join('');
    return `${indent}${TRIPLE_QUOTE}${summary}\n\n${body}${indent}${TRIPLE_QUOTE}\n`;
}

function escapeDocstring(text: string): string {
    return text.replaceAll('\\', '\\\\').replaceAll(TRIPLE_QUOTE, '\\"\\"\\"');
}

/**
 * Keeps `text` from having an effect beyond the comment around it, which is delimited on both sides if `isBlock`. Block
 * comments nest in Rust and Kotlin, so an opening delimiter is as harmful as a closing one.
 */
export function escapeCommentText(text: string, syntax: CommentSyntax, isBlock: boolean): string {
    const withoutEscapes = syntax.unicodeEscapes ? text.replaceAll('\\u', '\\ u') : text;
    if (isBlock) {
        return withoutEscapes.replaceAll('*/', '* /').replaceAll('/*', '/ *');
    }
    // In C and C++, a backslash at the end continues the comment on the next line, and older versions read ??/ as one
    const trimmed = trimEnd(withoutEscapes);
    return trimmed.endsWith('\\') || trimmed.endsWith('??/') ? `${trimmed}.` : withoutEscapes;
}

/** Text around a single-line comment. Plain line comments follow the language, not the template's `//`. */
function lineDelimiters(template: CommentTemplate, syntax: CommentSyntax): readonly [string, string] {
    switch (template) {
        case 'LINE_COMMENT':
            return [`${syntax.linePrefix} `, syntax.lineSuffix === '' ? '' : ` ${syntax.lineSuffix}`];
        case 'JSX_COMMENT':
            return [TEMPLATE_PREFIXES[template], ' */}'];
        default:
            return [TEMPLATE_PREFIXES[template], ''];
    }
}
