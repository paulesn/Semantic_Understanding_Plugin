import { trim, trimStart } from '../text.ts';

/** Start of a comment addressed to a linter, type checker, formatter, or coverage tool. */
const DIRECTIVE = new RegExp(
    `^(?:${[
        /noqa\b/,
        /(?:flake8|ruff|pylint|mypy|pyright|isort|yapf|pragma|tslint|cspell)[ \t-\r]*:/,
        /type[ \t-\r]*:[ \t-\r]*ignore\b/,
        /fmt[ \t-\r]*:[ \t-\r]*(?:off|on|skip)\b/,
        /nosec\b/,
        /eslint-(?:disable|enable|env)\b/,
        /@ts-(?:ignore|expect-error|nocheck|check)\b/,
        /prettier-ignore\b/,
        /biome-ignore\b/,
        /(?:istanbul|c8|v8)[ \t-\r]+ignore\b/,
        /NOLINT(?:NEXTLINE|BEGIN|END)?\b/,
        /clang-format[ \t-\r]+(?:off|on)\b/,
        /noinspection\b/,
        /@formatter[ \t-\r]*:/,
        /ktlint-(?:disable|enable)\b/,
        /NOSONAR\b/,
        /NOPMD\b/,
        /CHECKSTYLE(?:[ \t-\r]*[:.]|[ \t-\r]+(?:OFF|ON|IGNORE)\b)/,
        /cppcheck-suppress/,
        /IWYU[ \t-\r]+pragma\b/,
        /language=/,
    ]
        .map((pattern) => pattern.source)
        .join('|')})`,
    'i',
);

/** Those for the code below their comment, as opposed to its own line, a range of lines, or the whole file. */
const FOR_CODE_BELOW = new RegExp(
    `^(?:${[
        /(?:pylint|tslint|cspell)[ \t-\r]*:[ \t-\r]*disable-next(?:-line)?\b/,
        /pragma[ \t-\r]*:[ \t-\r]*(?:allow|white)list[ \t-\r]+nextline\b/,
        /eslint-disable-next-line\b/,
        /@ts-(?:ignore|expect-error)\b/,
        /(?:prettier|biome)-ignore(?![\w-])/,
        /(?:istanbul|c8|v8)[ \t-\r]+ignore[ \t-\r]+(?:next|if|else)\b/,
        /NOLINTNEXTLINE\b/,
        /noinspection\b/,
        /CHECKSTYLE[ \t-\r]+IGNORE\b.*\bFOR[ \t-\r]+NEXT\b/,
        /cppcheck-suppress(?![\w-])/,
        // Unlike `#language='en';`, a private field in JavaScript
        /language=[\w#+-]+(?:[ \t-\r]|$)/,
    ]
        .map((pattern) => pattern.source)
        .join('|')})`,
    'i',
);

/** A line consisting of a comment, which is in braces between JSX tags. */
const COMMENT_LINE = /^(?:(?:\/\/+|#+)(.*)|\{?\/\*+(.*?)\*\/\}?)$/;

/** Another comment opened inside of a comment, as in `# explained here  # noqa: E501`. */
const NESTED_COMMENT = /(?:^|[ \t-\r])(?:#|\/\/)[ \t-\r]*/;

/**
 * Whether a comment with `commentBody` (delimiters stripped) is a tool directive or carries one in a nested comment.
 *
 * Directives change how the adjacent code is processed, so they must stay visible next to it and never become part of
 * a description.
 */
export function isToolDirective(commentBody: string): boolean {
    return commentBody.split(NESTED_COMMENT).some((part) => DIRECTIVE.test(trimStart(part)));
}

/**
 * Whether `line` consists of a comment with a directive for the code below it, such as `// eslint-disable-next-line`.
 * Another comment between the two would take its place.
 */
export function isDirectiveForCodeBelow(line: string): boolean {
    const [, lineComment, blockComment] = COMMENT_LINE.exec(trim(line)) ?? [];
    const body = lineComment ?? blockComment ?? '';
    return !body.includes('*/') && body.split(NESTED_COMMENT).some((part) => FOR_CODE_BELOW.test(trimStart(part)));
}
