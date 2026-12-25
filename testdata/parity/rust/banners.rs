// ------------------------------------------------
// Parsing
// Accepts any line ending.
// ------------------------------------------------
fn parse(input: &str) -> Vec<Row> {
    input.lines().map(Row::new).collect()
}

// ================================================
fn undocumented(rows: &[Row]) {
    // -----
    for row in rows {
        row.check();
    }

    // -----
    // Sends every row
    // -----
    for row in rows {
        row.send();
    }
}

/// ----------
/// Totals
///
/// | unit | factor |
/// |------|--------|
/// | kg   | 1000   |
/// ----------
#[derive(Debug, Clone)]
struct Totals {
    grams: u32,
}

/// ----------
#[derive(Debug)]
struct Ruled {
    grams: u32,
}

// Written without a linter in mind
// noqa
#[inline]
fn directive(rows: &[Row]) -> usize {
    rows.len()
}

// @formatter:off
fn only_directive(rows: &[Row]) -> usize {
    rows.len()
}

fn inside(rows: &[Row]) {
    apply(rows, |row| {
        row.check();
    }, |row| {
        // ----
        // Falls back to sending
        // noqa
        // the row again
        // ----
        row.send();
    });
}
