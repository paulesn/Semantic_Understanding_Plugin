// noinspection RsFunctionNaming
fn undescribed(value: i32) -> i32 {
    value
}

/// Doubles a value
// noinspection RsFunctionNaming
fn doubled(value: i32) -> i32 {
    2 * value
}

/** Halves a value */
// language=text
// noinspection RsFunctionNaming
#[inline]
fn halved(value: i32) -> i32 {
    value / 2
}

// noinspection RsFunctionNaming
#[inline]
fn squared(value: i32) -> i32 {
    value * value
}

/// Sorted by hand
/* noinspection RsStructNaming */
struct Table {
    rows: i32,
}

/* noinspection RsStructNaming */
struct Row {
    cells: i32,
}

// @formatter:off
struct Matrix {
    a: i32,
}
// @formatter:on

// @formatter:off
/// Fills the cells
fn fill(cells: &mut [i32]) {
    cells.fill(1);
}
// @formatter:on

fn statements(values: &mut Vec<i32>) {
    // noinspection RsForLoop
    for i in 0..3 {
        values.push(i);
    }

    // Removes them again
    // noinspection RsForLoop
    for _ in 0..3 {
        values.pop();
    }

    // Adds the last one
    /* noinspection RsForLoop */
    for i in 3..4 {
        values.push(i);
    }

    // ----------------------------
    // noinspection RsLenZero
    if values.len() > 0 {
        values.clear();
    }

    // @step: Check the result
    // noinspection RsLenZero
    if values.len() == 0 {
        return;
    }
    // @end

    apply(values, |value| {
        value.check();
    }, |value| {
        // noinspection RsUnresolvedReference
        value.send();
    });
}
