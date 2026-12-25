export function route(req: Request, handlers: Handler[]): Response {
    // Reject requests without a session early
    if (!req.session) {
        return unauthorized();
    } else if (req.session.expired && !req.session.canBeRefreshedSilently()) {
        return refresh(req.session);
    } else {
        touch(req.session);
    }

    outer: for (const handler of handlers) {
        for (let i = 0; i < handler.paths.length; i++) {
            if (handler.paths[i] === req.path) continue outer;
        }
    }

    for (const key in req.headers) {
        normalize(key);
    }

    /* Plain block comments do not describe anything */
    while (queue.length > 0) {
        queue.shift()?.();
    }

    do {
        poll();
    } while (!ready());

    switch (req.method) {
        case 'GET':
        case 'HEAD':
            // served from cache
            cache.read(req);
            break;
        // Mutations invalidate the cache
        case 'POST': {
            cache.clear();
            // falls through
        }
        case 'PATCH':
            audit(req);
            break;
        case 'OPTIONS': return preflight();
        default:
            log(req.method);
    }

    try {
        return dispatch(req);
    } catch (error) {
        // Translate known failures into responses
        if (error instanceof NotFoundError || error instanceof GoneError) {
            return notFound();
        }
        throw error;
    } finally {
        release(req);
    }
}

export async function drain(stream: AsyncIterable<Chunk>): Promise<void> {
    for await (const chunk of stream) {
        write(chunk);
    }
    try {
        await close();
    } catch {
        // ignored on purpose
    }
    transaction: {
        if (!begin()) break transaction;
        commit();
    }
}
