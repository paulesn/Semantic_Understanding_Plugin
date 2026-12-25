/// Parses a duration such as `5s`.
// TODO(ops): accept minutes
#[must_use]
/// Returns zero for empty input.
pub fn parse(input: &str) -> Duration {
    Duration::from_secs(input.trim_end_matches('s').parse().unwrap_or(0))
}

/** Docs may also be a one-line block. */
#[doc(alias = "zero")]
#[doc = "Attribute docs are not read."]
const fn none() -> Duration {
    Duration::ZERO
}

/// Documented one-liners are cards.
pub fn limit() -> u32 { 7 }

#[inline]
pub fn undocumented_limit() -> u32 { 7 }

// Plain comments work too
// and may sit above attributes.
#[inline]
#[must_use]
fn backoff(attempt: u32) -> u32 {
    attempt * limit()
}

// Outranked by the docs below
/// Doubles the backoff.
fn double(attempt: u32) -> u32 {
    backoff(attempt) * 2
}

/* Block comments are not descriptions */
fn halve(attempt: u32) -> u32 {
    backoff(attempt) / 2
}

// Detached by a blank line

fn run(input: &str) -> u32 {
    // @step: Normalize the input
    // Lowercase only, digits are kept.
    let text = match input {
        "" => "0",
        other => other,
    };
    // @end
    // Statements keep their attribute
    #[allow(clippy::needless_return)]
    if text == "0" {
        return 0;
    }
    // Skips the attribute of the statement
    #[allow(unused_variables)]
    let size = match text.len() {
        0 => 1,
        size => size,
    };
    /// Unusual but legal
    match size {
        _ => limit(),
    }
}

#[derive(Debug, Clone)]
// Kept in sync with the server
#[non_exhaustive]
/// Limits announced by the server.
///
/// Missing values mean "unlimited".
pub struct Limits {
    pub burst: u32, // requests
}
