import type { SemanticBlockKind } from '../../core/blocks/models.ts';
import { compactLabel } from '../../core/lang/blockFactory.ts';
import { childInField, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
import { simpleName } from './syntax.ts';

/** A single call is not a chain; shorter spans are readable without a card. */
export const MIN_CHAINED_CALLS = 2;
export const MIN_CHAIN_LINES = 3;

const MAX_RECEIVER_LENGTH = 40;
const MAX_LABEL_LENGTH = 80;

const ASYNC_TYPES: ReadonlySet<string> = new Set([
    'CompletableFuture', 'Mono', 'Flux', 'Observable', 'Flowable', 'Single', 'Maybe', 'Completable', 'Uni', 'Multi',
]);

const ASYNC_CALLS: ReadonlySet<string> = new Set([
    'supplyAsync', 'runAsync', 'sendAsync',
    'thenApply', 'thenApplyAsync', 'thenAccept', 'thenAcceptAsync', 'thenRun', 'thenRunAsync',
    'thenCompose', 'thenComposeAsync', 'thenCombine', 'thenCombineAsync', 'thenAcceptBoth', 'thenAcceptBothAsync',
    'runAfterBoth', 'runAfterEither', 'acceptEither', 'applyToEither',
    'handleAsync', 'whenComplete', 'whenCompleteAsync',
    'exceptionally', 'exceptionallyAsync', 'exceptionallyCompose', 'orTimeout', 'completeOnTimeout',
    'subscribe', 'subscribeOn', 'publishOn', 'observeOn',
    'doOnNext', 'doOnError', 'doOnSuccess', 'doOnComplete', 'doOnSubscribe', 'doFinally',
    'onErrorResume', 'onErrorReturn', 'onErrorMap', 'switchIfEmpty', 'bodyToMono', 'bodyToFlux',
]);

const BUILDER_CALLS: ReadonlySet<string> = new Set(['builder', 'newBuilder', 'toBuilder', 'build']);

/** Fluent chain of method calls such as `orders.stream().filter(...).toList()`, reduced to its names. */
export interface MethodChain {
    /** Decided by well-known names only, so that no type resolution is needed. */
    readonly kind: SemanticBlockKind;
    /** Source-like rendering with all arguments elided. */
    readonly label: string;
    readonly callCount: number;
}

/** Whether `call` is the receiver of a further call and therefore covered by the chain ending there. */
export function isInnerLink(call: SyntaxNode): boolean {
    let link = call;
    while (link.parent?.type === 'field_access' && link.field === 'object') {
        link = link.parent;
    }
    return link.parent?.type === 'method_invocation' && link.field === 'object';
}

/** Unrolls the chain ending in `lastCall`. */
export function methodChainOf(tree: SyntaxTree, lastCall: SyntaxNode): MethodChain {
    // All collected from right to left
    const segments: string[] = [];
    const receivers: string[] = [];
    const calls: string[] = [];
    for (let current: SyntaxNode | undefined = lastCall; current !== undefined; ) {
        const link: SyntaxNode = current;
        const receiver = childInField(link, 'object');
        const superKeyword = link.children.find((child) => child.type === 'super' && child.field === undefined);
        if (link.type === 'method_invocation' || (link.type === 'field_access' && childInField(link, 'field')?.type !== 'this')) {
            const name = textOrUnknown(tree, childInField(link, link.type === 'field_access' ? 'field' : 'name'));
            if (link.type === 'method_invocation') {
                calls.push(name);
                segments.push(`${name}()`);
            } else {
                receivers.push(name);
                segments.push(name);
            }
            if (superKeyword === undefined) {
                current = receiver;
            } else {
                // The grammar has no node for the `Outer.super` in `Outer.super.call()`
                segments.push(compactLabel(tree.codeBetween(link.start, superKeyword.end), MAX_RECEIVER_LENGTH));
                current = undefined;
            }
        } else {
            if (link.type === 'identifier') {
                receivers.push(tree.textOf(link));
            }
            segments.push(receiverLabel(tree, link));
            current = undefined;
        }
    }
    return {
        kind: kindOf(receivers, calls),
        label: compactLabel(segments.reverse().join('.'), MAX_LABEL_LENGTH),
        callCount: calls.length,
    };
}

function receiverLabel(tree: SyntaxTree, receiver: SyntaxNode): string {
    if (receiver.type === 'identifier') {
        return textOrUnknown(tree, receiver);
    }
    const createdType = receiver.type === 'object_creation_expression' ? simpleName(tree, childInField(receiver, 'type')) : undefined;
    return createdType === undefined ? compactLabel(tree.codeOf(receiver), MAX_RECEIVER_LENGTH) : `new ${createdType}()`;
}

function textOrUnknown(tree: SyntaxTree, name: SyntaxNode | undefined): string {
    return (name && tree.textOf(name)) || '?';
}

function kindOf(receivers: readonly string[], calls: readonly string[]): SemanticBlockKind {
    if (receivers.some((name) => ASYNC_TYPES.has(name)) || calls.some((name) => ASYNC_CALLS.has(name))) {
        return 'ASYNC';
    }
    return calls.some((name) => BUILDER_CALLS.has(name)) ? 'DSL' : 'TRANSFORM';
}
