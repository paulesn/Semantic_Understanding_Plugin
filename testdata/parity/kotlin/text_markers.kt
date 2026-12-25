package sample.help

val usage = """
    // @step: not a marker, just help text
    import <file> // still text
    // @end
    // region also text
"""

/** Prints the help text. */
fun printHelp(verbose: Boolean) {
    // @step(io): Print the usage
    // @desc: Always goes to standard output.
    println(usage) // the raw string above
    println("""inline // text""") // a comment
    // @end

    val pattern = """
        "quoted" // text
    """.trimIndent()

    if (verbose) {
        println("// @step: $pattern")
        println('"') // a quote character
    }
}
