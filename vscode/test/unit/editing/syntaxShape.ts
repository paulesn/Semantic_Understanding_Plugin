import * as path from 'node:path';
import { Language, type Node, Parser } from 'web-tree-sitter';
import type { LineRange } from '../../../src/core/blocks/models.ts';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { SourceText } from '../../../src/core/source.ts';
import { parseSource } from '../paritySupport.ts';

/**
 * What the syntax tree of a file consists of. Two files have the same shape if they only differ in the order of siblings
 * such as statements, members, or arguments, in separators, and in comments.
 */
export interface SyntaxShape {
    readonly errors: number;
    readonly whole: string;
    /** The shape without the lines of the moved block. */
    readonly rest: string;
    /** The shape of these lines alone. */
    readonly block: string;
}

/** Commas and semicolons change places when the items of a list do. */
const IGNORED: ReadonlySet<string> = new Set([',', ';', 'comment', 'line_comment', 'block_comment', 'multiline_comment']);

/** Bodies without delimiters of their own, which do not go away with the only statement or member in them. */
const CONTAINERS: ReadonlySet<string> = new Set(['block', 'enum_body_declarations']);

/** Nodes that C++ only has around types declared within a class. */
const WRAPPERS: ReadonlySet<string> = new Set(['declaration', 'field_declaration']);

const ids = new Map<string, number>();
let cppParser: Promise<Parser> | undefined;

/** Describes the syntax of `text`, in which `block` are the lines being moved. */
export async function shapeOf(language: LanguageSupport, fileName: string, text: string, block: LineRange): Promise<SyntaxShape> {
    if (language.id !== 'cpp') {
        const { root, tree } = await parseSource(language, fileName, text);
        const shape = describe(root, text, block);
        tree?.delete();
        return shape;
    }
    // The extension reads C++ without a grammar, but there is one to check the results with
    const parser = await (cppParser ??= loadCppParser());
    const shapes = (['first', 'last'] as const).map((branch) => {
        const tree = parser.parse(preprocess(text, branch));
        assertParsed(tree);
        const shape = describe(tree.rootNode, text, block);
        tree.delete();
        return shape;
    });
    const join = (parts: readonly string[]): string => parts.join(' / ');
    return {
        errors: shapes.reduce((sum, { errors }) => sum + errors, 0),
        whole: join(shapes.map(({ whole }) => whole)),
        rest: join(shapes.map(({ rest }) => rest)),
        // The block may be moved into or out of a branch
        block: join([...new Set(shapes.map(({ block: blockShape }) => blockShape))].filter((shape) => shape !== '')),
    };
}

function describe(root: Node, text: string, block: LineRange): SyntaxShape {
    const source = new SourceText(text);
    const [from, to] = [source.offsetAt(block.start, 0), source.offsetAt(block.end, Infinity)];
    const outermost: number[] = [];
    const idOf = (node: Node, field: string | null, isWhole: boolean): number => {
        const children: number[] = [];
        for (const [index, child] of node.children.entries()) {
            if (child === null || IGNORED.has(child.type)) {
                continue;
            }
            const isMoved = !CONTAINERS.has(child.type) && from <= startOf(child) && endOf(child) <= to;
            if (isWhole || !isMoved) {
                children.push(idOf(child, WRAPPERS.has(node.type) ? null : node.fieldNameForChild(index), isWhole));
            } else {
                outermost.push(idOf(child, null, true));
            }
        }
        const [only, ...others] = children;
        if (only !== undefined && others.length === 0 && WRAPPERS.has(node.type)) {
            return only;
        }
        const content = node.childCount === 0 ? node.text.replace(/\s+/g, ' ') : children.sort((a, b) => a - b).join(' ');
        const key = `${field ?? ''}:${node.type}:${content}`;
        const id = ids.get(key) ?? ids.size;
        ids.set(key, id);
        return id;
    };
    const [whole, rest] = [idOf(root, null, true), idOf(root, null, false)].map(String);
    return { errors: countErrors(root), whole: whole ?? '', rest: rest ?? '', block: outermost.sort((a, b) => a - b).join(' ') };
}

// Some nodes include the comments and blank lines around them

function startOf(node: Node): number {
    const first = node.children.find((child) => child !== null && !IGNORED.has(child.type));
    return first ? startOf(first) : node.startIndex;
}

function endOf(node: Node): number {
    const last = node.children.findLast((child) => child !== null && !IGNORED.has(child.type));
    return last ? endOf(last) : node.endIndex;
}

function countErrors(root: Node): number {
    let errors = 0;
    const pending = [root];
    for (let node = pending.pop(); node !== undefined; node = pending.pop()) {
        errors += node.isError || node.isMissing ? 1 : 0;
        if (node.hasError) {
            pending.push(...node.children.filter((child) => child !== null));
        }
    }
    return errors;
}

/** Blanks out all directives and, of each `#if`, all branches but the first or last one. */
function preprocess(text: string, branch: 'first' | 'last'): string {
    const lines = text.split('\n');
    const lastBranches = new Map<number, number>();
    const open: number[] = [];
    for (const [line, code] of lines.entries()) {
        if (/^\s*#\s*if/.test(code)) {
            open.push(line);
        }
        if (/^\s*#\s*(?:if|el)/.test(code)) {
            lastBranches.set(open.at(-1) ?? line, line);
        }
        if (/^\s*#\s*endif/.test(code)) {
            open.pop();
        }
    }
    const taken: { readonly start: number; isTaken: boolean }[] = [];
    let isDirective = false;
    return lines
        .map((code, line) => {
            const isContinued = isDirective && (lines[line - 1] ?? '').endsWith('\\');
            const [, directive = ''] = isContinued ? [] : (/^\s*#\s*(\w+)/.exec(code) ?? []);
            if (directive.startsWith('if')) {
                taken.push({ start: line, isTaken: branch === 'first' || lastBranches.get(line) === line });
            } else if (directive.startsWith('el')) {
                const group = taken.at(-1);
                if (group !== undefined) {
                    group.isTaken = branch === 'last' && lastBranches.get(group.start) === line;
                }
            } else if (directive === 'endif') {
                taken.pop();
            }
            isDirective = isContinued || directive !== '';
            return isDirective || taken.some(({ isTaken }) => !isTaken) ? ' '.repeat(code.length) : code;
        })
        .join('\n');
}

function assertParsed<T>(tree: T | null): asserts tree is T {
    if (tree === null) {
        throw new Error('The C++ source could not be parsed.');
    }
}

async function loadCppParser(): Promise<Parser> {
    const root = path.join(import.meta.dirname, '..', '..', '..');
    await Parser.init({ locateFile: (name: string) => path.join(root, 'dist', 'grammars', name) });
    const parser = new Parser();
    parser.setLanguage(await Language.load(path.join(root, 'node_modules', '@vscode', 'tree-sitter-wasm', 'wasm', 'tree-sitter-cpp.wasm')));
    return parser;
}
