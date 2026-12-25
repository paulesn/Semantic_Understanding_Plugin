use std::collections::HashMap;

/// Totals all open orders.
pub fn total(orders: &[Order]) -> u64 {
    let mut sum = 0;
    // @step(validation): Skip empty orders
    // They are kept for the records only.
    let open: Vec<_> = orders.iter().filter(|order| order.price > 0).collect();
    // @end

    // @step: Add up the prices
    for order in open {
        sum += order.price;
    }
    // @end
    sum
}

pub struct Order {
    pub items: Vec<String>,
    pub price: u64,
}

impl Order {
    pub fn is_free(&self) -> bool {
        self.price == 0
    }

    /// Returns the label printed on the parcel.
    pub fn label(&self) -> String {
        format!("{} items", self.items.len())
    }
}
