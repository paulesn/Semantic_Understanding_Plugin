package com.example.orders;

import java.util.List;

/**
 * Accepts orders and hands them over to the warehouse.
 *
 * <p>Payment has to be settled before.
 */
@Service
public class OrderService {

    private final OrderRepository repository;

    public OrderService(OrderRepository repository) {
        this.repository = repository;
    }

    /** Stores an order after checking its items. */
    @Transactional
    @PreAuthorize("hasRole('CLERK')")
    public Order place(Customer customer, List<Item> items) throws OrderException {
        // @step(validation): Refuse empty orders
        if (items.isEmpty()) {
            throw new OrderException("No items");
        }
        // @end
        try {
            return repository.save(new Order(customer, items));
        } catch (DataAccessException e) {
            throw new OrderException(e);
        }
    }

    @Override
    @Deprecated
    public List<String> open() {
        return repository.findAll().stream()
            .filter(order -> !order.isShipped())
            .map(Order::number)
            .toList();
    }
}
