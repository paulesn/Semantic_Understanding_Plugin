/** How often each of the `values` occurs. */
export function countEach(values: readonly string[]): ReadonlyMap<string, number> {
    const counts = new Map<string, number>();
    values.forEach((value) => counts.set(value, (counts.get(value) ?? 0) + 1));
    return counts;
}
