import { useEffect, useState } from 'react';
import { load } from './load';

/** Keeps orders. */
@Injectable()
export class Store {
    orders: Order[] = [];

    @Guard('admin')
    remove(id: string): number {
        const before = this.orders.length;
        // Several orders may share an id
        for (const order of [...this.orders]) {
            if (order.id === id) {
                this.orders.splice(this.orders.indexOf(order), 1);
            }
        }
        return before - this.orders.length;
    }

    async refresh(): Promise<void> {
        this.orders = await load();
    }
}

export function OrderList({ store }: Props) {
    const [orders, setOrders] = useState(store.orders);
    useEffect(() => {
        const timer = setInterval(() => {
            setOrders([...store.orders]);
        }, 1000);
        return () => clearInterval(timer);
    }, [store]);

    const style = `
        color: red;
        width: 100%;
    `;
    return (
        <section style={style}>
            Accepts image/* and //cdn.example.com
            {orders.map((order) => (
                <article key={order.id} title={`
                    ${order.name}
                    open
                `}>
                    <b>{order.name}</b>
                    <i>{order.id}</i>
                </article>
            ))}
        </section>
    );
}

onStart((store) => {
    if (!store.isOpen) {
        return;
    }
    store.refresh();
});

export const format = (order: Order): string => {
    const name = order.name.trim();
    return `${order.id}: ${name}`;
};
