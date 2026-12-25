package sample.flow

/* A block comment is not a description. */
fun classify(value: Any?, retries: Int): String {
    // Reject missing values early.
    if (value == null) {
        return "none"
    } else if (value is Collection<*> && value.isEmpty()) {
        return "empty"
    } else {
        println("classifying")
    }

    val label = when (val text = value.toString().trim()) {
        "" -> "blank"
        // Booleans are spelled out.
        "true", "false" -> {
            println(text)
            "boolean"
        }
        else -> if (text.length > 80) {
            text.take(80)
        } else {
            text
        }
    }

    val shape = when (value) {
        is Circle if value.radius > 0 -> {
            "circle"
        }
        else -> "unknown"
    }

    when {
        retries > 3 -> throw IllegalStateException("Too many retries: $retries")
        retries < 0 -> TODO("negative retries")
    }

    return label + shape
}

fun search(grid: Array<IntArray>, needle: Int): Pair<Int, Int>? {
    outer@ for ((row, cells) in grid.withIndex()) {
        for (column in cells.indices) {
            if (cells[column] < 0) continue@outer
            if (cells[column] == 0) break
            if (cells[column] == needle) return row to column
        }
    }

    var index = 0
    while (index < grid.size) {
        val first = grid[index].firstOrNull() ?: break
        index += first
    }

    do {
        index--
    } while (index > 0)

    listOf(1, 2).forEach {
        val cell = grid.getOrNull(it) ?: return@forEach
        println(cell)
    }
    return null
}

fun read(path: String): String? {
    try {
        return File(path).readText()
    } catch (e: FileNotFoundException) {
        // A missing file is not an error.
        println("Missing: ${e.message}")
    } catch (e: IOException) {
        throw UncheckedIOException(
            "Unreadable", // rethrown with context
            e,
        )
    } finally {
        println("return is only a word in this string")
    }

    try {
        cleanUp()
    } finally {
        println("cleaned")
    }
    return null
}
