import { isBlank } from '../text.ts';

/** Name of the file recording which code each description was verified against. */
export const HASH_FILE_NAME = 'semantic-hashes.json';

/** To be raised whenever hashes of the same code change, as the recorded ones would make descriptions stale. */
const FORMAT_VERSION = 2;

/** Name of the object with the entries. Version 1 used `entries`, and would not check the version of this one. */
const ENTRIES = 'verified';

/** Verified state of one block. */
export interface StoredHash {
    /** Hash of the code the description was last known to match. */
    readonly bodyHash: string;
    readonly updatedAtEpochSec: number;
}

/** Recorded blocks by identity key. */
export type HashEntries = ReadonlyMap<string, StoredHash>;

/** Characters the JetBrains plugin's JSON writer escapes although JSON does not require it. */
const EXTRA_ESCAPES = /[<>&='\u2028\u2029]/g;

/** Serializes `entries` byte for byte like the JetBrains plugin does, so that teams using both get no spurious diffs. */
export function serializeHashes(entries: HashEntries): string {
    const sorted = [...entries.keys()].sort().map((key) => {
        const { bodyHash = '', updatedAtEpochSec = 0 } = entries.get(key) ?? {};
        return [key, { bodyHash, updatedAtEpochSec }] as const;
    });
    const json = JSON.stringify({ version: FORMAT_VERSION, [ENTRIES]: Object.fromEntries(sorted) }, null, 2);
    return `${json.replace(EXTRA_ESCAPES, (char) => `\\u${char.charCodeAt(0).toString(16).padStart(4, '0')}`)}\n`;
}

/**
 * Reads the content of a `semantic-hashes.json`, skipping malformed entries and those of older versions, whose hashes were
 * computed differently. Returns `undefined` if it cannot be understood, e.g. because it contains merge conflict markers or
 * was written by a newer version.
 */
export function deserializeHashes(json: string): Map<string, StoredHash> | undefined {
    let root: unknown;
    try {
        root = JSON.parse(json);
    } catch {
        return undefined;
    }
    if (!isRecord(root)) {
        return undefined;
    }
    const version = numberIn(root, 'version');
    if (version > FORMAT_VERSION) {
        return undefined;
    }
    const entries = root[ENTRIES];
    const result = new Map<string, StoredHash>();
    for (const [key, entry] of Object.entries(version === FORMAT_VERSION && isRecord(entries) ? entries : {})) {
        if (isRecord(entry) && typeof entry['bodyHash'] === 'string' && !isBlank(entry['bodyHash'])) {
            result.set(key, { bodyHash: entry['bodyHash'], updatedAtEpochSec: numberIn(entry, 'updatedAtEpochSec') });
        }
    }
    return result;
}

function numberIn(json: Readonly<Record<string, unknown>>, name: string): number {
    const value = json[name];
    return typeof value === 'number' ? value : 0;
}

function isRecord(value: unknown): value is Readonly<Record<string, unknown>> {
    return typeof value === 'object' && value !== null && !Array.isArray(value);
}
