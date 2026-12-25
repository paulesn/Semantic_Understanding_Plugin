import { childInField, firstChild, type SyntaxNode, type SyntaxTree } from '../nodes.ts';
import { argumentsOf, calleeName, codeText, isParenthesesOrAssertion, lastSegment, nameText } from './syntax.ts';

/**
 * The declaration or statement a value belongs to, e.g. `export const x = <value>;`, `x: <value>`, `this.x = <value>;`,
 * `export default <value>;`, or `<value>;` on its own.
 */
export interface ValueBinding {
    /** Node whose lines the value's block covers, apart from modifiers around it. */
    readonly owner: SyntaxNode;
    /** What precedes the value in a label, e.g. `const x = `; empty for a statement of its own. */
    readonly prefix: string;
    /** Name the value can be referred to by, if it has one. */
    readonly symbolName?: string | undefined;
}

/** Stands for the name of a value that is only known as the default export. */
export const DEFAULT_EXPORT = 'default';

const MAX_TARGET_LENGTH = 40;

/** Calls returning an enhanced version of the function they receive, which therefore keeps its name. */
const FUNCTION_WRAPPERS: ReadonlySet<string> = new Set([
    ...['memo', 'forwardRef', 'observer', 'cache'],
    ...['debounce', 'throttle', 'memoize', 'once', 'asyncHandler', 'expressAsyncHandler', 'catchAsync'],
]);

/** Finds what `value` is bound to, or returns `undefined` when it is part of a larger expression. */
export function bindingOf(tree: SyntaxTree, value: SyntaxNode): ValueBinding | undefined {
    const expression = outermostEquivalent(value);
    const { parent } = expression;
    switch (parent?.type) {
        case 'variable_declarator':
            return expression.field === 'value' ? bindingOfVariable(tree, parent) : undefined;
        case 'public_field_definition': {
            const name = childInField(parent, 'name');
            if (expression.field !== 'value' || name === undefined || name.type === 'computed_property_name') {
                return undefined;
            }
            return { owner: parent, prefix: `${tree.textOf(name)} = `, symbolName: tree.textOf(name) };
        }
        case 'pair': {
            const key = childInField(parent, 'key');
            if (expression.field !== 'value' || key === undefined) {
                return undefined;
            }
            const name = nameText(tree, key);
            return { owner: parent, prefix: `${name}: `, symbolName: name };
        }
        case 'assignment_pattern':
        case 'object_assignment_pattern':
            return expression.field === 'right' ? bindingOfDefault(tree, parent) : undefined;
        case 'assignment_expression':
            return expression.field === 'right' ? bindingOfAssignment(tree, parent) : undefined;
        case 'export_statement':
            if (firstChild(parent, 'default') !== undefined) {
                return { owner: parent, prefix: 'export default ', symbolName: DEFAULT_EXPORT };
            }
            return firstChild(parent, '=') === undefined ? undefined : { owner: parent, prefix: 'export = ', symbolName: 'export' };
        case 'expression_statement':
            return { owner: parent, prefix: '' };
        default:
            return undefined;
    }
}

/**
 * Finds the binding giving the function `node` its name, looking through wrappers such as `memo(...)` or `forwardRef(...)`.
 * Returns `undefined` for anonymous functions.
 */
export function functionBindingOf(tree: SyntaxTree, node: SyntaxNode): ValueBinding | undefined {
    let value = node;
    for (;;) {
        const binding = bindingOf(tree, value);
        if (binding !== undefined) {
            return binding.symbolName === undefined ? undefined : binding;
        }
        const argument = outermostEquivalent(value);
        const call = argument.parent?.type === 'arguments' ? argument.parent.parent : undefined;
        if (
            call?.type !== 'call_expression' ||
            !FUNCTION_WRAPPERS.has(calleeName(tree, call) ?? '') ||
            argumentsOf(call)[0] !== argument
        ) {
            return undefined;
        }
        value = call;
    }
}

/** Climbs through parentheses, type assertions, and `await`, none of which change what a value is. */
function outermostEquivalent(value: SyntaxNode): SyntaxNode {
    let current = value;
    while (current.parent !== undefined && (isParenthesesOrAssertion(current.parent) || current.parent.type === 'await_expression')) {
        current = current.parent;
    }
    return current;
}

function bindingOfVariable(tree: SyntaxTree, declarator: SyntaxNode): ValueBinding | undefined {
    const target = childInField(declarator, 'name');
    const statement = declarator.parent;
    if (target === undefined || statement === undefined) {
        return undefined;
    }
    const keyword = childInField(statement, 'kind') ?? statement.children[0];
    const isOnlyVariable = firstChild(statement, ',') === undefined;
    const isName = target.type === 'identifier';
    const name = isName ? tree.textOf(target) : codeText(tree, target, MAX_TARGET_LENGTH);
    return {
        // The whole statement, unless it declares several variables
        owner: isOnlyVariable ? statement : declarator,
        prefix: `${keyword === undefined ? '' : `${tree.textOf(keyword)} `}${name} = `,
        symbolName: isName ? name : undefined,
    };
}

/** The binding of a default value in `const { a = <value>, b: c = <value> } = d`. Those of parameters are anonymous. */
function bindingOfDefault(tree: SyntaxTree, pattern: SyntaxNode): ValueBinding | undefined {
    const target = childInField(pattern, 'left');
    let destructured = pattern;
    while (destructured.parent !== undefined && /_pattern$/.test(destructured.parent.type)) {
        destructured = destructured.parent;
    }
    const declaration = destructured.parent?.type;
    const isVariable = declaration === 'variable_declarator' || declaration === 'for_in_statement';
    const isShorthand = pattern.type === 'object_assignment_pattern';
    if (target === undefined || !/identifier/.test(target.type) || !(isVariable || (isShorthand && declaration === 'assignment_expression'))) {
        return undefined;
    }
    const name = tree.textOf(target);
    return { owner: pattern, prefix: `${name} = `, symbolName: name };
}

function bindingOfAssignment(tree: SyntaxTree, assignment: SyntaxNode): ValueBinding | undefined {
    const left = childInField(assignment, 'left');
    // The parser takes `await using x = open()` for an awaited assignment
    const usingKeyword = firstChild(assignment, 'using');
    const statement = (usingKeyword === undefined ? assignment : outermostEquivalent(assignment)).parent;
    if (left === undefined || statement?.type !== 'expression_statement') {
        return undefined;
    }
    const target = codeText(tree, left, MAX_TARGET_LENGTH);
    return { owner: statement, prefix: `${usingKeyword === undefined ? '' : 'using '}${target} = `, symbolName: lastSegment(target) };
}
