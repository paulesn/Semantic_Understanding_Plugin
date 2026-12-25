import { compactLabel } from '../../core/lang/blockFactory.ts';
import { removePrefix, substringBefore, trim } from '../../core/text.ts';
import { tokenize } from './lexer.ts';
import { type Conditional, findConditionals, findIncludeGuard, selectTokens } from './preprocessor.ts';
import { CONDITION_LENGTH, type ParseResult, StatementParser } from './statementParser.ts';
import type { CppConstruct, CppStructure } from './structure.ts';
import type { Directive, TokenStream } from './tokens.ts';

/**
 * Recognizes the structure of the C or C++ file `text` without a compiler or an index.
 *
 * The scan is purely syntactic and never fails; malformed or unfinished code merely yields fewer constructs.
 */
export function scanStructure(text: string): CppStructure {
    const stream = tokenize(text);
    const conditionals = findConditionals(stream);
    const selection = selectTokens(stream.tokens, conditionals);

    const result: ParseResult = { constructs: [], functions: [], exits: [] };
    const main = new StatementParser(selection.main, result);
    main.parse();
    for (const fragment of selection.alternatives) {
        new StatementParser(fragment, result).parse(main.contextAt(fragment[0]?.start ?? 0));
    }

    const statements = result.constructs.sort(compareConstructs);
    const includeGuard = findIncludeGuard(stream, conditionals);
    const directives = [
        ...conditionals.filter((conditional) => conditional !== includeGuard).flatMap(conditionalConstructs),
        ...regionConstructs(stream),
    ];
    return {
        stream,
        constructs: [...statements, ...withoutCrossings(directives, statements)].sort(compareConstructs),
        functions: result.functions.sort((a, b) => a.startLine - b.startLine),
        exits: result.exits.sort((a, b) => a.offset - b.offset),
    };
}

/** Orders constructs by position, enclosing ones first. */
function compareConstructs(a: CppConstruct, b: CppConstruct): number {
    return a.startOffset - b.startOffset || b.endOffset - a.endOffset;
}

/** The construct for a finished conditional, plus one for each of its `#elif` and `#else` sections. */
function conditionalConstructs({ opening, branches, end }: Conditional): CppConstruct[] {
    if (end === undefined) {
        return [];
    }
    const label = directiveLabel(opening);
    const sections = branches.slice(1).map(({ directive }, index) => {
        const next = branches[index + 2]?.directive ?? end;
        return preprocessorConstruct(directive, next.start, next.line - 1, {
            label: directiveLabel(directive),
            details: [`Alternative to: ${label}`],
            bodyLine: directive.endLine,
        });
    });
    return [preprocessorConstruct(opening, end.end, end.endLine, { label }), ...sections];
}

/** `#pragma region <name>` ... `#pragma endregion`, also in the C#-like spelling `#region`. */
function regionConstructs(stream: TokenStream): CppConstruct[] {
    const regions: CppConstruct[] = [];
    const open: Directive[] = [];
    for (const directive of stream.directives) {
        const words = directive.name === 'pragma' ? directive.argument : `${directive.name} ${directive.argument}`;
        const keyword = substringBefore(words, ' ');
        if (keyword === 'region') {
            open.push(directive);
        } else if (keyword === 'endregion') {
            const start = open.pop();
            if (start !== undefined) {
                const isPragma = start.name === 'pragma';
                regions.push(
                    preprocessorConstruct(start, directive.end, directive.endLine, {
                        label: isPragma ? '#pragma region' : '#region',
                        explicitName: (isPragma ? trim(removePrefix(start.argument, 'region')) : start.argument) || undefined,
                    }),
                );
            }
        }
    }
    return regions;
}

function preprocessorConstruct(
    opening: Directive,
    endOffset: number,
    endLine: number,
    properties: Pick<CppConstruct, 'label' | 'details' | 'bodyLine' | 'explicitName'>,
): CppConstruct {
    return { kind: 'PREPROCESSOR', startOffset: opening.start, endOffset, startLine: opening.line, endLine, ...properties };
}

function directiveLabel({ name, argument }: Directive): string {
    return argument === '' ? `#${name}` : `#${name} ${compactLabel(argument, CONDITION_LENGTH)}`;
}

/**
 * Drops the `directives` that overlap a statement without one containing the other, for example the `#ifdef __cplusplus`
 * around the opening line of an `extern "C" {` block. Folds must be properly nested, and the code structure is more
 * useful than the conditional.
 */
function withoutCrossings(directives: readonly CppConstruct[], statements: readonly CppConstruct[]): CppConstruct[] {
    const multiLine = statements.filter((it) => it.endLine > it.startLine);
    const byStart = multiLine.toSorted((a, b) => a.startLine - b.startLine);
    const byEnd = multiLine.toSorted((a, b) => a.endLine - b.endLine);
    return directives.filter((directive) => {
        const { startLine, endLine } = directive;
        const leavesAtEnd = someWithin(byStart, directive, (it) => it.startLine, (it) => it.endLine > endLine);
        const entersAtStart = someWithin(byEnd, directive, (it) => it.endLine, (it) => it.startLine < startLine);
        return !leavesAtEnd && !entersAtStart;
    });
}

/** Whether `predicate` holds for one of the `sorted` constructs whose `key`, by which they are sorted, is a line of `directive`. */
function someWithin(
    sorted: readonly CppConstruct[],
    directive: CppConstruct,
    key: (construct: CppConstruct) => number,
    predicate: (construct: CppConstruct) => boolean,
): boolean {
    let low = 0;
    let high = sorted.length;
    while (low < high) {
        const middle = (low + high) >> 1;
        const construct = sorted[middle];
        if (construct !== undefined && key(construct) < directive.startLine) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    for (let index = low; index < sorted.length; index++) {
        const construct = sorted[index];
        if (construct === undefined || key(construct) > directive.endLine) {
            return false;
        }
        if (predicate(construct)) {
            return true;
        }
    }
    return false;
}
