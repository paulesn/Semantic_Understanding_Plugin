import { useEffect, useState } from 'react';

interface Order {
    readonly id: string;
    readonly total: number;
}

/**
 * Table of the orders of a customer.
 *
 * Reloads whenever the customer changes.
 */
export function OrderTable({ customer }: { customer: string }) {
    const [orders, setOrders] = useState<Order[]>([]);

    // Loads the orders of the customer
    useEffect(() => {
        const abortion = new AbortController();
        void load(customer, abortion.signal).then(setOrders);
        return () => abortion.abort();
    }, [customer]);

    const total = orders
        .filter((order) => order.total > 0)
        .map((order) => order.total)
        .reduce((sum, value) => sum + value, 0);

    return (
        <table>
            {/* @step: Head of the table */}
            <thead>
                <tr><th>Order</th></tr>
            </thead>
            {/* @end */}
            {orders.map((order) => (
                <tr key={order.id}>
                    <td>{order.total}</td>
                </tr>
            ))}
            <tfoot>{total}</tfoot>
        </table>
    );
}

/** Reads orders from the server. */
async function load(customer: string, signal: AbortSignal): Promise<Order[]> {
    const response = await fetch(`/orders?customer=${customer}`, { signal });
    if (!response.ok) {
        throw new Error(response.statusText);
    }
    return response.json();
}
