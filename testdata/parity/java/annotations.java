package com.example.orders;

import org.springframework.stereotype.Service;

/**
 * Coordinates order placement.
 * Every public method runs in its own transaction.
 *
 * @author Orders Team
 */
@Service
@RequiredArgsConstructor
public class OrderService implements OrderOperations, AutoCloseable {

    private final OrderRepository repository;

    /**
     * Places an order for a customer.
     *
     * @param customer the paying customer
     * @return the persisted order
     */
    @Override
    @Transactional(isolation = Isolation.SERIALIZABLE)
    @PreAuthorize("hasRole('BUYER') and #customer.active")
    public Order place(
            @NotNull Customer customer, // checked by the caller
            List<Item> items
    ) throws OutOfStockException {
        return repository.save(new Order(customer, items));
    }

    @GetMapping(
            path = "/orders/{id}",
            produces = "application/json"
    )
    public @Nullable Order find(@PathVariable Long id) {
        return repository.find(id);
    }

    @Override public void close() {
        /** Not the description of close(). */
        repository.close();
    }

    /**
     * @param order the order to cancel
     */
    @org.springframework.scheduling.annotation.Async
    public void cancel(Order order) {
        repository.delete(order);
    }

    // Only used by the nightly job
    @Scheduled(cron = "0 0 3 * * *")
    void purge() {
        repository.purge();
    }

    /** Overview shown on the dashboard. */
    @Cacheable("stats") public Stats stats() {
        return repository.stats();
    }
}

/** Marks methods whose calls are written to the audit log. */
@Retention(RetentionPolicy.RUNTIME)
@interface Audited {
    String value() default "";
}

@interface Internal {
    boolean strict() default true;
}
