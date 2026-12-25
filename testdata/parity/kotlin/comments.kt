package sample.comments

/**
 * Marks a function to be run before each test:
 * ```
 * run(before = { /* prepare */ })
 * ```
 * Applies to /members/* of a class only. */
 *
 * @param name shown /* for example */ in reports
 */
fun before(
    name: String,
) {
    /* The old version:
       /* reset() */
       if (name.isEmpty()) {
           return // nothing to do
       }
    */
    prepare(name /* the /* full */ name */) // trailing
}

/*******************************
 * Loads the settings.
 *******************************/
fun banner() {
    run()
}

/** ---------------------------- */
fun ruled() {
    run()
}

/** Loads the settings. */ fun sameLine() {
    run()
}

fun inside(path: String) {
    try {
        read(path)
    } catch (e: IOException) {
        // --------------------
        // Falls back to the defaults
        // noinspection SwallowedException
        // of the platform
        // --------------------
        defaults()
    } catch (e: TimeoutException) {
        // --------------------
        retry()
    } catch (e: ParseException) {
        // --------------------
        // @step: Report
        report(e)
        // @end
    } finally {
        // ====================
        // Always runs
        // ====================
        close()
    }
}
