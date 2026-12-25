import { containsLine, type LineRange } from '../../core/blocks/models.ts';
import { isMarker, opensDescription } from '../../core/blocks/parser.ts';
import { isToolDirective } from '../../core/lang/toolDirectives.ts';
import { hasLetterOrDigit, trim, trimStart } from '../../core/text.ts';
import { type CodeCharacter, CodeLines, HEADER_CLAUSE, KOTLIN_CONSTRUCTOR, LEADING_OPERATOR, UNFINISHED } from './codeLines.ts';
import { type OutlineNode, rangeOf } from './outline.ts';
import { canChangeScope, CASE_LABEL, endOfConstants, isKotlinDeclaration, lineAround, KOTLIN_MODIFIERS, type ScopeKind, scopeKindAt } from './scopeKinds.ts';

/** What a line is to the scope a block is in. */
type LineRole =
    /** Blank line, between statements or inside of one. */
    | 'BLANK'
    /** First line of something standing directly in the scope: a statement, member, element, attribute, or comment. */
    | 'START'
    /** Rest of what started above: its body, a wrapped line, or an `else` or `catch` clause with the comments above it. */
    | 'CONTINUED'
    /** Not in the scope, such as the line opening it, or something nothing can be moved across. */
    | 'BOUNDARY';

/** Languages in which a line without `;`, `,`, or a bracket at its end is not a complete statement or member. */
const TERMINATED_LANGUAGES: ReadonlySet<string> = new Set(['cpp', 'java', 'rust']);

/** End of a line that is not a complete statement in these languages. */
const UNTERMINATED = /[\w*&>"]$|__attribute__[ \t]*\(.*\)$/;

/** Clause of the statement above it, but not an "else ->" branch of a Kotlin "when". */
const CLAUSE = /^(?:else\b(?![ \t]*->)|elif\b|except\b|catch\b|finally\b)/;

/** Loop of a Python comprehension. */
const COMPREHENSION = /^(?:async[ \t]+)?for\b/;

/** Beginning of a function or class in Python. */
const PYTHON_SCOPE = /^(?:(?:async[ \t]+)?def|class)\b/;

/** Python statement that only functions can contain. */
const RETURN = /^[ \t]*(?:return|yield)\b|[=(][ \t]*yield\b/;

/** Continues an expression between brackets, such as a comprehension. */
const PYTHON_OPERATOR = /^(?:for|async[ \t]+for|if|else|and|or|in|is|not[ \t]+in)\b/;

/** End of a JSX tag. */
const TAG_END = /^(?:<\/|\/?>)/;

/** Declarations that have to come before all others in their file. */
const FILE_HEADER = /^(?:package|import|from)[ \t]+[^( \t]|^@file:|^#[ \t]*(?:include|pragma[ \t]+once)\b|^#!(?!\[)|^['"]use /;

/** Attribute of the Rust file or block containing it. */
const INNER_ATTRIBUTE = /^#!\[/;

/** Call of another constructor, which has to be the first statement. */
const CONSTRUCTOR_CALL = /^(?:super|this)[ \t]*\(/;

/** Python string that documents the module, class, or function it is the first statement of. */
const DOCSTRING = /^[rRuU]?["']{3}/;

/** Declaration of the encoding of a Python file, which is only recognized on its first two lines. */
const ENCODING = /coding[:=]/;

/** Documentation of the next declaration, but not a ruler. */
const DOC_COMMENT = /^(?:\/\*[*!](?!\*)|\/\/[/!](?!\/))/;

/** Comment that only concerns the next line or statement. */
const NEXT_LINE_DIRECTIVE =
    /-next(?:-line)?\b|\bNOLINTNEXTLINE\b|@ts-(?:ignore|expect-error)\b|(?:prettier|biome)-ignore\b(?!-)|\bnoinspection\b|\b(?:istanbul|c8|v8)[ \t]+ignore[ \t]+(?:next|if|else)\b|\bcppcheck-suppress\b(?!-)|\blanguage=/;

/** Delimiter a comment begins with, and what decorates its first line. */
const COMMENT_START = /^(?:\/[/*]|#)[/*!#\s]*/;

/** Notice about the whole file, whatever is below it. */
const LEGAL_NOTICE = /\bSPDX-License-Identifier|\bCopyright[ \t]+(?:\(c\)|©|\d{4})/i;

/** Remark at the end of a branch, which looks like a comment about the next one. */
const FALL_THROUGH = /\bfall(?:s|ing)?[ \t-]?thr(?:ough|u)\b/i;

/** Preprocessor directive that only concerns the next statement. */
const NEXT_STATEMENT_PRAGMA = /^#[ \t]*pragma[ \t]+(?:omp|acc|unroll|nounroll|ivdep|GCC[ \t]+(?:unroll|ivdep)|clang[ \t]+loop)\b/;

/** Place in a sequence of statements, such as `case 1:`, `public:`, or the target of a jump, which is `name@` in Kotlin. */
const LABEL = /^(?:(?:case|default)\b.*|(?:(?:public|protected|private)[ \t]+)?[A-Za-z_]\w*[ \t]*):$|^[A-Za-z_]\w*@$/;

/** Statements that `break` and `continue` can refer to by a label above them. */
const LABELLED_STATEMENT = /^(?:for|while|do|switch|if)\b|^\{/;

/** Expressions and items that are complete statements in Rust without a semicolon if they end with a brace. */
const RUST_STATEMENT =
    /^(?:if|match|loop|while|for|unsafe|const|pub|fn|struct|enum|union|trait|impl|mod|extern|static|async[ \t]+(?:unsafe[ \t]+)?fn)\b|^'\w+:|^\{|^[\w:]+!/;

/** Beginning of a Rust item, which has no value. */
const RUST_ITEM = /^(?:pub\b|(?:(?:const|async|unsafe|extern(?:[ \t]*"\w*")?)[ \t]+)*(?:fn|struct|enum|union|trait|impl|mod|static)\b|extern\b|macro_rules!)/;

/** Header of a Rust block whose value is assigned to something. */
const ASSIGNED_BLOCK = /(?:^|[^=!<>])= ?(?:unsafe)?$/;

/** Declaration of a TypeScript function or method up to its parameters. */
const FUNCTION_NAME = /^(?:(?:export|default|declare|async|public|protected|private|static|abstract|override)\s+)*(function\s+)?([\w$]+)\s*[(<]/;

/** Name of a variable behind the body of its type, but not an attribute like `__packed`. */
const DECLARATOR = /^\}\s*[*&]*\s*(?!__)\w+\s*[;,[=]/;

/** Macro on a line of its own, such as one beginning a namespace. */
const MACRO_CALL = /^\s*[A-Z_][A-Z0-9_]*(?:\(.*\))?$/;

/** What can follow a closing brace without beginning a statement. */
const REST_OF_STATEMENT = /^(?:[{(;,)\]}]|as\b)/;

/** Header of a Kotlin class that may go on with its constructor. */
const KOTLIN_CLASS_HEADER = /(?<![.\w:])class \w[^={}]*$/;

/** Annotation, attribute, or template header up to its arguments. */
const ANNOTATION_NAME = /^(?:@[\w.:]+|(?:__attribute__|__declspec|alignas)(?=[ \t]*\()|#(?=\[)|(?=\[\[)|template(?=[ \t]*<)|requires(?:[ \t]+requires)?(?:[ \t]*\([^()]*\))?(?=[ \t]*[({]))[ \t]*/;

/**
 * The lines around a block as seen from the scope the block is in.
 *
 * Works on brackets, indentation, and a few keywords, so that it behaves the same in all languages and also while the
 * code does not parse. When in doubt, lines are attributed to the statement above them: moving a block across too much
 * is better than moving it into the middle of something.
 */
export class ScopeLines {
    readonly #code: CodeLines;
    #block: LineRange;
    readonly #siblings: readonly LineRange[];
    readonly #parent: OutlineNode | undefined;
    readonly #depth: number;
    readonly #indent: number;
    /** Number of `#if` groups around the scope. */
    readonly #groups: number;
    /** What the scope consists of. */
    readonly #kind: ScopeKind;
    /** Description of the parent if it is located inside of it, such as a docstring or the comments below a marker. */
    readonly #parentDescription: LineRange | undefined;
    /** Last line of the constants if the parent is an enum with other members as well. */
    readonly #endOfConstants: number | undefined;

    /** @param siblings Nodes with the same parent as `node`, including itself. */
    constructor(code: CodeLines, node: OutlineNode, siblings: readonly OutlineNode[]) {
        this.#code = code;
        this.#block = rangeOf(node.block);
        this.#siblings = siblings.filter((sibling) => sibling !== node).map((sibling) => rangeOf(sibling.block));
        this.#parent = node.parent;
        this.#depth = code.depthOf(this.#block.start);
        this.#groups = code.groupsAround(this.#block.start);
        this.#indent = code.indentOf(this.#indentingLine());
        const bracket = code.bracketAround(this.#block.start);
        this.#endOfConstants = bracket && endOfConstants(code, bracket);
        this.#kind = scopeKindAt(code, this.#declaringLines()[0] ?? this.alignedLine);
        this.#parentDescription = node.parent && (node.parent.block.docLines ?? this.#findStepDescription(node.parent.block.startLine));
        this.#block = { start: this.#attachedStart(), end: node.block.endLine };
    }

    /** Lines of the block, including annotations above it that belong to a statement of which the block is the main part. */
    get movedLines(): LineRange {
        return this.#block;
    }

    /** Line of the block that is indented like its scope, unlike preprocessor directives. */
    get alignedLine(): number {
        return this.#alignedLineOf(this.#block);
    }

    /** Whether the items of the scope are separated by commas. */
    get hasSeparators(): boolean {
        return this.#kind === 'LIST' || (this.#kind === 'CASES' && this.#code.language.id === 'rust');
    }

    /** Whether a statement, member, or element begins with the block, so that another one can be put in front of it. */
    get isStart(): boolean {
        const { start, end } = this.#block;
        const code = this.#code;
        const first = code.firstCodeLine(start, end);
        if (!code.isCodeAt(start, 'start') || code.isSpliced(start) || (code.isConditional(start) && !code.opensGroup(start))) {
            return false;
        }
        const isInside = first !== undefined && (code.isInterpolation(first) || code.lowestDepthOf(first) < this.#depth);
        return !isInside && (first === undefined || !this.#continuesStatement(first));
    }

    /** Whether the block can be cut out without tearing a statement, literal, or bracket pair apart. */
    get isSeparable(): boolean {
        const { end } = this.#block;
        const code = this.#code;
        const next = code.firstCodeLine(end + 1);
        const isEnd = code.isCodeAt(end, 'end') && !code.isSpliced(end + 1) && (next === undefined || this.#roleOf(next) !== 'CONTINUED');
        // A step can begin inside of the block and end below it, or the other way round
        const isOverlapped = this.#siblings.some((sibling) => containsLine(this.#block, sibling.start) !== containsLine(this.#block, sibling.end));
        return this.isStart && isEnd && !isOverlapped && code.isBalanced(this.#block);
    }

    /**
     * Whether the block is only a part of a statement or declaration, such as an accessor of a Kotlin property or the body of
     * an `if` without braces.
     */
    get isPart(): boolean {
        const code = this.#code;
        const { id, commentSyntax } = code.language;
        const isItem = commentSyntax.indentationBased || ['LIST', 'CASES', 'MARKUP'].includes(this.#kind);
        const around = isItem ? undefined : lineAround(code, this.alignedLine);
        if (around === undefined || this.#isLabel(around)) {
            return false;
        }
        // Where statements end with a character, what follows a complete one is just indented untidily
        const above = code.codeBefore(this.alignedLine);
        return id === 'kotlin' || !(/[;{}]$/.test(above) || (id === 'cpp' && MACRO_CALL.test(above)));
    }

    /** Whether the scope would be empty without the block although the language does not allow that. */
    get isOnlyStatement(): boolean {
        const code = this.#code;
        const above = code.lastCodeLine(this.#block.start - 1);
        const below = code.firstCodeLine(this.#block.end + 1);
        const isFirst = above !== undefined && code.codeOf(above).endsWith(':') && code.indentOf(above) < this.#indent;
        const isLast = below === undefined || code.indentOf(below) < this.#indent;
        return code.language.commentSyntax.indentationBased && isFirst && isLast;
    }

    /**
     * Returns the line to insert the block before in order to move it up: in front of the closest block above it in the
     * same scope or, if there is none, of the statement above it. Returns `undefined` for the first block of a scope.
     */
    lineAbovePrevious(): number | undefined {
        const { start } = this.#block;
        const sibling = this.#previousSibling();
        if (sibling !== undefined) {
            return this.lineBefore(sibling.start);
        }
        const above = this.#skipBlank(start - 1, -1);
        const statement = this.#statementStart(above);
        return statement === undefined ? undefined : this.lineBefore(statement);
    }

    /** Counterpart of `lineAbovePrevious` for moving the block down. */
    lineBelowNext(): number | undefined {
        const { end } = this.#block;
        const sibling = this.#nextSibling();
        if (sibling !== undefined) {
            return this.lineAfter(sibling.end);
        }
        let start = this.#skipBlank(end + 1, 1);
        if (this.#roleOf(start) !== 'START') {
            return undefined;
        }
        let next = this.lineAfter(start);
        // Comments, attributes, and the like go together with what they are written above of
        while (this.#introduces(start, next - 1) && this.#roleOf(next) === 'START') {
            start = next;
            next = this.lineAfter(start);
        }
        return next;
    }

    /** First line of the comments and attributes attached to what starts on `line`. */
    lineBefore(line: number): number {
        let first = line;
        let isDetached = false;
        for (let next = line; ; ) {
            const last = this.#skipBlank(next - 1, -1);
            const above = this.#statementStart(last);
            if (above === undefined || !this.#introduces(above, last)) {
                return first;
            }
            // Other than annotations, a comment above a blank line is not about what follows
            isDetached = this.#code.isComment(above) && (isDetached || last < next - 1);
            next = above;
            first = isDetached ? first : above;
        }
    }

    /** The line following everything that belongs to the statement reaching to or starting on `line`. */
    lineAfter(line: number): number {
        let next = line + 1;
        for (let below = next; ; below++) {
            const role = this.#roleOf(below);
            if (role === 'CONTINUED') {
                next = below + 1;
            } else if (role !== 'BLANK') {
                return next;
            }
        }
    }

    /** The line following the last statement of the scope. */
    lineAfterLast(): number {
        let next = this.#block.end + 1;
        for (let line = next; ; line++) {
            const role = this.#roleOf(line);
            if (role === 'BOUNDARY') {
                return next;
            }
            if (role !== 'BLANK') {
                next = line + 1;
            }
        }
    }

    /** Whether `other` is in the same scope. Moving the block there may take it into or out of a `@step`, for example. */
    isShared(other: ScopeLines): boolean {
        const code = this.#code;
        const [upper, lower] = other.#block.start < this.#block.start ? [other.#block, this.#block] : [this.#block, other.#block];
        const between = Array.from({ length: Math.max(lower.start - upper.end - 1, 0) }, (_, index) => upper.end + 1 + index);
        const leavesScope = between.some((line) => {
            const isDirective = code.isDirective(line);
            const isOtherBranch = code.isConditional(line) && !code.opensGroup(line) && code.groupsAround(line) === this.#groups;
            const isStatement = !code.hasNoCode(line) && !isDirective && code.isCodeAt(line, 'start') && code.depthOf(line) === this.#depth;
            return isOtherBranch || code.groupsAround(line) < this.#groups || (isStatement && code.indentOf(line) < this.#indent);
        });
        // The statements of a branch may be aligned with its label
        const isSameKind = (this.#kind === 'CASES') === (other.#kind === 'CASES');
        return isSameKind && this.#isAligned(other.#block) && this.#isInSection(other.#block.start) && !leavesScope;
    }

    /** Whether the block can become part of the scope that `other` is in when it is moved before `insertLine`. */
    suits(other: ScopeLines, insertLine: number): boolean {
        if (this.#kind === 'LIST' && other.#kind === 'LIST') {
            return this.#fitsList(insertLine);
        }
        const code = this.#code;
        const isSameClass = code.bracketAround(this.#block.start) === code.bracketAround(other.#block.start);
        if (isSameClass && this.#kind === 'MEMBERS' && other.#kind === 'MEMBERS') {
            return true;
        }
        const isExchangeable = this.#declaringLines()
            .filter((line, index) => index === 0 || !this.#continuesStatement(line))
            .every((line) => canChangeScope(code.language.id, code.headOf(line), this.#kind, other.#kind));
        return isExchangeable && (this.#kind === other.#kind || !this.#namesVariable());
    }

    /** Whether the block declares a variable or field together with its type in C++, as in `struct { ... } name;`. */
    #namesVariable(): boolean {
        const code = this.#code;
        const isTypedef = code.headOf(this.alignedLine).startsWith('typedef');
        return code.language.id === 'cpp' && !isTypedef && DECLARATOR.test(code.codeOf(this.#block.end).trim());
    }

    /** Whether the block does not become the body of something above `insertLine`, such as a macro without a semicolon. */
    canFollow(insertLine: number): boolean {
        const code = this.#code;
        const first = code.firstCodeLine(this.#block.start, this.#block.end);
        return first === undefined || !TERMINATED_LANGUAGES.has(code.language.id) || !this.#isBody(first, code.codeBefore(insertLine));
    }

    /** Whether the lines between the block and `insertLine` are complete statements, so that the block can jump over them. */
    canReach(insertLine: number): boolean {
        const { start, end } = this.#block;
        return this.#code.isBalanced(insertLine <= start ? { start: insertLine, end: start - 1 } : { start: end + 1, end: insertLine - 1 });
    }

    /** Whether the block, which returns or yields something, can only be moved into a function; `other` is not in one. */
    escapesFunction(other: ScopeLines): boolean {
        const code = this.#code;
        const { start, end } = this.#block;
        if (!code.language.commentSyntax.indentationBased || other.#isInFunction(other.alignedLine)) {
            return false;
        }
        const lines = Array.from({ length: end - start + 1 }, (_, index) => start + index);
        return lines.some((line) => RETURN.test(code.codeOf(line)) && !this.#isInFunction(line, start));
    }

    /** Last character of code within the lines `from`..`to`, not counting comments and preprocessor directives. */
    lastCharacter(from: number, to: number): CodeCharacter | undefined {
        return this.#code.lastCharacter(from, to);
    }

    /** Whether nothing but the end of the scope follows below `line`. */
    isLast(line: number): boolean {
        const code = this.#code;
        let next = code.firstCodeLine(line + 1);
        while (next !== undefined && code.isDirective(next)) {
            next = code.firstCodeLine(next + 1);
        }
        return next !== undefined && /^[)\]};]/.test(code.textOf(next));
    }

    /** Whether the item ending with `end` takes the remaining fields of a Rust struct from another one and has to come last. */
    isRemainder(end: CodeCharacter): boolean {
        const start = this.#statementStart(end.line) ?? end.line;
        return this.#code.language.id === 'rust' && this.#kind === 'LIST' && this.#code.textOf(start).startsWith('..');
    }

    /** Whether the expression ending with `end` is the value of the Rust code around it, which nothing may follow. */
    isResult(end: CodeCharacter): boolean {
        if (this.#code.language.id !== 'rust' || this.#kind !== 'CODE' || !this.isLast(end.line) || /[;,]/.test(end.char)) {
            return false;
        }
        const text = this.#code.textOf(this.#statementStart(end.line) ?? end.line);
        if (end.char !== '}' || !RUST_STATEMENT.test(text)) {
            return true;
        }
        if (RUST_ITEM.test(text)) {
            return false;
        }
        const bracket = this.#code.bracketAround(this.#block.start);
        return bracket?.char === '{' && returnsValue(this.#code.headerOf(bracket));
    }

    /**
     * First line of the block or, if there are annotations, comments about it that are not its description, or suppressions
     * of warnings right above it, of what precedes these.
     */
    #attachedStart(): number {
        const { start } = this.#block;
        const first = this.lineBefore(start);
        for (let line = first; line < start; line++) {
            const text = this.#code.textOf(line);
            const isAttached = this.#code.isComment(line)
                ? DOC_COMMENT.test(text) || NEXT_LINE_DIRECTIVE.test(text)
                : this.#roleOf(line) === 'START';
            if (isAttached) {
                return first;
            }
        }
        return this.#remarkStart(first);
    }

    /**
     * First line of the comments from `first` on that explain the code the block begins with. If the block begins with its
     * description instead, only rulers above that belong to it.
     */
    #remarkStart(first: number): number {
        const code = this.#code;
        const hasDescription = code.isComment(this.#block.start);
        if (hasDescription && DOC_COMMENT.test(code.textOf(this.#block.start))) {
            return this.#block.start;
        }
        let start: number | undefined = hasDescription ? this.#block.start : undefined;
        for (let next = this.#block.start; next > first; ) {
            const above = this.#statementStart(next - 1) ?? first;
            const text = code.lines.slice(above, next).map(trim).join('\n').replace(COMMENT_START, '');
            const isRuler = !hasLetterOrDigit(text);
            const isAboutOthers = isToolDirective(text) || LEGAL_NOTICE.test(text) || (this.#kind === 'CASES' && FALL_THROUGH.test(text));
            if (isAboutOthers || (hasDescription && !isRuler)) {
                break;
            }
            start = isRuler && start === undefined ? start : above;
            next = above;
        }
        return start ?? this.#block.start;
    }

    /** A line that is indented like the scope: one of the block or, if it consists of directives only, the one below it. */
    #indentingLine(): number {
        const code = this.#code;
        const { alignedLine } = this;
        const isMisleading = (line: number | undefined): line is number => line !== undefined && code.isDirective(line);
        let line = isMisleading(alignedLine) ? code.firstCodeLine(this.#block.end + 1) : alignedLine;
        while (isMisleading(line)) {
            line = code.firstCodeLine(line + 1);
        }
        const isInScope = line !== undefined && code.depthOf(line) === this.#depth && code.lowestDepthOf(line) === this.#depth;
        return line !== undefined && isInScope ? line : alignedLine;
    }

    /** Lines of the block on which statements, members, or elements begin, not counting the annotations above these. */
    #declaringLines(): number[] {
        const { start, end } = this.#block;
        const code = this.#code;
        const lines = Array.from({ length: end - start + 1 }, (_, index) => start + index);
        const declaring = lines.filter((line) => {
            const isOutside = code.depthOf(line) === this.#depth && code.lowestDepthOf(line) === this.#depth && code.indentOf(line) === this.#indent;
            return isOutside && !code.hasNoCode(line) && !code.isDirective(line) && !this.#isAnnotation(trim(code.codeOf(line)));
        });
        return declaring.length > 0 ? declaring : [this.alignedLine];
    }

    #previousSibling(): LineRange | undefined {
        for (let line = this.#block.start - 1; this.#roleOf(line) !== 'BOUNDARY'; line--) {
            const sibling = this.#siblings.find(({ start, end }) => end === line && this.#isInScope({ start, end }));
            if (sibling !== undefined) {
                return sibling;
            }
        }
        return undefined;
    }

    #nextSibling(): LineRange | undefined {
        for (let line = this.#block.end + 1; this.#roleOf(line) !== 'BOUNDARY'; line++) {
            const sibling = this.#siblings.find(({ start, end }) => start === line && this.#isInScope({ start, end }));
            if (sibling !== undefined) {
                return sibling;
            }
        }
        return undefined;
    }

    /** Whether `range`, which shares its parent with the block, also stands directly in the same scope. */
    #isInScope(range: LineRange): boolean {
        return this.#code.isBalanced(range) && this.#isAligned(range);
    }

    /** Whether something begins with `range` that stands in the same brackets and at the same indentation as the block. */
    #isAligned(range: LineRange): boolean {
        const code = this.#code;
        return (
            code.bracketAround(range.start) === code.bracketAround(this.#block.start) &&
            code.groupsAround(range.start) === this.#groups &&
            code.indentOf(this.#alignedLineOf(range)) === this.#indent &&
            !this.#continuesStatement(code.firstCodeLine(range.start, range.end) ?? range.start)
        );
    }

    /** Start of the statement containing `line`, or `undefined` outside of the scope. */
    #statementStart(line: number): number | undefined {
        let start = line;
        while (['CONTINUED', 'BLANK'].includes(this.#roleOf(start))) {
            start--;
        }
        return this.#roleOf(start) === 'START' ? start : undefined;
    }

    #skipBlank(from: number, step: 1 | -1): number {
        let line = from;
        while (this.#roleOf(line) === 'BLANK') {
            line += step;
        }
        return line;
    }

    #roleOf(line: number): LineRole {
        const code = this.#code;
        const isInParent = this.#parent === undefined || containsLine(rangeOf(this.#parent.block), line);
        if (code.lines[line] === undefined || !isInParent || !this.#isInSection(line)) {
            return 'BOUNDARY';
        }
        if (code.isCodeAt(line, 'start') && code.isBlank(line)) {
            return 'BLANK';
        }
        if (!code.isCodeAt(line, 'start') || code.isInterpolation(line) || code.isSpliced(line)) {
            return 'CONTINUED';
        }
        const groups = code.groupsAround(line);
        if (groups !== this.#groups) {
            return groups < this.#groups ? 'BOUNDARY' : 'CONTINUED';
        }
        const depth = code.depthOf(line);
        const isOtherBranch = code.isConditional(line) && !code.opensGroup(line);
        if (isOtherBranch || depth < this.#depth || code.lowestDepthOf(line) < this.#depth) {
            return 'BOUNDARY';
        }
        const indent = code.indentOf(line);
        const isDirective = code.isDirective(line);
        // Below a blank line, a comment is not the rest of one behind the code above, however it is indented
        const isIndentedAtWill = code.isComment(line) && code.isBlank(line - 1) && !code.language.commentSyntax.indentationBased;
        if (depth > this.#depth || (indent > this.#indent && !isDirective && !isIndentedAtWill && !this.#isUntidy(line))) {
            return 'CONTINUED';
        }
        if (this.#isFixed(line) || (this.#isFence(line) && !this.#siblings.some((sibling) => containsLine(sibling, line)))) {
            return 'BOUNDARY';
        }
        if (isDirective || code.isComment(line)) {
            return this.#roleOfSeparator(line);
        }
        if (indent < this.#indent && !this.#isIndentedAtWill) {
            return 'BOUNDARY';
        }
        return this.#continuesStatement(line) ? 'CONTINUED' : 'START';
    }

    /** Whether `line` and the block are on the same side of the semicolon in an enum that has other members than constants. */
    #isInSection(line: number): boolean {
        const constants = this.#endOfConstants;
        return constants === undefined || line <= constants === this.#block.start <= constants;
    }

    /** The role of a comment or preprocessor directive, which depends on the code below it. */
    #roleOfSeparator(line: number): LineRole {
        const code = this.#code;
        let next = code.firstCodeLine(line + 1);
        while (next !== undefined && code.isDirective(next)) {
            next = code.firstCodeLine(next + 1);
        }
        const nextIndent = next === undefined ? 0 : code.indentOf(next);
        // In other languages, comments can be indented at will, unless they are about something below a scope without brackets
        const isNextInBrackets = next !== undefined && code.lowestDepthOf(next) === this.#depth;
        const canEndAbove = code.language.commentSyntax.indentationBased || (isNextInBrackets && !this.#isIndentedAtWill);
        if (canEndAbove && nextIndent < this.#indent) {
            return code.indentOf(line) < this.#indent ? 'BOUNDARY' : 'START';
        }
        if (next === undefined || code.depthOf(next) < this.#depth || code.lowestDepthOf(next) < this.#depth) {
            return 'START';
        }
        const isInside = code.depthOf(next) > this.#depth || (nextIndent > this.#indent && !code.isDirective(line) && !this.#isUntidy(next));
        return isInside || (nextIndent >= this.#indent && this.#continuesStatement(next)) ? 'CONTINUED' : 'START';
    }

    /** Whether the scope consists of members, which are never nested without brackets, except for accessors in Kotlin. */
    get #isIndentedAtWill(): boolean {
        return this.#kind === 'MEMBERS' && this.#code.language.id !== 'kotlin';
    }

    /** Whether `line` begins a statement or member although it is indented more than the scope, because the one above is complete. */
    #isUntidy(line: number): boolean {
        const code = this.#code;
        const { id } = code.language;
        if (code.hasNoCode(line) || this.#continuesStatement(line)) {
            return false;
        }
        if (id === 'kotlin') {
            return ['MEMBERS', 'FILE'].includes(this.#kind) && isKotlinDeclaration(code.headOf(line));
        }
        const isTerminated = TERMINATED_LANGUAGES.has(id) && ['FILE', 'CODE'].includes(this.#kind);
        return (this.#isIndentedAtWill || isTerminated) && /[;{}]$/.test(code.codeBefore(line)) && !REST_OF_STATEMENT.test(code.textOf(line));
    }

    /** Whether `line`, which is in the scope, cannot be separated from the code above it. */
    #continuesStatement(line: number): boolean {
        const code = this.#code;
        const { id, commentSyntax } = code.language;
        if (code.isComment(line) || code.isDirective(line)) {
            return code.isConditional(line) && this.#roleOfSeparator(line) === 'CONTINUED';
        }
        const text = code.textOf(line);
        const isScript = id === 'tsjs';
        // Promises have methods named like clauses
        const isClause = CLAUSE.test(trim(code.codeOf(line))) && !(isScript && ['MEMBERS', 'LIST'].includes(this.#kind));
        if (isClause || code.endsLoop(line) || HEADER_CLAUSE.test(text) || (isScript && TAG_END.test(text))) {
            return true;
        }
        const isInExpression = commentSyntax.indentationBased && this.#kind === 'LIST';
        const isGenerator = isScript && this.#kind === 'MEMBERS' && text.startsWith('*');
        const isOperator = (LEADING_OPERATOR.test(text) && !isGenerator) || (isInExpression && PYTHON_OPERATOR.test(text));
        if (isOperator && !/[,;([{]$/.test(code.codeBefore(line))) {
            return true;
        }
        const above = code.codeAbove(line);
        if (this.#isLambdaStart(line, above)) {
            return false;
        }
        if (above.endsWith(',')) {
            return !this.hasSeparators && !commentSyntax.indentationBased;
        }
        const isTerminated = TERMINATED_LANGUAGES.has(id);
        const isBodyOnItsOwn = this.#isBody(line, isTerminated ? code.codeBefore(line) : above) && !(isScript && above.endsWith('>'));
        const isConstructor = KOTLIN_CONSTRUCTOR.test(text) && KOTLIN_CLASS_HEADER.test(above);
        const isDeclaration = id === 'kotlin' && (isConstructor || KOTLIN_MODIFIERS.test(above));
        const isUnterminated = isTerminated && UNTERMINATED.test(above) && !this.#isAnnotated(line);
        const isCalled = isScript && /^[([`]/.test(text) && /[\w$)\]"]$/.test(code.codeBefore(line));
        return isBodyOnItsOwn || isDeclaration || isUnterminated || isCalled || UNFINISHED.test(above);
    }

    /** Whether `line` begins with the body of the statement that ends with `header` so far. */
    #isBody(line: number, header: string): boolean {
        return this.#code.textOf(line).startsWith('{') && !this.#code.language.commentSyntax.indentationBased && !/(?:^|[;}{([:])$/.test(header);
    }

    /** Whether the line above `line` consists of annotations and is no part of something else. */
    #isAnnotated(line: number): boolean {
        const above = this.#code.previousCodeLine(line) ?? 0;
        return isAnnotation(trim(this.#code.codeOf(above))) && !this.#continuesStatement(above);
    }

    /** Whether `line` is the first one of a Kotlin lambda, whose parameters are on the line above. */
    #isLambdaStart(line: number, above: string): boolean {
        const code = this.#code;
        const bracket = code.bracketAround(line);
        return code.language.id === 'kotlin' && above.endsWith('->') && bracket?.char === '{' && bracket.line === code.previousCodeLine(line);
    }

    /** Whether `line` only structures the code, like a marker or label, and moving code across it changes its meaning. */
    #isFence(line: number): boolean {
        const comment = this.#code.commentBody(line);
        if (comment !== undefined) {
            return isMarker(trim(comment));
        }
        // The semicolon behind the constants of an enum may be on a line of its own
        return this.#code.textOf(line) === ';' || (this.#isLabel(line) && !this.#introduces(line, line));
    }

    /**
     * Whether the block is an element of an array or a property of an object, there is another one of these around
     * `insertLine`, and no separator is missing.
     */
    #fitsList(insertLine: number): boolean {
        const code = this.#code;
        const [own, other] = [this.#block.start, insertLine].map((line) => code.bracketAround(line));
        const isLiteral = own?.char === '[' || (own?.char === '{' && code.language.id === 'tsjs');
        const isComprehension = code.lines.some((_, line) => code.bracketAround(line) === other && COMPREHENSION.test(code.textOf(line)));
        const isSeparated = code.lastCharacter(this.#block.start, this.#block.end)?.char === ',' && /[[{,]$/.test(code.codeBefore(insertLine));
        return own?.char === other?.char && isLiteral && !isComprehension && isSeparated;
    }

    /** Whether the closest function or class in Python around `line`, not looking above the line `from`, is a function. */
    #isInFunction(line: number, from = 0): boolean {
        let around = lineAround(this.#code, line);
        while (around !== undefined && around >= from) {
            const text = this.#code.textOf(around);
            if (PYTHON_SCOPE.test(text)) {
                return !text.startsWith('class');
            }
            around = lineAround(this.#code, around);
        }
        return false;
    }

    /** Whether `line` marks a place between statements. */
    #isLabel(line: number): boolean {
        const { language } = this.#code;
        return !language.commentSyntax.indentationBased && this.#kind !== 'LIST' && LABEL.test(this.#code.codeOf(line).trim());
    }

    /** Whether `line` has to stay where it is in relation to the start of its scope. */
    #isFixed(line: number): boolean {
        const { language } = this.#code;
        const comment = this.#code.commentBody(line) ?? '';
        const isDescription = this.#parentDescription !== undefined && containsLine(this.#parentDescription, line);
        // "//!" documents what contains it in Rust, and "#!" has to be the first line of a script
        const isInnerDoc = language.id !== 'cpp' && comment.startsWith('!');
        return isDescription || isInnerDoc || (language.commentSyntax.indentationBased && line <= 1 && ENCODING.test(comment));
    }

    /** Whether the lines consist of comments, attributes, labels, or overloads that belong to the code below them. */
    #introduces(start: number, end: number): boolean {
        const code = this.#code;
        if (code.isComment(start)) {
            return !this.#isFence(start);
        }
        if (code.isDirective(start)) {
            return NEXT_STATEMENT_PRAGMA.test(code.textOf(start));
        }
        if (this.#isLabel(start)) {
            const next = code.firstCodeLine(end + 1);
            const hasNoStatements = next !== undefined && start === end;
            return hasNoStatements && (this.#kind === 'CASES' ? CASE_LABEL : LABELLED_STATEMENT).test(code.textOf(next));
        }
        const lines = Array.from({ length: end - start + 1 }, (_, index) => code.codeOf(start + index));
        const text = trim(lines.join('\n'));
        return this.#isAnnotation(text) || this.#isOverload(text, end + 1);
    }

    /** Whether `code` does nothing but annotate the declaration below it. A decorator can be any expression. */
    #isAnnotation(code: string): boolean {
        return this.#code.language.commentSyntax.indentationBased ? /^@\w/.test(code) : isAnnotation(code);
    }

    /** Whether `code` is a signature of the function declared on the next lines, which has to follow directly. */
    #isOverload(code: string, nextLine: number): boolean {
        if (this.#code.language.id !== 'tsjs' || !code.endsWith(';')) {
            return false;
        }
        const [, keyword, name] = FUNCTION_NAME.exec(code) ?? [];
        const next = this.#code.firstCodeLine(nextLine);
        const [, , nextName] = FUNCTION_NAME.exec(next === undefined ? '' : this.#code.textOf(next)) ?? [];
        return (keyword !== undefined || this.#kind === 'MEMBERS') && name !== undefined && name === nextName;
    }

    /** Whether the statement on `line` has to be the first one in the file, function, or class. */
    staysFirst(line: number): boolean {
        const code = this.#code;
        const text = code.textOf(line);
        const isTopLevel = this.#depth === 0 && code.indentOf(line) === 0;
        if ((isTopLevel && FILE_HEADER.test(text) && this.#isInHeader(line)) || INNER_ATTRIBUTE.test(text)) {
            return true;
        }
        if (!code.language.commentSyntax.indentationBased) {
            return !isTopLevel && CONSTRUCTOR_CALL.test(text) && code.codeBefore(line).endsWith('{');
        }
        const above = code.lastCodeLine(line - 1);
        return DOCSTRING.test(text) && (above === undefined || code.codeOf(above).endsWith(':'));
    }

    /** Whether there are only imports and the like above `line`. Others can follow further below, where they can be anywhere. */
    #isInHeader(line: number): boolean {
        const code = this.#code;
        return !Array.from({ length: line }, (_, above) => above).some((above) => {
            const isStatement = code.depthOf(above) === 0 && code.isCodeAt(above, 'start') && !code.hasNoCode(above) && !code.isSpliced(above);
            const isOther = !code.isDirective(above) && !FILE_HEADER.test(code.textOf(above)) && !DOCSTRING.test(code.textOf(above));
            return isStatement && isOther && code.indentOf(above) === 0 && code.lowestDepthOf(above) === 0;
        });
    }

    #alignedLineOf({ start, end }: LineRange): number {
        const code = this.#code;
        const aligned: number[] = [];
        for (let line = start; line <= end; line++) {
            const isInside = code.depthOf(line) > code.depthOf(start) || !code.isCodeAt(line, 'start');
            if (!isInside && !code.isBlank(line) && !code.isDirective(line)) {
                aligned.push(line);
            }
        }
        // Comments can be indented at will
        return aligned.find((line) => !code.hasNoCode(line)) ?? aligned[0] ?? start;
    }

    /** Comments continuing the marker on `markerLine`, if there is one. */
    #findStepDescription(markerLine: number): LineRange | undefined {
        const marker = this.#code.commentBody(markerLine);
        if (marker === undefined || !isMarker(marker)) {
            return undefined;
        }
        let end = markerLine;
        for (let line = markerLine + 1; ; line++) {
            const comment = this.#code.commentBody(line);
            const isDocumentation = comment === undefined || /^[/!]/.test(comment);
            if (isDocumentation || (isMarker(comment) && !opensDescription(trim(comment)))) {
                return { start: markerLine, end };
            }
            end = line;
        }
    }
}

/** Whether `code` consists of annotations, attributes, or template headers without the declaration they belong to. */
function isAnnotation(code: string): boolean {
    let rest = code;
    while (rest !== '') {
        const name = ANNOTATION_NAME.exec(rest)?.[0].length;
        const end = name === undefined ? 0 : name + argumentsLength(rest.slice(name));
        if (end === 0) {
            return false;
        }
        rest = trimStart(rest.slice(end));
    }
    return code !== '';
}

/** Length of the arguments `text` begins with, which may end on another line, or 0 if it does not begin with a bracket. */
function argumentsLength(text: string): number {
    const [open, close] = text.startsWith('<') ? ['<', '>'] : ['([{', ')]}'];
    let depth = 0;
    for (let index = 0; index < text.length; index++) {
        const char = text.charAt(index);
        depth += Number(open.includes(char)) - Number(close.includes(char));
        if (depth === 0) {
            return index === 0 ? 0 : index + 1;
        }
    }
    return text.length;
}

/** Whether the Rust function, closure, or block with `header` has a return type, or its value is assigned. */
function returnsValue(header: string): boolean {
    if (ASSIGNED_BLOCK.test(header)) {
        return true;
    }
    const [signature = ''] = header.replace(/^[([]/, '').split(' where ');
    let depth = 0;
    for (let index = 0; index < signature.length; index++) {
        const char = signature.charAt(index);
        const isArrow = signature.startsWith('->', index);
        if (isArrow && depth === 0) {
            return true;
        }
        depth += Number('(<['.includes(char)) - Number(')]'.includes(char) || (char === '>' && signature.charAt(index - 1) !== '-'));
    }
    return false;
}
