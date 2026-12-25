// Licensed under the MIT license.
//! Block comments may contain others.
pub type Lines<'a> =
    std::str::Lines<'a>;

/** Counts the words.
 *
 * Skips /* this */
 * and `/* that */`.
 */
fn count(text: &str) -> usize {
    /* The old version:
       /* split on blanks */
       if text.is_empty() {
           return 0; // nothing to count
       }
    */
    let words = text.split(' '); // trailing
    words /* all /* of */ them */ .count()
}

/*******************************
 * Not a doc comment in Rust
 *******************************/
fn banner() {
    run();
}

#[inline]
/** Runs /* the
 * body */ once. */
fn nested_docs() {
    run();
}

/** Starts it. */ fn same_line() {
    run();
}

/* fn disabled() {
    /* // @step: Not a step */
    // @end
} */
fn enabled() {
    // @step: Run /* everything
    run();
    // @end
}
