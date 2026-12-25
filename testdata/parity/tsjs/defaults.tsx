export function create(build: new (
    width: number,
    height: number,
) => Shape) {
    return new build(1, 1);
}

/**
 * Handles requests to /api/* and /static/*.
 *
 * @param options.onError called when a request fails
 */
export function serve(options: Partial<Options>) {
    const {
        port = 8080,
        // Without a handler, errors are only counted
        onError = (error: Error) => {
            counter.add(error.name);
        },
        close = async function () {
            await server.stop();
        },
        headers = {
            accept: 'application/json',
            connection: 'keep-alive',
            server: 'sample',
        },
    } = options;
    const [first = () => {
        return port;
    }] = options.callbacks ?? [];
    return <Server port={port} children={() => <Log onError={onError} onClose={close} />} headers={headers} first={first} />;
}

function render({ format = (value: number) => {
    return value.toFixed(2);
} }) {
    return () => {
        return !function () { return format(1); }();
    };
}

/*************************
 * Shows the progress.
 *************************/
function progress(done: number) {
    if (done > 100) {
        throw new RangeError(`Everything or more is done: ${done} 🎉🎉🎉🎉`);
    }
    return done;
}
