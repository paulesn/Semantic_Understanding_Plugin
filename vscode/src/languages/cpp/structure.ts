import type { SemanticBlockKind } from '../../core/blocks/models.ts';
import type { ExitPoint } from '../../core/exits/models.ts';
import type { TokenStream } from './tokens.ts';

/** Enclosing namespace or class of a declaration; `name` is empty for anonymous namespaces. */
export interface ScopeName {
    readonly name: string;
    readonly isNamespace: boolean;
}

/** A construct that can become a block, whatever number of lines it covers. */
export interface CppConstruct {
    readonly kind: SemanticBlockKind;
    /** Summary shown while the construct has no description. */
    readonly label: string;
    readonly startOffset: number;
    readonly endOffset: number;
    /** Line of the first token, including `template <...>` and attributes. */
    readonly startLine: number;
    readonly endLine: number;
    /** Whether the construct is documented with `///` rather than `//`. */
    readonly isDeclaration?: boolean;
    /** Declaration up to its body, without template prefix and attributes. */
    readonly header?: string | undefined;
    readonly symbolName?: string | undefined;
    /** Attributes such as `nodiscard("reason")`, without brackets. */
    readonly attributes?: readonly string[];
    readonly details?: readonly string[];
    /**
     * Line on which the body opens, for constructs that can follow other code on their first line and may therefore be
     * described by the first comment in the body: lambdas, `catch` clauses, `#elif`, and `#else`.
     */
    readonly bodyLine?: number | undefined;
    /** Author-provided description (`#pragma region <name>`). */
    readonly explicitName?: string | undefined;
    /** Whether this is a `case` group, whose preceding comment may be a "fall through" remark. */
    readonly isCaseGroup?: boolean;
    /** Identity of a function definition, for finding its declaration in a header. */
    readonly function?: CppFunction | undefined;
}

/** A function declaration or definition. */
export interface CppFunction {
    /** Enclosing namespaces and classes, outermost first, including those of a qualified name. */
    readonly path: readonly ScopeName[];
    /** Unqualified name, e.g. `parse`, `~Parser`, or `operator==`. */
    readonly name: string;
    /** Text of each parameter without its name and default value. */
    readonly parameterTypes: readonly string[];
    /** Whether other files cannot declare this function (`static` at namespace scope). */
    readonly hasInternalLinkage: boolean;
    readonly startLine: number;
    readonly endLine: number;
}

/** Everything the language support derives from one version of a file. */
export interface CppStructure {
    readonly stream: TokenStream;
    /** All constructs in source order, enclosing ones first. */
    readonly constructs: readonly CppConstruct[];
    /** Declared and defined functions outside of function bodies. */
    readonly functions: readonly CppFunction[];
    /** Exit points in source order. */
    readonly exits: readonly ExitPoint[];
}

/** Paths of the `#include "..."` directives in `stream`. */
export function quotedIncludes(stream: TokenStream): string[] {
    return stream.directives
        .filter((directive) => directive.name === 'include' && directive.argument.startsWith('"'))
        .map((directive) => directive.argument.replace(/^"+|"+$/g, ''));
}
