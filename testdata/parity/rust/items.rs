//! Storage primitives for the sensor gateway.
use std::fmt;

/// Shorthand for results in this module.
pub type Result<T> = std::result::Result<T, StoreError>;

type Listener =
    Box<dyn Fn(&Reading) -> bool + Send + Sync>;

/// A single measurement.
///
/// Values are stored in SI units.
#[derive(Debug, Clone)]
#[cfg_attr(
    feature = "serde",
    derive(serde::Serialize),
)]
pub struct Reading {
    pub sensor: u32,
    pub value: f64,
}

pub struct Marker;

#[repr(transparent)]
pub struct Celsius(pub f64);

struct Span(
    usize,
    usize,
);

#[repr(C)]
pub union RawValue {
    int: u32,
    float: f32,
}

/**
 * Everything that can go wrong.
 * Callers usually retry on `Busy`.
 */
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StoreError {
    Busy,
    Missing { sensor: u32 },
}

/// Persists readings.
pub trait Store: Send + Sync {
    type Key;

    fn put(&mut self, reading: Reading) -> Result<Self::Key>;

    /// Stores several readings in order.
    fn put_all(&mut self, readings: Vec<Reading>) -> Result<()> {
        readings.into_iter().try_for_each(|r| self.put(r).map(drop))
    }
}

impl fmt::Display for StoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{self:?}")
    }
}

impl<K, V> Cache<K, V>
where
    K: Eq + std::hash::Hash, // needed by the map
    V: Clone,
{
    #[inline]
    pub fn get(&self, key: &K) -> Option<V> { self.map.get(key).cloned() }
}
