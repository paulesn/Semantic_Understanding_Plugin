import type { LineRange } from '../../core/blocks/models.ts';
import { isBlank } from '../../core/text.ts';

/**
 * Finds the ranges VS Code itself folds in languages without a folding provider: lines followed by more indented ones.
 *
 * VS Code stops doing so as soon as any extension provides folds, so an extension has to provide these as well in order
 * to not take away folds from the user.
 *
 * @param keepsTrailingBlankLines Whether blank lines at the end of a range stay visible, which VS Code does for languages
 *   whose blocks are delimited by indentation.
 */
export function indentationFolds(lines: readonly string[], tabSize: number, keepsTrailingBlankLines: boolean): LineRange[] {
    const folds: LineRange[] = [];
    // Lines that are still to be enclosed, the innermost ones last. `end` is the line below the ones seen so far
    const open: { readonly indentation: number; end: number }[] = [{ indentation: -1, end: lines.length }];
    for (let line = lines.length - 1; line >= 0; line--) {
        const text = lines[line] ?? '';
        let below = open.at(-1);
        if (isBlank(text)) {
            if (keepsTrailingBlankLines && below !== undefined) {
                below.end = line;
            }
            continue;
        }
        const indentation = indentationWidth(text, tabSize);
        if (below !== undefined && below.indentation > indentation) {
            while (below !== undefined && below.indentation > indentation) {
                open.pop();
                below = open.at(-1);
            }
            const end = (below?.end ?? lines.length) - 1;
            if (end > line) {
                folds.push({ start: line, end });
            }
        }
        if (below?.indentation === indentation) {
            below.end = line;
        } else {
            open.push({ indentation, end: line });
        }
    }
    return folds.reverse();
}

/** Column of the first character that is not white space, with tabs advancing to the next multiple of `tabSize`. */
function indentationWidth(line: string, tabSize: number): number {
    let width = 0;
    for (const char of line) {
        if (char === '\t') {
            width += tabSize - (width % tabSize);
        } else if (char === ' ') {
            width++;
        } else {
            break;
        }
    }
    return width;
}
