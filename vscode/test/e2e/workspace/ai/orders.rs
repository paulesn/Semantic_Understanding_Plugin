use std::collections::HashMap;

pub fn totals(orders: &[Order]) -> HashMap<u64, u64> {
    let mut totals = HashMap::new();
    for order in orders {
        if order.is_cancelled() {
            continue;
        }
        *totals.entry(order.customer).or_insert(0) += order.price;
    }
    totals
}

/// Tells whether an order can be shipped.
pub fn is_ready(order: &Order) -> bool {
    order.is_paid() && !order.items.is_empty()
}

pub fn largest(orders: &[Order]) -> Option<&Order> {
    let paid = orders.iter().filter(|order| order.is_paid());
    paid.max_by_key(|order| order.price)
}
