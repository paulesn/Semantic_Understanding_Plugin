import { useMemo } from 'react';

export function OrderList({ orders }: Props) {
    const open = useMemo(() => {
        return orders.filter((order) => order.price > 0);
    }, [orders]);

    return (
        <section>
            <h1>Orders</h1>
            <p>{open.length} open</p>
            <ul>
                {open.map((order) => (
                    <li key={order.id}>{order.name}</li>
                ))}
            </ul>
        </section>
    );
}
