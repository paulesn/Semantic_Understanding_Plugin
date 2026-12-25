import { type Node, Parser, type Tree } from 'web-tree-sitter';
import type { ParsedSource } from '../../core/source.ts';
import { parseText } from '../treeSitter.ts';
import { grammarTextOf } from './grammarText.ts';
import { hideBrokenStatements } from './recovery.ts';
import { KotlinTree } from './syntax.ts';

const trees = new WeakMap<ParsedSource, KotlinTree>();

/**
 * Syntax tree of a Kotlin file or script, built once per version. `source` must have been parsed from its grammar text; the
 * nodes of the result refer to the original text.
 */
export function kotlinTree(source: ParsedSource): KotlinTree {
    let tree = trees.get(source);
    if (tree === undefined) {
        tree = parseKotlin(source);
        trees.set(source, tree);
    }
    return tree;
}

function parseKotlin(source: ParsedSource): KotlinTree {
    const grammarText = grammarTextOf(source.text);
    const parser = new Parser();
    const parsed: Tree[] = [];
    // The scanner of the grammar never returns if the last line is an annotation without a line break
    const parseFile = (text: string): Tree | undefined => parseText(parser, `${text}\n`);
    const parse = (text: string): Node | undefined => {
        const tree = parseFile(text);
        if (tree !== undefined) {
            parsed.push(tree);
        }
        return tree?.rootNode;
    };
    const isValid = (text: string): boolean => {
        const tree = parseFile(text);
        const hasError = tree?.rootNode.hasError ?? true;
        tree?.delete();
        return !hasError;
    };
    try {
        const { root } = source;
        parser.setLanguage(root.tree.language);
        const recovered = root.hasError ? parse(hideBrokenStatements(grammarText, isValid)) : undefined;
        const isBetter = recovered?.hasError === false || errorLength(recovered) < errorLength(root);
        return new KotlinTree(source.text, (isBetter ? recovered : undefined) ?? root, grammarText);
    } finally {
        for (const tree of parsed) {
            tree.delete();
        }
        parser.delete();
    }
}

/** Number of characters that the grammar could not make sense of. */
function errorLength(root: Node | undefined): number {
    if (root === undefined) {
        return Infinity;
    }
    if (root.isError) {
        return root.endIndex - root.startIndex;
    }
    return root.descendantsOfType('ERROR').reduce((sum, error) => sum + error.endIndex - error.startIndex, 0);
}
