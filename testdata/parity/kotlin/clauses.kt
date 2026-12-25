package com.example.checkout

fun charge(order: Order) {
    try {
        gateway.charge(order)
    } catch (e: DeclinedException) {
        // Ask for another card

        if (order.isOnline) {
            notifyCustomer(order)
        }
    } catch (e: TimeoutException) {
        // Repeating the request is safe
        // because the gateway knows its number
        if (order.hasNumber) {
            retryLater(order)
        }
    } catch (e: IOException) {
        when (e.reason) {
            Reason.BUSY -> retryLater(order)
            else -> log(e)
        }
    } catch (e: RuntimeException) {
        // Nobody knows whether the customer has paid

        // Keep others from charging again
        synchronized(pending) {
            pending.add(order)
        }
    } finally {
        try {
            gateway.close()
        } catch (e: IOException) {
            // The connection is gone anyway
            log(e)
            metrics.count("close")
        }
    }
}

fun listen(queue: Queue) {
    queue.subscribe({ message ->
        handle(message)
    }, { failure ->
        // Broken messages are kept for inspection
        if (failure.isPermanent) {
            queue.park(failure.message)
        }
    }, {
        // @step: Reconnect
        // The server closes idle connections
        queue.reconnect()
        queue.resume()
        // @end
    }, { rest ->
        rest.forEach { message ->
            // Too late to handle it
            queue.park(message)
        }
    }, {
        // Runs before the queue is closed
        /** Counts what was left. */
        class Counter {
            var count = 0
        }
        report(Counter())
    }, {
        // noinspection LoopToCallChain
        while (queue.isOpen) {
            queue.close()
        }
    })
}
