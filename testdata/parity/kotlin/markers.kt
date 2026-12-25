package sample.markers

// region Parsing

/** Parses a raw order line. */
fun parse(line: String): Order {
    // @step(validation): Reject malformed input
    // Every line has exactly three fields.
    // Fields may be blank.
    val fields = line.split(";") // semicolon separated
    if (fields.size != 3) {
        throw IllegalArgumentException("Expected 3 fields: $line")
    }
    // @end

    // @step: Build the order
    val order = Order(fields[0]).apply {
        // @step(transform): Normalise names
        customer = fields[1].trim()
        note = fields[2].ifBlank { "n/a" }
        // @end
        save()
    }
    // @end
    return order
}

// endregion

val link = "https://example.com//path" // the double slash is part of the URL
val slash = '/' // a character literal
/* block */ val inline = 1 // after a block comment
