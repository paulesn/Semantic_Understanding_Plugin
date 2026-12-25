import assert from 'node:assert/strict';
import { test } from 'node:test';
import { scanLines } from '../../src/core/lang/commentScanner.ts';
import type { LanguageSupport } from '../../src/core/lang/languageSupport.ts';
import type { ParsedSource } from '../../src/core/source.ts';
import { canAppendComment, computeCommentEdit, extractInlineComments } from '../../src/core/split/inlineComments.ts';
import { LANGUAGES } from '../../src/languages/registry.ts';
import { parseSource, readFixtures, syntaxResolver } from './paritySupport.ts';

// Verifies the comment pane: a comment added to any uncommented line of the golden sources is a comment there, and neither
// the code nor the text rendered by JSX changes.
for (const language of LANGUAGES) {
    // Where a comment can be added depends on the syntax tree in languages mixing several syntaxes
    const needsLanguage = language.commentSyntax.alternates.length > 0 && language.commentSyntaxAt === undefined;
    for (const { fileName, text } of readFixtures(language.id)) {
        test(`${language.id}: ${fileName}: comments can be appended to every line offering it`, { skip: needsLanguage }, async () => {
            const original = await parseSource(language, fileName, text);
            const syntaxAt = syntaxResolver(language, original);
            const scanned = scanLines(original.lines, language.commentSyntax, (line, column) => syntaxAt(original.offsetAt(line, column)));
            const code = codeWithoutComments(original);
            for (const [line, lineText] of original.lines.entries()) {
                if (scanned[line]?.commentColumn !== undefined || !canAppendComment(original, line, language.commentSyntax, syntaxAt)) {
                    continue;
                }
                const syntax = syntaxAt(original.offsetAt(line, lineText.trimEnd().length));
                const change = computeCommentEdit(lineText, undefined, 'Appended', syntax);
                assert.ok(change);
                const changed = lineText.slice(0, change.startColumn) + change.replacement + lineText.slice(change.endColumn);
                const source = await parseSource(language, fileName, original.lines.with(line, changed).join('\n'));
                const place = `${fileName}:${line + 1} ${changed}`;
                assert.deepEqual(comments(language, source).filter((comment) => comment.text === 'Appended').map((comment) => comment.line), [line], place);
                assert.equal(codeWithoutComments(source), code, place);
            }
        });
    }
}

function comments(language: LanguageSupport, source: ParsedSource) {
    return extractInlineComments(source, language.commentSyntax, { includeStandalone: true, syntaxAt: syntaxResolver(language, source) });
}

/**
 * Kind and text of all tokens but comments, without the braces around JSX comments. Empty if there is no useful syntax tree:
 * for text-based languages, and where a golden source uses syntax that the grammar does not know.
 */
function codeWithoutComments(source: ParsedSource): string {
    if (source.tree === undefined || source.tree.rootNode.hasError) {
        return '';
    }
    const tokens: string[] = [];
    const cursor = source.tree.walk();
    for (let descend = true; ; ) {
        const isComment = cursor.nodeType.includes('comment');
        if (descend && !isComment && cursor.gotoFirstChild()) {
            continue;
        }
        if (descend && !isComment) {
            tokens.push(`${cursor.nodeType} ${cursor.nodeText.trim()}`);
        }
        descend = cursor.gotoNextSibling();
        if (!descend && !cursor.gotoParent()) {
            break;
        }
    }
    cursor.delete();
    return tokens.join('\n').replaceAll('{ {\n} }\n', '');
}
