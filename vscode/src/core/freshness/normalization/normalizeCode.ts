import type { CommentSyntax } from '../../lang/commentSyntax.ts';
import type { CodeNormalizer } from './codeNormalizer.ts';
import { type CodeToken, tokenize } from './codeTokens.ts';
import { JavaNormalizer } from './javaNormalizer.ts';
import { NativeNormalizer } from './nativeNormalizer.ts';
import { PythonNormalizer } from './pythonNormalizer.ts';
import { JavaScriptNormalizer, KotlinNormalizer } from './scriptNormalizer.ts';

/**
 * Returns what `lines` of code mean to the program, so that two versions which differ only in formatting or comments give
 * the same result. The result is not meant to be read or compiled.
 */
export function normalizeCode(lines: readonly string[], syntax: CommentSyntax): string {
    return normalizerFor(syntax, tokenize(lines, syntax)).normalize().text;
}

/**
 * Returns the positions of those `lines` that contain code. All others are blank or contain nothing but comments, or
 * punctuation added by a formatter.
 */
export function codeLines(lines: readonly string[], syntax: CommentSyntax): ReadonlySet<number> {
    return normalizerFor(syntax, tokenize(lines, syntax)).normalize().codeLines;
}

function normalizerFor(syntax: CommentSyntax, tokens: readonly CodeToken[]): CodeNormalizer {
    if (syntax.indentationBased) {
        return new PythonNormalizer(tokens);
    }
    if (syntax.singleQuotedStrings) {
        return new JavaScriptNormalizer(tokens);
    }
    if (syntax.unicodeEscapes) {
        return new JavaNormalizer(tokens);
    }
    return syntax.multiLineStringDelimiters.length > 0 ? new KotlinNormalizer(tokens) : new NativeNormalizer(tokens);
}
