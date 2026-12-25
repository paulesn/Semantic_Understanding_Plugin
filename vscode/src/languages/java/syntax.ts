import type { ParsedSource } from '../../core/source.ts';
import { childInField, firstChild, parseRewritten, type SyntaxNode, SyntaxTree } from '../nodes.ts';

const COMMENT_TYPES: ReadonlySet<string> = new Set(['line_comment', 'block_comment']);
const ANNOTATION_TYPES: ReadonlySet<string> = new Set(['annotation', 'marker_annotation']);

/** Bodies whose direct children are members, so that a block among them is an instance initializer. */
const MEMBER_LISTS: ReadonlySet<string> = new Set(['class_body', 'interface_body', 'enum_body_declarations']);

/** Nodes whose direct children are statements. Within an `ERROR`, a statement is more likely than an expression. */
const STATEMENT_LISTS: ReadonlySet<string> = new Set([
    'program', 'block', 'constructor_body', 'switch_block_statement_group', 'labeled_statement', 'ERROR',
]);
const STATEMENT_FIELDS: ReadonlySet<string> = new Set(['body', 'consequence', 'alternative']);

/** Literals and comments, and in group 1 the rest of a line behind an unterminated string. */
const LITERALS = /\/\/[^\n]*|\/\*[^]*?\*\/|"""[^]*?"""|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|("[^\n]*)/g;

/** Annotations of the array type behind variable arguments, as in `Object @NotNull ... args`. */
const VARARGS_ANNOTATIONS = /(?:@[\w.]+(?:\([^()]*\))?[ \t-\r]*)+(?=\.\.\.)/g;

/** Annotations within the record pattern of a `case`. */
const PATTERN_ANNOTATIONS = /(?<=\bcase\b[^:;{}]*[(,][ \t-\r]*)@[\w.]+(?:\([^()]*\))?/g;

const trees = new WeakMap<ParsedSource, SyntaxTree>();

/** Syntax tree of a Java file, built once per version. */
export function javaTree(source: ParsedSource): SyntaxTree {
    let tree = trees.get(source);
    if (tree === undefined) {
        tree = parseJava(source);
        trees.set(source, tree);
    }
    return tree;
}

function parseJava(source: ParsedSource): SyntaxTree {
    const text = source.root.hasError ? withoutUnknownSyntax(source.text) : source.text;
    const rewritten = text === source.text ? undefined : parseRewritten(source, text);
    try {
        return new SyntaxTree(source.text, rewritten?.rootNode ?? source.root, COMMENT_TYPES);
    } finally {
        rewritten?.delete();
    }
}

/** Blanks what the grammar rejects and strings that have not been closed yet, which keep it from understanding their surroundings. */
function withoutUnknownSyntax(text: string): string {
    const blank = (match: string): string => match.replace(/[^\n]/g, ' ');
    return text
        .replace(LITERALS, (match, unterminated: string | undefined) => (unterminated === undefined ? match : blank(match)))
        .replace(VARARGS_ANNOTATIONS, blank)
        .replace(PATTERN_ANNOTATIONS, blank)
        .replace(/@([ \t]+)interface\b/g, '@interface$1');
}

/** Modifier keywords and annotations written in front of `declaration`. */
export function modifiersOf(declaration: SyntaxNode): readonly SyntaxNode[] {
    return firstChild(declaration, 'modifiers')?.children ?? [];
}

/** Annotations among the modifiers of `declaration`. */
export function annotationsOf(declaration: SyntaxNode): SyntaxNode[] {
    return modifiersOf(declaration).filter((modifier) => ANNOTATION_TYPES.has(modifier.type));
}

/** Name of `annotation` without its package. */
export function annotationName(tree: SyntaxTree, annotation: SyntaxNode): string | undefined {
    return simpleName(tree, childInField(annotation, 'name'));
}

/** Last identifier of a possibly qualified and generic name such as `java.util.List<String>`. */
export function simpleName(tree: SyntaxTree, name: SyntaxNode | undefined): string | undefined {
    if (name === undefined) {
        return undefined;
    }
    if (name.type === 'generic_type') {
        return simpleName(tree, name.children[0]);
    }
    const isQualified = name.type === 'scoped_identifier' || name.type === 'scoped_type_identifier';
    return tree.textOf((isQualified ? name.children.at(-1) : undefined) ?? name) || undefined;
}

/** Whether `node` is a `static { ... }` or `{ ... }` member of a type. */
export function isInitializer(node: SyntaxNode): boolean {
    return node.type === 'static_initializer' || (node.type === 'block' && MEMBER_LISTS.has(node.parent?.type ?? ''));
}

/** Whether `node`, which the grammar represents alike in both roles, is a statement rather than an expression. */
export function isStatement(node: SyntaxNode): boolean {
    const parentType = node.parent?.type ?? '';
    return STATEMENT_LISTS.has(parentType) || (STATEMENT_FIELDS.has(node.field ?? '') && parentType !== 'ternary_expression');
}

/** Whether `node` is a `try` statement with or without resources. */
export function isTry(node: SyntaxNode): boolean {
    return node.type === 'try_statement' || node.type === 'try_with_resources_statement';
}
