// ------------------------------------------------
// Loads a file and
// parses it.
// ------------------------------------------------
File load(const Path& path) {
    try {
        return parse(read(path));
    } catch (const Error& error) {
        // --------------------
        // Falls back to an empty file
        // NOLINTNEXTLINE
        // --------------------
        log(error);
    } catch (...) {
        // ====================
        throw;
    }
}

// ================================================
void undocumented(std::span<Row> rows) {
    apply(rows, [](Row& row) {
        row.check();
    }, [](Row& row) {
        // ----
        // Sends the row
        // ----
        row.send();
    });
#ifdef ARCHIVE
    // ----
    // Keeps a copy
    archive(rows);
#else
    // ----
    // Forgets the rows
    // ----
    drop(rows);
#endif
}

/*************************************************
 * Counts the rows.
 * -----------------------------------------------
 *
 * @return the number of rows
 *************************************************/
int count(std::span<const Row> rows) {
    return rows.size();
}

/***********************************************/
void ruled() {
    run();
}
