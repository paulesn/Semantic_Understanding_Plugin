import { Card, Empty, Spinner } from './ui';

function Row({ item, onRemove }) {
    return (
        <li>
            {item.done ? <s>{item.title}</s> : item.title}
            <button onClick={() => {
                onRemove(item.id);
            }}>
                Remove
            </button>
        </li>
    );
}

// Entry point of the page
export function TodoList({ items, loading, error, children }) {
    return (
        <>
            {loading ? (
                <Spinner />
            ) : error ? (
                <Card.Error message={error.message} />
            ) : (
                <ul>
                    {items
                        .filter((item) => !item.hidden)
                        .map((item) => {
                            const remove = () => {};
                            return <Row key={item.id} item={item} onRemove={remove} />;
                        })}
                </ul>
            )}

            {items.length === 0 && (
                <Empty>Nothing to do</Empty>
            )}
            {children ?? (
                <>
                    <hr />
                </>
            )}
            <Card
                title="Stats"
                // Rendered lazily
                render={(stats) => (
                    <b>{stats.count}</b>
                )}
            />
            {/* region Footer */}
            <footer>
                {['Help', 'About'].map((label) => <a key={label}>{label}</a>)}
            </footer>
            {/* endregion */}
        </>
    );
}

export function Help() {
    function ignore() {/* nothing to do */}

    return (
        <p onClick={ignore}>
            Write // to start a comment {/* literal slashes */}
            <a href="https://example.com/help">example.com // help</a>
        </p>
    ); // shown on every page
}
