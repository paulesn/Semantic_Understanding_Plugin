use std::collections::HashMap;

/// Orders waiting for payment, by customer.
#[derive(Debug, Default)]
pub struct Backlog {
    orders: HashMap<u64, Vec<Order>>,
    total: u64,
}

impl Backlog {
    /// Adds an order to the backlog of its customer.
    /// Orders without items are rejected because they could never be shipped.
    #[must_use]
    pub fn add(&mut self, order: Order) -> Result<usize, OrderError> {
        // @step(validation): Reject empty orders
        // They would block the queue forever.
        if order.items.is_empty() {
            return Err(OrderError::Empty);
        }
        // @end

        // @step(io): Append the order
        let queue = self.orders.entry(order.customer).or_default();
        queue.push(order);
        // @end
        Ok(queue.len())
    }

    #[inline]
    #[allow(dead_code)]
    #[cfg(test)]
    pub fn total(&self) -> u64 {
        for order in self.orders.values().flatten() {
            if order.is_paid() {
                continue;
            }
        }
        self.total
    }
}

/// Exports all orders placed between two dates as a compressed archive and returns the location of the created file.
#[tracing::instrument]
#[deprecated]
pub async fn export_orders_between(start: Date, end: Date, target: &Path, format: ExportFormat) -> io::Result<PathBuf> {
    let rows = load(start, end).await?;
    target.write(format.encode(rows)).await
}

fn is_ready(order: &Order) -> bool {
    order.is_paid() && !order.items.is_empty()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    #[should_panic]
    fn rejects_empty_orders() {
        Backlog::default().add(Order::default()).unwrap();
    }
}
