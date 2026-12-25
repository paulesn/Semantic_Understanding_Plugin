/** Comment delimiters and string rules of a language; mirrors the JetBrains `CommentSyntax`. */
export interface CommentSyntax {
    /** Leading delimiter of single-line comments, e.g. `//`, `#`, or `{/*`. */
    readonly linePrefix: string;
    /** Trailing delimiter for block-style inline comments (JSX); empty otherwise. */
    readonly lineSuffix: string;
    /** Prefixes stripped from LLM output before a template is applied. */
    readonly stripPrefixes: readonly string[];
    /** Further syntaxes accepted when reading comments; new comments always use the primary syntax. */
    readonly alternates: readonly CommentSyntax[];
    /** Whether `'...'` delimits strings rather than character literals. */
    readonly singleQuotedStrings: boolean;
    /** Delimiters of string literals that may span lines. */
    readonly multiLineStringDelimiters: readonly string[];
    /** Whether scopes are delimited by indentation, so that descriptions go inside of bodies (Python). */
    readonly indentationBased: boolean;
    /**
     * Whether `\u0041` is translated before comments are recognized, so that a malformed one inside a comment is an error
     * and `\u002a\u002f` ends it (Java).
     */
    readonly unicodeEscapes: boolean;
    /** Whether a block comment may contain others and ends only after all of them (Rust, Kotlin). */
    readonly nestedBlockComments: boolean;
}

/** `//` comments (C++, and the basis of the other languages with braces). */
export const C_STYLE: CommentSyntax = {
    linePrefix: '//',
    lineSuffix: '',
    stripPrefixes: ['///', '//!', '//', '/**', '*/', '* '],
    alternates: [],
    singleQuotedStrings: false,
    multiLineStringDelimiters: [],
    indentationBased: false,
    unicodeEscapes: false,
    nestedBlockComments: false,
};

/** Rust, which differs from `C_STYLE` in nesting block comments. */
export const RUST_STYLE: CommentSyntax = { ...C_STYLE, nestedBlockComments: true };

/** C-style comments for languages with `"""` raw strings (Kotlin). */
export const JVM_STYLE: CommentSyntax = { ...C_STYLE, multiLineStringDelimiters: ['"""'], nestedBlockComments: true };

/** Java, which translates unicode escapes everywhere, and whose block comments end at the first delimiter. */
export const JAVA_STYLE: CommentSyntax = { ...JVM_STYLE, unicodeEscapes: true, nestedBlockComments: false };

export const HASH_STYLE: CommentSyntax = {
    linePrefix: '#',
    lineSuffix: '',
    stripPrefixes: ['#', '"""', "'''"],
    alternates: [],
    singleQuotedStrings: true,
    multiLineStringDelimiters: ['"""', "'''"],
    indentationBased: true,
    unicodeEscapes: false,
    nestedBlockComments: false,
};

export const JSX_STYLE: CommentSyntax = {
    linePrefix: '{/*',
    lineSuffix: '*/}',
    stripPrefixes: ['{/*', '*/}', '/**', '*/', '* ', '//'],
    alternates: [],
    singleQuotedStrings: true,
    multiLineStringDelimiters: ['`'],
    indentationBased: false,
    unicodeEscapes: false,
    nestedBlockComments: false,
};

/** `//` comments that also recognizes JSX markers inside TSX/JSX markup. */
export const JS_STYLE: CommentSyntax = {
    ...C_STYLE,
    alternates: [JSX_STYLE],
    singleQuotedStrings: true,
    multiLineStringDelimiters: ['`'],
};

/** Returns the comment text of a trimmed line, or `undefined` when the line is not a comment. */
export function extractCommentBody(syntax: CommentSyntax, trimmedLine: string): string | undefined {
    if (trimmedLine.startsWith(syntax.linePrefix)) {
        const body = trimmedLine.slice(syntax.linePrefix.length);
        if (syntax.lineSuffix === '') {
            return body;
        }
        if (body.endsWith(syntax.lineSuffix)) {
            return body.slice(0, body.length - syntax.lineSuffix.length);
        }
    }
    for (const alternate of syntax.alternates) {
        const body = extractCommentBody(alternate, trimmedLine);
        if (body !== undefined) {
            return body;
        }
    }
    return undefined;
}
