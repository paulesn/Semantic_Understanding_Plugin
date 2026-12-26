use std::fs;
use std::io;

/// Keeps orders.
#[derive(Debug, Clone)]
pub struct Store {
    orders: Vec<Order>,
    path: String,
}

impl Store {
    /// Must hold the lock.
    #[inline]
    pub fn add(&mut self, order: Order) {
        self.orders.push(order);
        self.save();
    }

    pub fn save(&self) -> io::Result<()> {
        // Oldest first
        for order in self.orders.iter().rev() {
            fs::write(&self.path, order.id())?;
            log(order);
        }
        Ok(())
    }

    fn state(&self) -> State {
        match self.orders.len() {
            0 => State::Empty,
            1..=9 => {
                count("few");
                log("few");
                State::Few
            }
            _ => State::Many,
        }
    }
}

impl Drop for Store {
    fn drop(&mut self) {
        let _ = self.save();
    }
}

const QUERY: &str = "
    select *
    from orders
";

static LEVELS: &[Level] = &[
    Level {
        name: "low",
    },
    Level {
        name: "high",
    },
    Level {
        name: "max",
    },
];

fn main() {
    retry(|attempt| {
        connect(attempt);
        login(attempt);
        query(QUERY);
        close(attempt);
    }, |timeout| {
        warn(timeout);
        wait(timeout);
        count("timeout");
        reset();
    });
}
