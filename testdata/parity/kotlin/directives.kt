package sample

// noinspection unused
fun undescribed(value: Int): Int {
    return value
}

/** Doubles a value */
// noinspection unused
fun doubled(value: Int): Int {
    return 2 * value
}

/**
 * Halves a value
 */
// language=text
// noinspection unused
@Deprecated("Divide")
fun halved(value: Int): Int {
    return value / 2
}

/**
 * @param value Value to negate
 */
// noinspection unused
fun negated(value: Int): Int {
    return -value
}

// noinspection unused
@Deprecated("Multiply")
fun squared(value: Int): Int {
    return value * value
}

// Sorted by hand
/* noinspection unused */
class Table {
    val rows = 0
}

/* noinspection unused */
class Row {
    val cells = 0
}

// @formatter:off
class Matrix {
    val a = 0
}
// @formatter:on

// @formatter:off
// Fills the cells
fun fill(cells: IntArray) {
    cells.fill(1)
}
// @formatter:on

fun statements(values: MutableList<Int>) {
    // noinspection LoopToCallChain
    for (i in 0..2) {
        values.add(i)
    }

    // Removes them again
    // noinspection LoopToCallChain
    for (i in 0..2) {
        values.removeAt(0)
    }

    // ----------------------------
    // noinspection SizeZeroCheck
    if (values.size > 0) {
        values.clear()
    }

    // @step: Check the result
    // noinspection SizeZeroCheck
    if (values.size == 0) {
        return
    }
    // @end

    try {
        values.clear()
    } catch (e: IllegalStateException) {
        // noinspection ReplacePrintStackTrace
        println(e)
    }
}
