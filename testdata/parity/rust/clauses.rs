fn listen(queue: &Queue) {
    queue.subscribe(|message| {
        handle(message);
    }, |declined| {
        // Ask for another card

        if declined.is_online() {
            notify_customer(declined);
        }
    }, |failure| {
        // Broken messages are kept for inspection
        // and never delivered again
        if failure.is_permanent() {
            queue.park(failure.message());
        }
    }, |timeout| {
        match timeout.reason() {
            Reason::Busy => queue.retry(),
            _ => queue.close(),
        }
    }, |lost| {
        // Nobody knows whether the message was handled

        // Keep others from handling it again
        for other in queue.consumers() {
            other.skip(lost);
        }
    }, || {
        // @step: Reconnect
        // The server closes idle connections
        queue.reconnect();
        queue.resume();
        // @end
    }, |rest| {
        rest.for_each(|message| {
            // Too late to handle it
            queue.park(message);
        });
    }, |header| {
        // The checksum is verified elsewhere
        #[allow(unused_unsafe)]
        let length = unsafe {
            header.length()
        };
        queue.reserve(length);
    }, |body| {
        #[allow(unused_unsafe)]
        let bytes = unsafe {
            body.bytes()
        };
        queue.append(bytes);
    }, || {
        // Runs before the queue is closed
        /// Counts what was left.
        fn count(queue: &Queue) -> usize {
            queue.len()
        }
        report(count(queue));
    });
}
