import type { Node, Tree } from 'web-tree-sitter';

/**
 * Immutable, newline-normalized view of one document version.
 *
 * JetBrains documents always use `\n`, so analysis runs on normalized text here as well; that keeps content
 * hashes and golden files identical across both products. Convert offsets with `lineAt`/`columnAt` rather than
 * applying them to the raw document, whose line endings may differ.
 */
export class SourceText {
    readonly text: string;
    readonly lines: readonly string[];
    readonly lineStarts: readonly number[];

    constructor(rawText: string) {
        this.text = rawText.replace(/\r\n?/g, '\n');
        this.lines = this.text.split('\n');
        const starts: number[] = [];
        let offset = 0;
        for (const line of this.lines) {
            starts.push(offset);
            offset += line.length + 1;
        }
        this.lineStarts = starts;
    }

    /** 0-based line containing `offset`, clamped to the document. */
    lineAt(offset: number): number {
        let low = 0;
        let high = this.lineStarts.length - 1;
        while (low < high) {
            const middle = (low + high + 1) >> 1;
            if ((this.lineStarts[middle] ?? 0) <= offset) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return low;
    }

    /** 0-based UTF-16 column of `offset` within its line. */
    columnAt(offset: number): number {
        return offset - (this.lineStarts[this.lineAt(offset)] ?? 0);
    }

    /** Offset of `line`/`column`, clamped to the line's length. */
    offsetAt(line: number, column: number): number {
        const clampedLine = Math.min(Math.max(line, 0), this.lines.length - 1);
        const length = this.lines[clampedLine]?.length ?? 0;
        return (this.lineStarts[clampedLine] ?? 0) + Math.min(Math.max(column, 0), length);
    }

    /** Text of `line`, or an empty string when out of range. */
    line(line: number): string {
        return this.lines[line] ?? '';
    }
}

/** Source text plus its syntax tree, for languages analyzed with tree-sitter. */
export class ParsedSource extends SourceText {
    readonly tree: Tree | undefined;

    constructor(rawText: string, tree?: Tree) {
        super(rawText);
        this.tree = tree;
    }

    /** Root syntax node; throws when the language has no grammar, which is a programming error. */
    get root(): Node {
        if (this.tree === undefined) {
            throw new Error('This language is not analyzed with tree-sitter.');
        }
        return this.tree.rootNode;
    }
}
