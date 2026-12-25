package com.example.steps;

public class Importer {

    // region Accessors
    public String name() {
        return name; // set once
    }

    // Number of imported rows
    public int count() {
        return count;
    }
    // endregion

    public Result run(Path file) throws IOException {
        // @step(io): Read the source file
        // Lines are decoded as UTF-8.
        List<String> rows = Files.readAllLines(file); // whole file in memory
        // @end

        // @step(validation): Drop unusable rows
        // Blank rows are common in exports.
        if (rows.isEmpty()) {
            return Result.EMPTY;
        }
        // @step: Skip the header
        rows = rows.subList(1, rows.size());
        // @end
        // @end

        // standalone remark
        String url = "http://example.com//import"; // the "real" endpoint
        char slash = '/'; char quote = '"'; // tricky literals
        String marker = "// @step: not a marker";
        /* block comment // with slashes */ send(url);
        send("""
                // not a comment
                // @step: not a step
                select * from "imports" -- done
                // @end
                """.strip()); // but this is one

        // Persist everything in one go
        //noinspection ResultOfMethodCallIgnored
        for (String row : rows) {
            insert(row);
        }
        return new Result(rows.size());
    }
}
