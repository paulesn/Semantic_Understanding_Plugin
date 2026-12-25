package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.exits.ExitPoint

/** Enclosing namespace or class of a declaration; [name] is empty for anonymous namespaces. */
internal data class CppScopeName(val name: String, val isNamespace: Boolean)

/**
 * A construct that can become a block, whatever number of lines it covers.
 *
 * @property label Summary shown while the construct has no description.
 * @property startLine Line of the first token, including `template <...>` and attributes.
 * @property isDeclaration Whether the construct is documented with `///` rather than `//`.
 * @property header Declaration up to its body, without template prefix and attributes.
 * @property attributes Attributes such as `nodiscard("reason")`, without brackets.
 * @property bodyLine Line on which the body opens, for constructs that can follow other code on their first line and may
 *   therefore be described by the first comment in the body: lambdas, `catch` clauses, `#elif`, and `#else`.
 * @property explicitName Author-provided description (`#pragma region <name>`).
 * @property isCaseGroup Whether this is a `case` group, whose preceding comment may be a "fall through" remark.
 * @property function Identity of a function definition, for finding its declaration in a header.
 */
internal class CppConstruct(
    val kind: SemanticBlockKind,
    val label: String,
    val startOffset: Int,
    val endOffset: Int,
    val startLine: Int,
    val endLine: Int,
    val isDeclaration: Boolean = false,
    val header: String? = null,
    val symbolName: String? = null,
    val attributes: List<String> = emptyList(),
    val details: List<String> = emptyList(),
    val bodyLine: Int? = null,
    val explicitName: String? = null,
    val isCaseGroup: Boolean = false,
    val function: CppFunction? = null,
)

/**
 * A function declaration or definition.
 *
 * @property path Enclosing namespaces and classes, outermost first, including those of a qualified name.
 * @property name Unqualified name, e.g. `parse`, `~Parser`, or `operator==`.
 * @property parameterTypes Text of each parameter without its name and default value.
 * @property hasInternalLinkage Whether other files cannot declare this function (`static` at namespace scope).
 */
internal class CppFunction(
    val path: List<CppScopeName>,
    val name: String,
    val parameterTypes: List<String>,
    val hasInternalLinkage: Boolean,
    val startLine: Int,
    val endLine: Int,
)

/**
 * Everything the language support derives from one version of a file.
 *
 * @property constructs All constructs in source order, enclosing ones first.
 * @property functions Declared and defined functions outside function bodies.
 * @property exits Exit points in source order.
 */
internal class CppStructure(
    val stream: CppTokenStream,
    val constructs: List<CppConstruct>,
    val functions: List<CppFunction>,
    val exits: List<ExitPoint>,
) {
    /** Paths of the `#include "..."` directives. */
    val quotedIncludes: List<String>
        get() = stream.directives
            .filter { it.name == "include" && it.argument.startsWith('"') }
            .map { it.argument.trim('"') }
}
