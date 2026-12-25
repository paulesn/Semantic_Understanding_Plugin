import assert from 'node:assert/strict';

/** Kotlin's `trimIndent()`: drops the first and last line if blank, and the common indentation of all others. */
export function trimIndent(text: string): string {
    const lines = text.split('\n');
    const isBlank = (line: string | undefined): boolean => line?.trim() === '';
    if (isBlank(lines[0])) {
        lines.shift();
    }
    if (isBlank(lines.at(-1))) {
        lines.pop();
    }
    const indent = Math.min(...lines.filter((line) => !isBlank(line)).map((line) => /^\s*/.exec(line)?.[0].length ?? 0));
    return lines.map((line) => line.slice(indent)).join('\n');
}

/** The lines of `text` after `trimIndent`. */
export function linesOf(text: string): string[] {
    return trimIndent(text).split('\n');
}

/** Asserts that `action` finishes soon. With an effort that grows faster than its long input, it would take minutes. */
export function assertFast(action: () => unknown): void {
    const start = performance.now();
    action();
    assert.ok(performance.now() - start < 10_000);
}
