import { readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, join } from 'node:path';
import { parseHttpUrl } from './presets.ts';

/** API key of an OpenCode installation on this machine. */
export interface DetectedOpenCodeKey {
    readonly apiKey: string;
    /** Where the key was found, for display. */
    readonly source: string;
}

const KEY_ORIGIN = 'https://opencode.ai';
const KEY_VARIABLES = ['OPENCODE_API_KEY', 'OPENCODE_ZEN_API_KEY'];
const PROVIDER_ENTRIES = ['opencode-go', 'opencode', 'opencode-zen', 'zen'];

/** Whether an OpenCode API key belongs to the server at `baseUrl`, so that it may be sent there. */
export function isOpenCodeServer(baseUrl: string): boolean {
    return parseHttpUrl(baseUrl)?.origin === KEY_ORIGIN;
}

/**
 * Looks for an OpenCode API key in the environment and in the credentials of the OpenCode CLI, so that its users need
 * not enter it again. Never reports the content of unreadable files.
 */
export function detectOpenCodeKey(environment: NodeJS.ProcessEnv = process.env, home: string = homedir()): DetectedOpenCodeKey | undefined {
    for (const variable of KEY_VARIABLES) {
        const apiKey = environment[variable]?.trim();
        if (apiKey) {
            return { apiKey, source: `${variable} environment variable` };
        }
    }
    for (const path of authPaths(environment, home)) {
        const apiKey = parseOpenCodeAuth(readIfPossible(path));
        if (apiKey !== undefined) {
            return { apiKey, source: `OpenCode CLI (${basename(path)})` };
        }
    }
    return undefined;
}

/** Extracts the API key from the content of the OpenCode CLI's `auth.json`. */
export function parseOpenCodeAuth(json: string): string | undefined {
    let root: unknown;
    try {
        root = JSON.parse(json);
    } catch {
        return undefined;
    }
    return PROVIDER_ENTRIES.map((provider) => property(root, provider))
        .map((entry) => (typeof entry === 'object' ? keyOf(entry) : entry))
        .find((key): key is string => typeof key === 'string' && key.trim() !== '')
        ?.trim();
}

function keyOf(entry: unknown): unknown {
    return property(entry, 'key') ?? property(entry, 'apiKey') ?? property(entry, 'access');
}

function authPaths(environment: NodeJS.ProcessEnv, home: string): string[] {
    const dataHome = environment['XDG_DATA_HOME']?.trim();
    return [
        ...(dataHome ? [join(dataHome, 'opencode', 'auth.json')] : []),
        join(home, '.local', 'share', 'opencode', 'auth.json'),
        join(home, '.config', 'opencode', 'auth.json'),
    ];
}

function readIfPossible(path: string): string {
    try {
        return readFileSync(path, 'utf8');
    } catch {
        return '';
    }
}

function property(value: unknown, name: string): unknown {
    return typeof value === 'object' && value !== null ? (value as Readonly<Record<string, unknown>>)[name] : undefined;
}
