import { exitLabel, type ExitPoint, type ExitPointKind } from '../../core/exits/models.ts';
import type { ParsedSource } from '../../core/source.ts';
import { removeSuffix } from '../../core/text.ts';
import { childInField, firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
import { annotationName, annotationsOf, isInitializer, isStatement, isTry, javaTree, simpleName } from './syntax.ts';

/** Unchecked exception families, matched as suffixes so that subclasses of a project are recognized. */
const UNCHECKED_SUFFIXES = [
    'Error',
    'RuntimeException',
    'IllegalArgumentException',
    'IllegalStateException',
    'NullPointerException',
    'UnsupportedOperationException',
    'IndexOutOfBoundsException',
    'ArithmeticException',
    'ClassCastException',
    'ConcurrentModificationException',
];

/** Further unchecked JDK exceptions whose names are not safe as suffixes (`GeneralSecurityException` is checked). */
const UNCHECKED_NAMES: ReadonlySet<string> = new Set([
    'UncheckedIOException',
    'NumberFormatException',
    'NoSuchElementException',
    'SecurityException',
    'DateTimeException',
    'DateTimeParseException',
    'CompletionException',
    'CancellationException',
    'RejectedExecutionException',
    'NegativeArraySizeException',
    'ArrayStoreException',
    'PatternSyntaxException',
]);

const EXIT_STATEMENTS: ReadonlyMap<string, ExitPointKind> = new Map([
    ['return_statement', 'RETURN'],
    ['throw_statement', 'THROW'],
    ['yield_statement', 'YIELD'],
    ['continue_statement', 'CONTINUE'],
    ['break_statement', 'BREAK'],
]);

const LOOPS: ReadonlySet<string> = new Set(['for_statement', 'enhanced_for_statement', 'while_statement', 'do_statement']);
const EXECUTABLES: ReadonlySet<string> = new Set(['method_declaration', 'constructor_declaration', 'compact_constructor_declaration']);

/** Finds `return`, `throw`, `break`, `continue`, `yield`, and `finally` in document order. */
export function findJavaExitPoints(source: ParsedSource): ExitPoint[] {
    const tree = javaTree(source);
    const exits: ExitPoint[] = [];
    const add = (offset: number, kind: ExitPointKind, label: string): void => {
        exits.push({ line: source.lineAt(offset), offset, kind, label });
    };
    for (const node of tree.nodes) {
        const kind = EXIT_STATEMENTS.get(node.type);
        if (node.type === 'finally_clause') {
            add(node.start, 'FINALLY', 'finally');
        } else if (kind !== undefined && !(kind === 'BREAK' && onlyLeavesSwitch(tree, node))) {
            const label = exitLabel(removeSuffix(tree.codeOf(node), ';'));
            add(node.start, kind, kind === 'THROW' ? label + checkedSuffix(tree, node) : label);
        }
    }
    return exits;
}

/** Whether exceptions named `typeName` are unchecked judging by the simple name alone. */
export function isUncheckedByName(typeName: string): boolean {
    return UNCHECKED_NAMES.has(typeName) || UNCHECKED_SUFFIXES.some((suffix) => typeName.endsWith(suffix));
}

function onlyLeavesSwitch(tree: SyntaxTree, statement: SyntaxNode): boolean {
    const label = firstChild(statement, 'identifier');
    let target = label === undefined ? nearestBreakable(statement) : labeledStatement(tree, statement, tree.textOf(label));
    while (target?.type === 'labeled_statement') {
        target = target.children.at(-1);
    }
    return target?.type === 'switch_expression';
}

function nearestBreakable(statement: SyntaxNode): SyntaxNode | undefined {
    let node = statement.parent;
    while (node !== undefined && !LOOPS.has(node.type) && !(node.type === 'switch_expression' && isStatement(node))) {
        node = isExecutable(node) ? undefined : node.parent;
    }
    return node;
}

function labeledStatement(tree: SyntaxTree, statement: SyntaxNode, label: string): SyntaxNode | undefined {
    let node = statement.parent;
    while (node !== undefined && !(node.type === 'labeled_statement' && tree.textOf(node.children[0] ?? node) === label)) {
        node = isExecutable(node) ? undefined : node.parent;
    }
    return node;
}

/** Whether `node` is a method, constructor, or initializer, which jumps cannot leave. */
function isExecutable(node: SyntaxNode): boolean {
    return EXECUTABLES.has(node.type) || isInitializer(node);
}

/** Marks `throw new X(...)` as checked or unchecked, by the name of `X` or because it could not compile if it were checked. */
function checkedSuffix(tree: SyntaxTree, statement: SyntaxNode): string {
    const created = firstChild(statement, 'object_creation_expression');
    const typeName = simpleName(tree, childInField(created, 'type'));
    if (typeName === undefined) {
        return '';
    }
    return isUncheckedByName(typeName) || !allowsCheckedException(tree, statement) ? ' (unchecked)' : ' (checked)';
}

/**
 * Whether a checked exception thrown at `statement` could be legal: some enclosing `try` catches, or the enclosing method
 * declares `throws`. Lambdas and initializers depend on other declarations and count as allowing it.
 */
function allowsCheckedException(tree: SyntaxTree, statement: SyntaxNode): boolean {
    let child = statement;
    for (let parent = statement.parent; parent !== undefined; child = parent, parent = parent.parent) {
        if (parent.type === 'lambda_expression' || isInitializer(parent)) {
            return true;
        }
        if (isTry(parent) && child.field === 'body' && firstChild(parent, 'catch_clause') !== undefined) {
            return true;
        }
        if (EXECUTABLES.has(parent.type)) {
            return (
                firstChild(parent, 'throws') !== undefined ||
                annotationsOf(parent).some((annotation) => annotationName(tree, annotation) === 'SneakyThrows')
            );
        }
    }
    return true;
}
