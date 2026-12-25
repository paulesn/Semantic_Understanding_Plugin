/** Formats `code` as a Markdown code span, whatever characters it contains. */
export function codeSpan(code: string): string {
    const longestRun = Math.max(0, ...(code.match(/`+/g) ?? []).map((run) => run.length));
    const fence = '`'.repeat(longestRun + 1);
    // One space on each side is dropped again; it keeps backticks in the code apart from the fence
    const padding = /^`|`$|^ .* $/.test(code) ? ' ' : '';
    return `${fence}${padding}${code}${padding}${fence}`;
}
