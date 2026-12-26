/*
 * Copyright Example
 *
 * All rights reserved.
 *
 * No warranty.
 */
package shop;

import java.util.ArrayList;
import java.util.List;

/** Keeps orders. */
@Service
class Store {
    private final List<Order> orders = new ArrayList<>();

    /** Adds an order. */
    @Transactional
    void add(Order order) {
        validate(order);
        orders.add(order);
    }

    @DeleteMapping("/remove")
    int remove(String id) {
        int count = 0;
        // Several orders may share an id
        for (Order order : List.copyOf(orders)) {
            if (order.id().equals(id)) {
                orders.remove(order);
                count++;
            }
        }
        try {
            flush();
            backup();
        } catch (IOException e) {
            log(e);
            retry(1);
            retry(2);
            retry(3);
            throw new IllegalStateException(e);
        }
        return count;
    }

    String query() {
        return """
            select *
            from orders
            """;
    }

    @Override
    public String toString() { return "Store"; }

    private int revision = 1;

    void validate(Order order) {
        if (order == null) {
            throw new IllegalArgumentException();
        }
    }
}
