// @ts-nocheck The test workspace has no type declarations.
import { useMemo } from 'react';

/** Lists all open orders. */
export function Orders({ orders }: Props) {
    const open = useMemo(() => {
        return orders.filter((order) => order.price > 0);
    }, [orders]);

    return (
        <section>
            <h1>Orders</h1>
            {open.length === 0 && (
                <Empty />
            )}
            <ul>
                {open.map((order) => (
                    <Row key={order.id} order={order} />
                ))}
            </ul>
            <Footer />
        </section>
    );
}

export function Row({ order }: RowProps) {
    const label = `${order.items.length} items`;
    return <li>{label}</li>;
}
