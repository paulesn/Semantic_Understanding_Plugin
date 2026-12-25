// ------------------------------------------------
// Loads a file and
// parses it.
// ------------------------------------------------
export async function load(path: string) {
    try {
        return parse(await read(path));
    } catch (error) {
        // --------------------
        // Falls back to an empty file
        // eslint-disable-next-line no-console
        // --------------------
        console.warn(error);
    } finally {
        // ====================
        close(path);
    }
}

// ================================================
function undocumented(rows: Row[]) {
    apply(rows, (row) => {
        check(row);
    }, (row) => {
        // ----
        // Sends the row
        // ----
        send(row);
    }, (row) => {
        // ----
        // @step: Archive
        archive(row);
        // @end
    });
}

/*************************************************
 * Counts the rows.
 * -----------------------------------------------
 * | kind  | counted |
 * |-------|---------|
 * | empty | no      |
 *
 * @returns the number of rows
 *************************************************/
function count(rows: Row[]): number {
    return rows.filter((row) => !row.isEmpty).length;
}

/***********************************************/
function ruled() {
    run();
}
