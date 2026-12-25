import type { Node } from 'web-tree-sitter';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import { firstChild, type SyntaxNode, SyntaxTree } from '../nodes.ts';
import type { DeclarationPrefix, GrammarText } from './grammarText.ts';

const MAX_CALLEE_LENGTH = 40;

/** Syntax tree of a Kotlin file, whose nodes refer to the original text although a rewritten one was parsed. */
export class KotlinTree extends SyntaxTree {
    readonly #hiddenArguments: GrammarText['hiddenArguments'];
    readonly #prefixes: GrammarText['prefixes'];

    constructor(source: string, root: Node, { comments, hiddenArguments, prefixes }: GrammarText) {
        super(source, root, comments);
        this.#hiddenArguments = hiddenArguments;
        this.#prefixes = prefixes;
    }

    /** Type arguments without nodes that directly follow `node`. */
    hiddenArgumentsOf(node: SyntaxNode): OffsetRange | undefined {
        const end = this.#hiddenArguments.get(node.end);
        return end === undefined ? undefined : { start: node.end, end };
    }

    /** What belongs to `declaration` but precedes its node. */
    prefixOf(declaration: SyntaxNode): DeclarationPrefix {
        const { start } = declaration;
        return this.#prefixes.get(start) ?? { start, keywordStart: start, annotations: [], modifiers: [] };
    }

    /** The annotations of `declaration` as badges, whether written `@A @B` or `@[A B]`. */
    annotationsOf(declaration: SyntaxNode): ExtractedAnnotation[] {
        return this.prefixOf(declaration).annotations.flatMap((annotation) => annotation.badges);
    }
}

/** `callee<T>(arguments) { lambda }`, possibly with a receiver, which the grammar represents by up to three nodes. */
export interface Call {
    /** Outermost node, which includes the receiver. */
    readonly node: SyntaxNode;
    /** What is called: an identifier unless an arbitrary expression is invoked. */
    readonly callee: SyntaxNode;
    /** The callee as written, e.g. `launch`, or `"returns null"` for DSL blocks that invoke a string. */
    readonly name: string;
    readonly receiver: Receiver | undefined;
    readonly typeArguments: OffsetRange | undefined;
    /** Parenthesized arguments including the parentheses. */
    readonly valueArguments: SyntaxNode | undefined;
    /** Trailing lambda including its label. */
    readonly lambdaArgument: SyntaxNode | undefined;
}

/** Left side of a qualified expression, with the operator behind it. */
export interface Receiver {
    readonly expression: SyntaxNode;
    readonly operator: string;
}

/** Interprets `node` as a call, or returns `undefined` if it is none or merely a part of the call around it. */
export function callOf(tree: KotlinTree, node: SyntaxNode | undefined): Call | undefined {
    if (node?.type !== 'call_expression' || callBeforeLambda(node.parent) === node) {
        return undefined;
    }
    let inner = node;
    let lambdaArgument = firstChild(node, 'annotated_lambda');
    for (let call = callBeforeLambda(node); call !== undefined; call = callBeforeLambda(call)) {
        inner = call;
        lambdaArgument = firstChild(call, 'annotated_lambda') ?? lambdaArgument;
    }
    const invoked = inner.children[0];
    if (invoked === undefined) {
        return undefined;
    }
    const qualified = splitQualified(invoked);
    const callee = qualified?.selector ?? invoked;
    return {
        node,
        callee,
        name: callee.type === 'identifier' ? unquote(tree.textOf(callee)) : compactLabel(tree.textOf(callee), MAX_CALLEE_LENGTH),
        receiver: qualified?.receiver,
        typeArguments: firstChild(inner, 'type_arguments') ?? tree.hiddenArgumentsOf(callee),
        valueArguments: firstChild(inner, 'value_arguments'),
        lambdaArgument,
    };
}

/** The node of `f(x)` in `f(x) { ... }`, which the grammar takes for the callee of another call. */
function callBeforeLambda(node: SyntaxNode | undefined): SyntaxNode | undefined {
    const callee = node?.children[0];
    const isLambdaOnly = node?.type === 'call_expression' && firstChild(node, 'value_arguments', 'type_arguments') === undefined;
    return isLambdaOnly && callee?.type === 'call_expression' ? callee : undefined;
}

/** Splits `receiver.selector`, or returns `undefined` for any other expression. */
export function splitQualified(node: SyntaxNode): { readonly receiver: Receiver; readonly selector: SyntaxNode } | undefined {
    const [expression, sign] = node.children;
    const operator = sign?.type ?? '';
    const selector = node.children.at(-1);
    // `Type::class` is a value rather than a member access
    const isAccess = node.type === 'navigation_expression' && ['.', '?.'].includes(operator);
    return isAccess && expression && selector ? { receiver: { expression, operator }, selector } : undefined;
}

/** The lambda passed behind the parentheses of `call`. */
export function trailingLambdaOf(call: Call | undefined): SyntaxNode | undefined {
    return firstChild(call?.lambdaArgument, 'lambda_literal');
}

/** Whether the braces of the trailing lambda of `call` span several lines. */
export function hasMultiLineLambda(tree: KotlinTree, call: Call | undefined): call is Call {
    const lambda = trailingLambdaOf(call);
    return lambda !== undefined && tree.textOf(lambda).includes('\n');
}

/** The call that `lambda` trails, or `undefined`. */
export function lambdaOwner(tree: KotlinTree, lambda: SyntaxNode): Call | undefined {
    const argument = lambda.parent;
    return argument?.type === 'annotated_lambda' ? callOf(tree, argument.parent) : undefined;
}

/** Arguments of `call` within its parentheses. */
export function argumentsOf(call: Call): SyntaxNode[] {
    return (call.valueArguments?.children ?? []).filter((child) => child.type === 'value_argument');
}

/** The value of a `name = value`, `*value`, or plain argument. */
export function argumentValue(argument: SyntaxNode): SyntaxNode | undefined {
    return argument.children.at(-1);
}

/** Removes the postfix operators from `expression`, as in `items!!`. */
export function withoutPostfix(expression: SyntaxNode): SyntaxNode {
    let current = expression;
    while (isPostfix(current)) {
        current = current.children[0] ?? current;
    }
    return current;
}

/** Whether `node` is an operator applied to the expression in front of it, such as `x!!`. */
export function isPostfix(node: SyntaxNode | undefined): boolean {
    return node?.type === 'unary_expression' && node.children[0]?.isNamed === true && node.children.length > 1;
}

/** Operator of a binary expression or assignment. */
export function operatorOf(node: SyntaxNode): string | undefined {
    return node.children.find((child) => child.field === 'operator')?.type;
}

/** Identifier without the backticks around unusual names. */
export function unquote(identifier: string): string {
    return identifier.replace(/^`(.*)`$/s, '$1');
}

/** Modifier keywords in front of `declaration`. */
export function modifiersOf(tree: KotlinTree, declaration: SyntaxNode): ReadonlySet<string> {
    return new Set(firstChild(declaration, 'modifiers')?.children.map((modifier) => tree.textOf(modifier)));
}
