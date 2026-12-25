/**
 * String helpers behaving exactly like their Kotlin counterparts.
 *
 * Block hashes, identity keys, and golden files are shared with the JetBrains plugin, so the two must agree on what
 * white space is. Kotlin's `trim()` differs from JavaScript's for a few characters, and Java's `\s` is ASCII-only.
 * Expressions ported from Kotlin therefore spell it `[ \t-\r]` instead of using JavaScript's Unicode-aware `\s`.
 */

/** Whether the UTF-16 code unit is white space for Kotlin's `isWhitespace()`, `trim()`, and `isBlank()`. */
function isWhitespaceCode(code: number): boolean {
    if (code <= 0x20) {
        return code >= 0x1c || (code >= 0x09 && code <= 0x0d);
    }
    return (
        code >= 0xa0 &&
        (code === 0xa0 ||
            code === 0x1680 ||
            (code >= 0x2000 && code <= 0x200a) ||
            code === 0x2028 ||
            code === 0x2029 ||
            code === 0x202f ||
            code === 0x205f ||
            code === 0x3000)
    );
}

/** Whether `char` (a single UTF-16 code unit) is white space. */
export function isWhitespace(char: string): boolean {
    return char !== '' && isWhitespaceCode(char.charCodeAt(0));
}

/** Kotlin's `trimStart()`. */
export function trimStart(text: string): string {
    let start = 0;
    while (start < text.length && isWhitespaceCode(text.charCodeAt(start))) {
        start++;
    }
    return text.slice(start);
}

/** Kotlin's `trimEnd()`, or `trimEnd(vararg chars)` when the characters to remove are given. */
export function trimEnd(text: string, chars?: string): string {
    let end = text.length;
    while (end > 0 && (chars === undefined ? isWhitespaceCode(text.charCodeAt(end - 1)) : chars.includes(text.charAt(end - 1)))) {
        end--;
    }
    return text.slice(0, end);
}

/** Kotlin's `trim()`. */
export function trim(text: string): string {
    return trimStart(trimEnd(text));
}

/** The first `length` characters of `text`, or one less if an emoji or the like would be torn apart. */
export function startOf(text: string, length: number): string {
    const isTorn = length < text.length && /^[\ud800-\udbff]/.test(text.charAt(length - 1));
    return text.slice(0, isTorn ? length - 1 : length);
}

/** Clips `text` to `maxLength` characters, marking what is missing with an ellipsis. */
export function ellipsized(text: string, maxLength: number): string {
    return text.length <= maxLength ? text : `${trimEnd(startOf(text, maxLength - 1))}…`;
}

/** Kotlin's `isBlank()`: empty or nothing but white space. */
export function isBlank(text: string): boolean {
    return trimEnd(text) === '';
}

/** Replaces every run of ASCII white space by one space, like `replace(Regex("\\s+"), " ")` in Kotlin. */
export function collapseWhitespace(text: string): string {
    return text.replace(/[ \t-\r]+/g, ' ');
}

/** Leading spaces and tabs of `line`. */
export function indentationOf(line: string): string {
    return /^[ \t]*/.exec(line)?.[0] ?? '';
}

/** Whether `char` (a single UTF-16 code unit) is a letter or decimal digit in any script. */
export function isLetterOrDigit(char: string): boolean {
    const code = char.charCodeAt(0);
    if (code < 0x80) {
        return (code >= 0x30 && code <= 0x39) || (code >= 0x41 && code <= 0x5a) || (code >= 0x61 && code <= 0x7a);
    }
    return /^[\p{L}\p{Nd}]$/u.test(char);
}

/** Whether `text` says anything, as opposed to rulers like `-----`. */
export function hasLetterOrDigit(text: string): boolean {
    // Kotlin looks at single UTF-16 code units, so letters outside the BMP do not count
    return /(?![\u{10000}-\u{10ffff}])[\p{L}\p{Nd}]/u.test(text);
}

/** Whether `char` (a single UTF-16 code unit) can be part of an identifier in any supported language. */
export function isIdentifierPart(char: string): boolean {
    return char === '_' || char === '$' || isLetterOrDigit(char);
}

/** `text` without a leading `prefix`. */
export function removePrefix(text: string, prefix: string): string {
    return text.startsWith(prefix) ? text.slice(prefix.length) : text;
}

/** `text` without a trailing `suffix`. */
export function removeSuffix(text: string, suffix: string): string {
    return text.endsWith(suffix) ? text.slice(0, text.length - suffix.length) : text;
}

/** Text before the first `delimiter`, or all of it if there is none. */
export function substringBefore(text: string, delimiter: string): string {
    const index = text.indexOf(delimiter);
    return index < 0 ? text : text.slice(0, index);
}

/** Text after the first `delimiter`, or `missing` (by default all of it) if there is none. */
export function substringAfter(text: string, delimiter: string, missing: string = text): string {
    const index = text.indexOf(delimiter);
    return index < 0 ? missing : text.slice(index + delimiter.length);
}

/** Text after the last `delimiter`, or `missing` (by default all of it) if there is none. */
export function substringAfterLast(text: string, delimiter: string, missing: string = text): string {
    const index = text.lastIndexOf(delimiter);
    return index < 0 ? missing : text.slice(index + delimiter.length);
}
