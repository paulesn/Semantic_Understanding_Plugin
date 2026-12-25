class Directives {

    //noinspection unused
    int undescribed(int value) {
        return value;
    }

    /** Doubles a value */
    //noinspection unused
    int doubled(int value) {
        return 2 * value;
    }

    /**
     * Halves a value
     */
    // CHECKSTYLE IGNORE MagicNumber FOR NEXT 3 LINES
    //noinspection unused
    @Deprecated
    int halved(int value) {
        return value / 2;
    }

    /**
     * @param value Value to negate
     */
    //noinspection unused
    int negated(int value) {
        return -value;
    }

    // noinspection unused
    @Deprecated
    int squared(int value) {
        return value * value;
    }

    // Sorted by hand
    /* noinspection unused */
    static class Table {
        int rows;
    }

    /* noinspection unused */
    static class Row {
        int cells;
    }

    // @formatter:off
    static class Matrix {
        int a, b;
    }
    // @formatter:on

    // @formatter:off
    // Fills the cells
    void fill(int[] cells) {
        java.util.Arrays.fill(cells, 1);
    }
    // @formatter:on

    void statements(java.util.List<Integer> values) {
        //noinspection ForLoopReplaceableByForEach
        for (int i = 0; i < 3; i++) {
            values.add(i);
        }

        // Removes them again
        //noinspection ForLoopReplaceableByForEach
        for (int i = 0; i < 3; i++) {
            values.remove(0);
        }

        // ----------------------------
        //noinspection SizeReplaceableByIsEmpty
        if (values.size() > 0) {
            values.clear();
        }

        // @step: Check the result
        //noinspection SizeReplaceableByIsEmpty
        if (values.size() == 0) {
            return;
        }
        // @end

        switch (values.size()) {
            case 1:
                values.clear();
                // fall through
            //noinspection DuplicateBranchesInSwitch
            case 2:
                values.clear();
                break;
        }

        try {
            values.clear();
        } catch (IllegalStateException e) {
            //noinspection ThrowablePrintedToSystemOut
            System.out.println(e);
        }
    }
}
