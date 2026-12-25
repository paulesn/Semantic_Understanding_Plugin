/// Low-level bindings to the radio driver.
#[allow(non_camel_case_types)]
pub mod ffi {
    //! Generated once, then edited by hand.

    // Provided by libradio
    #[link(name = "radio")]
    unsafe extern "C" {
        pub fn radio_open(channel: u8) -> i32;
        pub fn radio_close(handle: i32);
    }
}

/// Builds a map literal.
#[macro_export]
macro_rules! hash_map {
    ($($key:expr => $value:expr),* $(,)?) => {{
        let mut map = ::std::collections::HashMap::new();
        $(map.insert($key, $value);)*
        map
    }};
}

// Opens a channel and keeps it for the lifetime of the process.
// Safe to call twice.
#[cold]
pub fn open(
    channel: u8, // 0 to 13
    retries: usize,
    timeout: Duration,
    on_event: impl Fn(Event) + 'static,
    flags: Flags,
) -> Result<Handle, RadioError> {
    todo!("wire up {channel}")
}

////////////////////////////////
fn below_a_ruler() {
    drop(());
}

mod empty;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    #[should_panic(expected = "wire up")]
    fn open_is_not_finished() {
        let _ = open(1, 0, Duration::ZERO, |_| {}, Flags::empty());
    }

    #[tokio::test]
    async fn r#async() {
        assert!(ready().await);
    }
}
