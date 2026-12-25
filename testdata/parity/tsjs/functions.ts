import { db, type Row } from './db';

/** Options shared by all queries. */
type QueryOptions = { limit?: number };

/**
 * Loads a user by id.
 *
 * Falls back to the {@link Replica#find replica} when `a < b && c` or {@code Map<K, {}>} holds,
 * see {@link https://example.com/#replicas}.
 *
 * @param id - Primary key of the user.
 * @param {QueryOptions} [options={}] - Query options,
 *   merged with the defaults.
 * @returns {Promise<Row>} The <b>matching</b> {@link Row}.
 * @throws {NotFoundError} If there is no such user.
 */
export async function loadUser(id: string, options: QueryOptions = {}): Promise<Row> {
    return db.find('users', id, options);
}

function formatName(user: Row): string;
function formatName(user: Row, locale: string): string;
function formatName(
    user: Row,
    locale = 'en',
): string {
    return new Intl.DisplayNames([locale], { type: 'language' }).of(user.name) ?? user.name;
}

/**
 * @param rows Rows to print.
 */
export const printRows = (rows: Row[]): void => {
    rows.forEach((row) => console.log(row));
};

// Doubles as the default comparator.
const byName = (a: Row, b: Row) =>
    a.name.localeCompare(b.name);

const isAdmin = (user: Row) => user.role === 'admin'; // single line, no block

/** Walks the tree depth-first. */
function* walk(node: Row): Generator<Row> {
    yield node;
    yield* node.children;
}

export const withRetry = (attempts: number) => async (task: () => Promise<void>) => {
    await task();
    console.log(attempts);
};

const legacy = function namedInside(this: Row) {
    return this.id;
};

const api = {
    /** Lists every user. */
    list() {
        return db.all('users');
    },
    remove: async (id: string) => {
        await db.delete('users', id);
    },
    get size() {
        return db.count('users');
    },
    'quoted-name': function () {
        return null;
    },
};

export default function main(): void {
    printRows([]);
    void [byName, isAdmin, legacy, api, walk, withRetry, formatName];
}
