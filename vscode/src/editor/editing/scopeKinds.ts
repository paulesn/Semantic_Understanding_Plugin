import type { Bracket, CodeLines } from './codeLines.ts';

/** What the lines around a block consist of. */
export type ScopeKind =
    /** Declarations on the top level of a file or namespace. */
    | 'FILE'
    /** Members of a class or the like. */
    | 'MEMBERS'
    /** Statements. */
    | 'CODE'
    /** Branches of a `switch`, `match`, or `when`. */
    | 'CASES'
    /** Arguments, elements, properties, or constants, mostly separated by commas. */
    | 'LIST'
    /** Children of a JSX element. */
    | 'MARKUP';

type HeaderRule = readonly [header: RegExp, kind: ScopeKind];

/**
 * What the braces behind a header (see `CodeLines.headerOf`) contain; the first match counts, and `CODE` is the default.
 *
 * Kotlin and Java separate the constants of an enum from its members by a semicolon: this is about the constants.
 */
const BRACES: Readonly<Record<string, readonly HeaderRule[]>> = {
    cpp: [
        [/\brequires(?:\(\))?$/, 'LIST'],
        [/(?:[=([,]|\w\[\]|\breturn)$/, 'LIST'],
        [/\bswitch\(\)$/, 'CASES'],
        [/(?:\)|\[\])(?: (?:const|noexcept|override|final|mutable|try))*$|->|\b(?:else|do|try)$/, 'CODE'],
        [/\benum\b/, 'LIST'],
        [/\bnamespace\b|\bextern$/, 'FILE'],
        [/\b(?:class|struct|union)\b/, 'MEMBERS'],
        [/[\w>]$/, 'LIST'],
    ],
    java: [
        [/\bswitch\(\)$/, 'CASES'],
        [/(?<![.\w])enum \w/, 'LIST'],
        [/(?<![.\w])(?:class|interface|record) \w|\bnew [\w.<>?, @]+\(\)$/, 'MEMBERS'],
        [/[=([,\]]$/, 'LIST'],
    ],
    kotlin: [
        [/\bwhen(?:\(\))?$/, 'CASES'],
        [/(?<![.\w:])enum class\b/, 'LIST'],
        [/(?<![.\w:])(?:class|interface|object)\b/, 'MEMBERS'],
    ],
    rust: [
        [/\bmatch\b/, 'CASES'],
        // Literal of a struct, whose name is not preceded by a keyword
        [/^(?!.*\b(?:if|while|for|match|fn|impl|trait|struct|enum|union|mod|extern)\b)(?:.*(?:[^\w\s>)\]"'] ?|=> ?|\breturn ))?(?!(?:loop|unsafe|async|const|else|move)\b)[A-Za-z_]\w*(?:::\w+)*(?:(?:::)?<.*>)?$/, 'LIST'],
        [/^\W*(?:pub(?:\(\))? |unsafe |default )*(?:impl|trait|extern\b(?!.*\bfn))\b/, 'MEMBERS'],
        [/\bfn\b|->/, 'CODE'],
        [/!(?: ?\w+)?$|\b(?:struct|enum|union|use)\b|::$/, 'LIST'],
        [/\bmod \w+$/, 'FILE'],
        [/\b(?:if|while|for|loop|else|unsafe|async|move|const)\b|\|$/, 'CODE'],
        [/\b[A-Z]\w*(?:<.*>)?$/, 'LIST'],
    ],
    tsjs: [
        [/\bswitch\(\)$/, 'CASES'],
        [/\bcase\b.*:$|\bdefault:$/, 'CODE'],
        [/(?:[=([,:?<|&]|\b(?:const|let|var|return|default|export|import|type|new|yield|await|in|of))$/, 'LIST'],
        [/(?<![.\w$])(?:interface|enum) \w/, 'LIST'],
        [/(?<![.\w$])class\b(?! ?=)/, 'MEMBERS'],
        [/(?<![.\w$])(?:namespace|module)(?: |$)|\bdeclare global$/, 'FILE'],
        [/^[^)]*(?<!=)>$/, 'LIST'],
    ],
};

/** Languages in which a `;` separates the constants of an enum from its other members. */
const ENUMS_WITH_MEMBERS: ReadonlySet<string> = new Set(['java', 'kotlin']);

const MODIFIER = '(?:public|protected|private|internal|abstract|final|sealed|non-sealed|static|strictfp|open|data|value|inner|inline|suspend|tailrec|operator|infix|const|lateinit|override|expect|actual|external|fun)';
const MODIFIERS = String.raw`(?:${MODIFIER}\s+)*`;

/** Line consisting of modifiers whose declaration stands below. */
export const KOTLIN_MODIFIERS = new RegExp(String.raw`^\s*${MODIFIER}(?:\s+${MODIFIER})*$`);

const KOTLIN_DECLARATION = new RegExp(`^${MODIFIERS}(?:fun|val|var|class|interface|object|enum|annotation|typealias)\\b`);

/** Annotations, attributes, and template headers in front of a declaration on the same line. */
const ANNOTATIONS = /^(?:(?:@(?!interface\b)[\w.:]+(?:\((?:[^()]|\([^()]*\))*\))?|\[\[.*?\]\]|#\[.*?\]|template ?<.*?>(?= ?[a-z]))\s*)+/;

/** Code that can stand in several kinds of scopes, by how it begins without its annotations. */
const EXCHANGEABLE: Readonly<Record<string, readonly (readonly [scopes: readonly ScopeKind[], code: RegExp])[]>> = {
    // Not "struct A b;", which is a field or variable
    cpp: [[['FILE', 'MEMBERS', 'CODE'], /^(?:typedef |(?!(?:class|struct|union|enum)\s+(?!class\b|struct\b)[\w:]+(?:<.*>)?[\s*&]+\w+\s*[;,[]))(?:class|struct|union|enum|using)\b(?!.*[)=])/]],
    java: [[['FILE', 'MEMBERS'], new RegExp(`^${MODIFIERS}(?:class|interface|enum|record|@interface)\\b`)]],
    kotlin: [
        [['FILE', 'MEMBERS'], KOTLIN_DECLARATION],
        [['FILE', 'MEMBERS', 'CODE'], /^(?:(?:suspend|inline|tailrec|data)\s+)*(?:fun|class)\b/],
    ],
    rust: [
        [['FILE', 'CODE'], /^(?:pub(?:\([^)]*\))?\s+)?(?:(?:const|async|unsafe|extern(?:\s*"\w*")?)\s+)*(?:fn|struct|enum|union|trait|impl|mod|use|static|const|type)\b/],
        [['FILE', 'MEMBERS', 'CODE'], /^(?:pub(?:\([^)]*\))?\s+)?(?:(?:const|async|unsafe|extern(?:\s*"\w*")?)\s+)*(?:fn|const|type)\b/],
    ],
    tsjs: [[['FILE', 'CODE'], /^(?!(?:export|import|declare)\b)/]],
};

/** Constructor, destructor, or static initializer, which only makes sense in its own class. */
const CONSTRUCTOR: Readonly<Record<string, RegExp>> = {
    cpp: /^(?:(?:explicit|constexpr|inline|virtual)\s+)*~?\w+\s*\(/,
    java: /^(?:(?:public|protected|private)\s+)?\w+\s*[({]/,
    kotlin: /^(?:\w+\s+)?constructor\s*\(/,
    tsjs: /^(?:\w+\s+)?constructor\s*\(/,
};

/** Labels in front of the statements of a branch. */
export const CASE_LABEL = /^(?:case|default)\b/;

/** Languages whose branches do not have scopes of their own. */
const LABELLED_BRANCHES: ReadonlySet<string> = new Set(['cpp', 'java', 'tsjs']);

/** Beginning of a JSX tag, or the end of one that spans several lines. */
const MARKUP_TAG = /^(?:<(?:>|[A-Za-z])|>$)/;

/** Beginning of a line that JavaScript may join with the one above it. */
const JOINING_START = /^[([`]/;

/** Header of braces behind which a statement is complete: a block, declaration, or control structure. */
const STATEMENT_WITH_BODY =
    /^\W*(?:\w+:)?$|^\W*(?:(?:export|default|async|abstract|declare|const) )*(?:function|class|interface|enum|namespace|module|if|for|while|do|else|try|catch|finally|switch)\b/;

/** The kind of scope that the block beginning with the line of code `line` is in. */
export function scopeKindAt(code: CodeLines, line: number): ScopeKind {
    const { id, commentSyntax } = code.language;
    const text = code.headOf(line);
    const bracket = code.bracketAround(line);
    if (commentSyntax.indentationBased) {
        const isCase = CASE_LABEL.test(text) && /^match\b.*:$/.test(code.codeOf(lineAround(code, line) ?? -1).trim());
        return bracket !== undefined ? 'LIST' : isCase ? 'CASES' : 'CODE';
    }
    const tag = id === 'tsjs' ? lineAround(code, line) : undefined;
    if (tag !== undefined && MARKUP_TAG.test(code.textOf(tag))) {
        return isTagClosed(code, tag, line) ? 'MARKUP' : 'LIST';
    }
    if (bracket === undefined) {
        return id === 'kotlin' && !isKotlinDeclaration(text) ? 'CODE' : 'FILE';
    }
    const kind = kindOfBracket(code, bracket);
    const end = kind === 'LIST' ? endOfConstants(code, bracket) : undefined;
    if (end !== undefined && line > end) {
        return 'MEMBERS';
    }
    return kind === 'CASES' && LABELLED_BRANCHES.has(id) && !CASE_LABEL.test(text) ? 'CODE' : kind;
}

/** Whether a Kotlin declaration begins with `text`, which may have annotations in front of it. */
export function isKotlinDeclaration(text: string): boolean {
    return KOTLIN_DECLARATION.test(text.replace(ANNOTATIONS, ''));
}

/** Whether the JSX tag beginning on the line `tag` ends above `line`, which is one of its children then and not an attribute. */
function isTagClosed(code: CodeLines, tag: number, line: number): boolean {
    for (let end = tag; end < line; end++) {
        if (code.depthOf(end + 1) === code.depthOf(tag) && /(?<!=)>$/.test(code.codeOf(end))) {
            return true;
        }
    }
    return false;
}

/** The closest line of code above `line` between the same brackets that is indented less, if there is one. */
export function lineAround(code: CodeLines, line: number): number | undefined {
    const bracket = code.bracketAround(line);
    for (let above = line - 1; above >= 0 && code.depthOf(above) >= (bracket?.depth ?? 0); above--) {
        const isAligned = code.isCodeAt(above, 'start') && !code.hasNoCode(above) && !code.isDirective(above) && !code.isSpliced(above);
        if (isAligned && code.bracketAround(above) === bracket && code.indentOf(above) < code.indentOf(line)) {
            return above;
        }
    }
    return undefined;
}

/** Line of the semicolon between the constants of an enum and its other members, if `bracket` opens one with both. */
export function endOfConstants(code: CodeLines, bracket: Bracket): number | undefined {
    return opensEnum(code, bracket) ? code.semicolonIn(bracket) : undefined;
}

/** Whether `bracket` opens an enum whose constants can have members of their own. */
function opensEnum(code: CodeLines, bracket: Bracket): boolean {
    return ENUMS_WITH_MEMBERS.has(code.language.id) && bracket.char === '{' && /\benum\b/.test(code.headerOf(bracket));
}

function kindOfBracket(code: CodeLines, bracket: Bracket): ScopeKind {
    const header = bracket.char === '{' ? code.headerOf(bracket) : '';
    const { outer } = bracket;
    if (bracket.char !== '{' || (header === '{' && outer !== undefined && kindOfBracket(code, outer) === 'LIST')) {
        return 'LIST';
    }
    if (outer !== undefined && opensEnum(code, outer) && bracket.line <= (code.semicolonIn(outer) ?? Infinity)) {
        return 'MEMBERS';
    }
    return BRACES[code.language.id]?.find(([pattern]) => pattern.test(header))?.[1] ?? 'CODE';
}

/** Whether code of a scope of the kind `from` that begins with `text` can also stand in another scope of the kind `to`. */
export function canChangeScope(languageId: string, text: string, from: ScopeKind, to: ScopeKind): boolean {
    const code = text.replace(ANNOTATIONS, '');
    if (from === to) {
        return from !== 'LIST' && from !== 'CASES' && !(from === 'MEMBERS' && CONSTRUCTOR[languageId]?.test(code) === true);
    }
    return (EXCHANGEABLE[languageId] ?? []).some(([scopes, pattern]) => scopes.includes(from) && scopes.includes(to) && pattern.test(code));
}

/**
 * The number of statements in a script that JavaScript takes for the rest of the one above them, because that does not end
 * with a semicolon and they begin with a bracket or template literal.
 */
export function countJoinedStatements(code: CodeLines): number {
    return code.lines.filter((_, line) => {
        const isCandidate = code.isCodeAt(line, 'start') && !code.hasNoCode(line) && JOINING_START.test(code.textOf(line));
        const above = isCandidate ? code.previousCodeLine(line) : undefined;
        return above !== undefined && ['FILE', 'CODE'].includes(scopeKindAt(code, line)) && endsWithExpression(code, above);
    }).length;
}

function endsWithExpression(code: CodeLines, line: number): boolean {
    const bracket = code.bracketClosedBy(line);
    return bracket?.char === '{' ? !STATEMENT_WITH_BODY.test(code.headerOf(bracket)) : /[\w$)\]"'`]$/.test(code.codeOf(line));
}
