package com.example.checkout;

class Clauses {

    void charge(Order order) {
        try {
            gateway.charge(order);
        } catch (DeclinedException e) {
            // Ask for another card

            if (order.isOnline()) {
                notifyCustomer(order);
            }
        } catch (TimeoutException e) {
            // Repeating the request is safe
            // because the gateway knows its number
            if (order.hasNumber()) {
                retryLater(order);
            }
        } catch (IOException e) {
            if (e.isTransient()) {
                retryLater(order);
            }
        } catch (RuntimeException e) {
            // Nobody knows whether the customer has paid

            // Keep others from charging again
            synchronized (pending) {
                pending.add(order);
            }
        } finally {
            try {
                gateway.close();
            } catch (IOException e) {
                // The connection is gone anyway
                log(e);
                metrics.count("close");
            }
        }
    }

    void listen(Queue queue) {
        queue.subscribe(message -> {
            handle(message);
        }, failure -> {
            // Broken messages are kept for inspection
            if (failure.isPermanent()) {
                queue.park(failure.message());
            }
        }, () -> {
            // @step: Reconnect
            // The server closes idle connections
            queue.reconnect();
            queue.resume();
            // @end
        }, rest -> {
            rest.forEach(message -> {
                // Too late to handle it
                queue.park(message);
            });
        }, () -> {
            // Runs before the queue is closed
            /** Counts what was left. */
            class Counter {
                int count;
            }
            report(new Counter());
        }, () -> {
            // noinspection LoopStatementThatDoesntLoop
            while (queue.isOpen()) {
                queue.close();
            }
        });
    }
}
