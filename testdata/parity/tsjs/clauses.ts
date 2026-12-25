export async function charge(order: Order): Promise<void> {
    try {
        await gateway.charge(order);
    } catch (error) {
        // Repeating the request is safe
        // because the gateway knows its number
        if (order.hasNumber) {
            retryLater(order);
        }
    } finally {
        try {
            gateway.close();
        } catch (error) {
            // The connection is gone anyway
            log(error);
            metrics.count('close');
        }
    }

    try {
        await notifyCustomer(order);
    } catch (error) {
        // Ask for another address

        if (order.isOnline) {
            requestAddress(order);
        }
    } finally {
        for (const listener of listeners) {
            listener.onCharged(order);
        }
    }

    try {
        archive(order);
    } catch {
        // Nobody knows whether the order was written

        // Keep others from writing it again
        while (isLocked(order)) {
            await delay(100);
        }
    }
}

export function listen(queue: Queue): void {
    queue.subscribe((message) => {
        handle(message);
    }, (failure) => {
        // Broken messages are kept for inspection
        if (failure.isPermanent) {
            queue.park(failure.message);
        }
    }, () => {
        // @step: Reconnect
        // The server closes idle connections
        queue.reconnect();
        queue.resume();
        // @end
    }, (rest) => {
        rest.forEach((message) => {
            // Too late to handle it
            queue.park(message);
        });
    }, () => {
        // Runs before the queue is closed
        /** Counts what was left. */
        function count(): number {
            return queue.length;
        }
        report(count());
    }, () => {
        // eslint-disable-next-line no-unmodified-loop-condition
        while (queue.isOpen) {
            queue.close();
        }
    });
}
