#include "gateway.h"

#ifdef USE_SOCKETS
// Opens a socket
int connect(const Address& address) {
    return open_socket(address);
}
#elif defined(USE_PIPES)
// Pipes only work on the same machine
int connect(const Address& address) {
    return open_pipe(address.name);
}
#elif defined(USE_FILES)
// For tests only

int connect(const Address& address) {
    return open_file(address.name);
}
#else
/// Always fails.
EXPORT_API
int connect(const Address& address) {
    return -1;
}
#endif

#ifndef HAS_RETRY
int retry(int times) {
    return times;
}
#else
EXPORT_API
int retry(int times) {
    return ::retry(times);
}
#endif

void charge(Order& order) {
    try {
        gateway.charge(order);
    } catch (const Declined& error) {
        // Ask for another card

        if (order.online) {
            notify_customer(order);
        }
    } catch (const Timeout& error) {
        // Repeating the request is safe
        // because the gateway knows its number
        if (order.number != 0) {
            retry_later(order);
        }
    } catch (const NetworkError& error) {
        if (error.transient()) {
            retry_later(order);
        }
    } catch (const std::exception& error) {
        // Nobody knows whether the customer has paid

        // Keep others from charging again
        for (auto& other : pending) {
            other.cancel(order);
        }
    } catch (...) {
        try {
            gateway.close();
        } catch (const NetworkError& error) {
            // The connection is gone anyway
            log(error);
            metrics.count("close");
        }
    }
}

void listen(Queue& queue) {
    queue.subscribe([&](Message& message) {
        handle(message);
    }, [&](Failure& failure) {
        // Broken messages are kept for inspection
        // @note They are never deleted
        if (failure.permanent()) {
            queue.park(failure.message());
        }
    }, [&] {
        // @step: Reconnect
        // The server closes idle connections
        queue.reconnect();
        queue.resume();
        // @end
    }, [&](Messages& rest) {
        rest.for_each([&](Message& message) {
            // Too late to handle it
            queue.park(message);
        });
    }, [&] {
        // NOLINTNEXTLINE(bugprone-unused-return-value)
        queue.close();
        queue.join();
    });
}
