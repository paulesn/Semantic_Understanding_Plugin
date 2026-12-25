import { type ExitPoint, type ExitPointKind, exitLabel } from '../../core/exits/models.ts';
import type { ParsedSource } from '../../core/source.ts';
import { removeSuffix } from '../../core/text.ts';
import { childInField, firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
import { qualifiedName } from './callDescriber.ts';
import { argumentsOf, calleeOf, codeText, isCall, isFunction, syntaxTreeOf } from './syntax.ts';

/** Longer than any tooltip, so that `exitLabel` decides where a label is cut. */
const MAX_SOURCE_LENGTH = 100;

const EXIT_KINDS: ReadonlyMap<string, ExitPointKind> = new Map([
    ['return_statement', 'RETURN'],
    ['throw_statement', 'THROW'],
    ['continue_statement', 'CONTINUE'],
    ['break_statement', 'BREAK'],
    ['yield_expression', 'YIELD'],
    ['await_expression', 'AWAIT'],
]);
const LOOPS: ReadonlySet<string> = new Set(['for_statement', 'for_in_statement', 'while_statement', 'do_statement']);
const EXITING_FUNCTIONS: ReadonlySet<string> = new Set(['Promise.reject', 'process.exit']);

/**
 * Finds the places where TypeScript and JavaScript code leaves or suspends the surrounding function: `return`, `throw`,
 * `break`, `continue`, `await`, `yield`, `finally`, and calls that reject a promise or end the process.
 */
export function findTsJsExitPoints(source: ParsedSource): ExitPoint[] {
    return new ExitPointFinder(source, syntaxTreeOf(source)).find();
}

class ExitPointFinder {
    readonly #source: ParsedSource;
    readonly #tree: SyntaxTree;
    /** Names declared by the parameters of the functions looked at so far. */
    readonly #parameterNames = new Map<SyntaxNode, readonly string[]>();

    constructor(source: ParsedSource, tree: SyntaxTree) {
        this.#source = source;
        this.#tree = tree;
    }

    find(): ExitPoint[] {
        return this.#tree.nodes
            .map((node) => (node.isNamed ? this.#exitPointOf(node) : undefined))
            .filter((exit) => exit !== undefined)
            .sort((a, b) => a.offset - b.offset);
    }

    #exitPointOf(node: SyntaxNode): ExitPoint | undefined {
        if (node.type === 'for_in_statement') {
            const keyword = firstChild(node, 'await');
            const end = childInField(node, 'body')?.start ?? node.end;
            return keyword && this.#exitPoint('AWAIT', keyword, codeText(this.#tree, { start: node.start, end }, MAX_SOURCE_LENGTH));
        }
        if (node.type === 'finally_clause') {
            return this.#exitPoint('FINALLY', node, 'finally');
        }
        if (node.type === 'break_statement' && this.#leavesOnlySwitch(node)) {
            return undefined;
        }
        // `await using file = open()` declares a variable; it waits only when the surrounding scope ends
        if (node.type === 'await_expression' && firstChild(node, 'assignment_expression') !== undefined) {
            return undefined;
        }
        const kind = isCall(node) && this.#isRejectionOrExit(node) ? 'THROW' : EXIT_KINDS.get(node.type);
        return kind && this.#exitPoint(kind, node, removeSuffix(codeText(this.#tree, node, MAX_SOURCE_LENGTH), ';'));
    }

    #exitPoint(kind: ExitPointKind, { start }: SyntaxNode, source: string): ExitPoint {
        return { line: this.#source.lineAt(start), offset: start, kind, label: exitLabel(source) };
    }

    /** Whether a `break` merely ends a `case`, as opposed to leaving a loop or labeled statement. */
    #leavesOnlySwitch(statement: SyntaxNode): boolean {
        const label = this.#labelOf(statement);
        for (let enclosing = statement.parent; enclosing !== undefined && !isFunction(enclosing); enclosing = enclosing.parent) {
            if (label === undefined) {
                if (enclosing.type === 'switch_statement' || LOOPS.has(enclosing.type)) {
                    return enclosing.type === 'switch_statement';
                }
            } else if (enclosing.type === 'labeled_statement' && this.#labelOf(enclosing) === label) {
                return childInField(enclosing, 'body')?.type === 'switch_statement';
            }
        }
        return false;
    }

    #labelOf(statement: SyntaxNode): string | undefined {
        const label = childInField(statement, 'label');
        return label && this.#tree.textOf(label);
    }

    /** `process.exit(...)`, `Promise.reject(...)`, or the `reject(...)` function a promise executor receives. */
    #isRejectionOrExit(call: SyntaxNode): boolean {
        const callee = calleeOf(call);
        if (callee?.type === 'identifier') {
            return call.type !== 'new_expression' && this.#rejectsEnclosingPromise(call, this.#tree.textOf(callee));
        }
        return EXITING_FUNCTIONS.has(qualifiedName(this.#tree, callee) ?? '');
    }

    /** Whether `name` is the second parameter of the enclosing function passed to `new Promise(...)`. */
    #rejectsEnclosingPromise(call: SyntaxNode, name: string): boolean {
        // The innermost function with a parameter of this name declares what is called
        for (let enclosing = call.parent; enclosing !== undefined; enclosing = enclosing.parent) {
            if (isFunction(enclosing)) {
                const index = this.#parametersOf(enclosing).indexOf(name);
                if (index >= 0) {
                    return index === 1 && this.#isPromiseExecutor(enclosing);
                }
            }
        }
        return false;
    }

    #parametersOf(node: SyntaxNode): readonly string[] {
        let names = this.#parameterNames.get(node);
        if (names === undefined) {
            names = this.#namesDeclaredBy(childInField(node, 'parameters') ?? childInField(node, 'parameter'));
            this.#parameterNames.set(node, names);
        }
        return names;
    }

    /** Names bound by `pattern`, including those in destructuring patterns but not their default values. */
    #namesDeclaredBy(pattern: SyntaxNode | undefined): string[] {
        const names: string[] = [];
        const stack = pattern === undefined ? [] : [pattern];
        for (let node = stack.pop(); node !== undefined; node = stack.pop()) {
            if (node.type === 'identifier' || node.type === 'shorthand_property_identifier_pattern') {
                names.push(this.#tree.textOf(node));
            }
            const defaultValue = node.type === 'required_parameter' || node.type === 'optional_parameter' ? 'value' : 'right';
            const ignored = ['type', 'key', 'decorator', defaultValue];
            stack.push(...node.children.filter((child) => child.isNamed && !ignored.includes(child.field ?? '')).reverse());
        }
        return names;
    }

    #isPromiseExecutor(node: SyntaxNode): boolean {
        const call = node.parent?.type === 'arguments' ? node.parent.parent : undefined;
        const callee = call?.type === 'new_expression' ? calleeOf(call) : undefined;
        const isPromise = callee?.type === 'identifier' && this.#tree.textOf(callee) === 'Promise';
        return isPromise && call !== undefined && argumentsOf(call)[0] === node;
    }
}
