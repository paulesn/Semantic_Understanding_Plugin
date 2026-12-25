import { readFile } from 'node:fs/promises';

/** Limits that apply to every import. */
interface Limits {
    readonly rows: number;
    readonly retries: number;
}

// Reads a file of orders, skipping what cannot be used.
export async function* importOrders(path: string, limits: Limits): AsyncGenerator<string> {
    if (limits.rows <= 0) return;
    const text = await readWithRetries(path, limits.retries);

    let count = 0;
    rows: for (const row of text.split('\n')) {
        if (row === '') continue;
        for (const cell of row.split(';')) {
            if (cell.startsWith('#')) continue rows;
            if (cell === 'END') break rows;
        }
        if (++count > limits.rows) throw new RangeError(`More than ${limits.rows} rows & <none> of them \`ignored\``);
        yield row;
    }
}

// Network drives fail now and then.
async function readWithRetries(path: string, retries: number): Promise<string> {
    for (let attempt = 0; ; attempt++) {
        try {
            return await readFile(path, 'utf8');
        } catch (error) {
            if (attempt >= retries) throw error;
        } finally {
            console.log(`attempt ${attempt} to read ${path}`);
        }
    }
}
