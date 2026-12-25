import { exitLabel, type ExitPoint, type ExitPointKind } from '../../core/exits/models.ts';
import type { ParsedSource } from '../../core/source.ts';
import type { SyntaxNode } from '../nodes.ts';
import { argumentsOf, type Call, callOf, type KotlinTree, lambdaOwner, operatorOf } from './syntax.ts';
import { kotlinTree } from './tree.ts';

/** Builders whose lambda hands out values one at a time, making `yield`/`emit`/`send` suspension points. */
const GENERATOR_BUILDERS: ReadonlySet<string> = new Set(['sequence', 'iterator', 'flow', 'channelFlow', 'callbackFlow', 'produce']);

const EMITTING_CALLS: ReadonlySet<string> = new Set(['yield', 'yieldAll', 'emit', 'emitAll', 'send']);

/** Declarations whose body does not run as part of the code around them. */
const DECLARATIONS: ReadonlySet<string> = new Set([
    'function_declaration', 'anonymous_function', 'class_declaration', 'object_declaration', 'companion_object',
    'object_literal', 'enum_entry',
]);

/** Keywords that the grammar takes for identifiers. */
const LOOP_JUMPS: ReadonlyMap<string, ExitPointKind> = new Map([
    ['break', 'BREAK'],
    ['continue', 'CONTINUE'],
]);

const FINALLY = 'finally';

/**
 * Finds the constructs that leave or suspend the surrounding control flow: `return`, `throw`, `break`, `continue` (with
 * labels), Elvis exits, `error(...)`/`TODO()`, `finally`, awaited deferreds, and values emitted from `sequence`/`flow`
 * builders. The result is ordered by offset.
 */
export function findKotlinExitPoints(source: ParsedSource): ExitPoint[] {
    const tree = kotlinTree(source);
    const exits: ExitPoint[] = [];
    const add = (kind: ExitPointKind, offset: number, start: number, end: number): void => {
        exits.push({ line: source.lineAt(offset), offset, kind, label: exitLabel(source.text.slice(start, end)) });
    };
    for (const node of tree.nodes) {
        if (!node.isNamed) {
            continue;
        }
        if (node.type === 'finally_block') {
            add('FINALLY', node.start, node.start, node.start + FINALLY.length);
            continue;
        }
        const call = callOf(tree, node);
        const jump = jumpKind(tree, node, call);
        if (jump !== undefined) {
            // `x ?: return` reads as one exit, so it is marked at the operator rather than at the jump
            const start = elvisOperatorBefore(node)?.start ?? node.start;
            add(jump, start, start, node.end);
        } else if (call !== undefined) {
            const kind = suspensionKind(tree, call);
            const calleeStart = call.callee.start;
            if (kind !== undefined) {
                // The receiver is left out when it starts on an earlier line, as in long call chains
                const isOnSameLine = source.lineAt(node.start) === source.lineAt(calleeStart);
                add(kind, calleeStart, isOnSameLine ? node.start : calleeStart, node.end);
            }
        }
    }
    return exits.sort((a, b) => a.offset - b.offset);
}

function jumpKind(tree: KotlinTree, node: SyntaxNode, call: Call | undefined): ExitPointKind | undefined {
    switch (node.type) {
        case 'return_expression':
            return 'RETURN';
        case 'throw_expression':
            return 'THROW';
        case 'identifier':
            return LOOP_JUMPS.get(tree.textOf(node));
        case 'labeled_expression': {
            // The label of `break@outer` is `break@` to the grammar
            const label = node.children[0];
            return label && LOOP_JUMPS.get(tree.textOf(label).replace(/@$/, ''));
        }
        default:
            return call !== undefined && isThrowingCall(call) ? 'THROW' : undefined;
    }
}

/** `error("...")` and `TODO()` always throw; `check`/`require` only might, so they are not exits. */
function isThrowingCall(call: Call): boolean {
    if (call.receiver !== undefined || call.lambdaArgument !== undefined || call.valueArguments === undefined) {
        return false;
    }
    const argumentCount = argumentsOf(call).length;
    return (call.name === 'error' && argumentCount === 1) || (call.name === 'TODO' && argumentCount <= 1);
}

function elvisOperatorBefore(node: SyntaxNode): SyntaxNode | undefined {
    const { parent } = node;
    const isElvis = parent?.type === 'binary_expression' && operatorOf(parent) === '?:' && node.field === 'right';
    return isElvis ? parent.children.find((child) => child.field === 'operator') : undefined;
}

function suspensionKind(tree: KotlinTree, call: Call): ExitPointKind | undefined {
    const hasReceiver = call.receiver !== undefined;
    const hasArguments = argumentsOf(call).length > 0;
    switch (call.name) {
        case 'await':
            return hasReceiver ? 'AWAIT' : undefined;
        case 'awaitAll':
            return hasReceiver || hasArguments ? 'AWAIT' : undefined;
        case 'delay':
            return !hasReceiver && hasArguments ? 'AWAIT' : undefined;
        default: {
            const isEmitting = EMITTING_CALLS.has(call.name) && !hasReceiver && hasArguments;
            return isEmitting && isInsideGenerator(tree, call) ? 'YIELD' : undefined;
        }
    }
}

function isInsideGenerator(tree: KotlinTree, call: Call): boolean {
    for (let node = call.node.parent; node !== undefined && !DECLARATIONS.has(node.type); node = node.parent) {
        const builder = node.type === 'lambda_literal' ? lambdaOwner(tree, node)?.name : undefined;
        if (builder !== undefined && GENERATOR_BUILDERS.has(builder)) {
            return true;
        }
    }
    return false;
}
