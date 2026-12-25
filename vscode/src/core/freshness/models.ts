/**
 * Whether a block's description still matches its implementation.
 *
 * - `UNKNOWN`: no explicit description, or freshness cannot be determined.
 * - `FRESH`: the description matches the recorded code hash.
 * - `STALE`: the code changed since the description was written or verified.
 */
export type FreshnessStatus = 'UNKNOWN' | 'FRESH' | 'STALE';
