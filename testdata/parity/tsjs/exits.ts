export async function* readAll(source: Source, limit: number): AsyncGenerator<Item> {
    if (limit <= 0) return;

    scan: for (const page of source.pages) {
        for await (const item of page.items()) {
            if (item.hidden) continue;
            if (item.last) break scan;
            if (item.section) continue scan;
            switch (item.kind) {
                case 'end':
                    break;
                case 'stop':
                    break scan;
                default:
                    yield item;
            }
        }
        while (true) {
            break;
        }
    }

    yield* source.trailer();
    yield;
}

export function open(path: string): Promise<Handle> {
    const text = `return ${path}; throw 1; await x`; // return early? throw?
    if (!path) return Promise.reject(new TypeError('path'));
    return new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('timeout')), 1000);
        connect(path, (error, handle) => {
            if (error) return reject(error);
            clearTimeout(timer);
            resolve(handle);
        });
        fallback.catch(reject);
    });
}

function reject(reason: string): never {
    throw new Error(
        reason, // shown to the user
    );
}

export async function main(argv: string[]) {
    try {
        const handle = await open(argv[2]);
        console.log((await handle.read()).toString());
    } catch (error) {
        reject('not a promise executor');
        process.exit(1);
    } finally {
        await cleanup();
    }
    return {
        code: 0,
        /* nothing else */
    };
}
