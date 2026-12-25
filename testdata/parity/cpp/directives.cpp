#include <vector>

// NOLINTNEXTLINE(misc-definitions-in-headers)
int undescribed(int value) {
    return value;
}

/// Doubles a value
// NOLINTNEXTLINE(misc-definitions-in-headers)
int doubled(int value) {
    return 2 * value;
}

/**
 * Halves a value
 */
// cppcheck-suppress unusedFunction
// NOLINTNEXTLINE(misc-definitions-in-headers)
int halved(int value) {
    return value / 2;
}

/// @param value Value to negate
// NOLINTNEXTLINE(misc-definitions-in-headers)
int negated(int value) {
    return -value;
}

// NOLINTNEXTLINE(misc-definitions-in-headers)
/// @param value Value to square
int squared(int value) {
    return value * value;
}

// Sorted by hand
/* cppcheck-suppress unusedStructMember */
struct Table {
    int rows;
};

/* cppcheck-suppress unusedStructMember */
struct Row {
    int cells;
};

// clang-format off
struct Matrix {
    int a, b;
};
// clang-format on

// NOLINTBEGIN(readability-magic-numbers)
// Fills the cells
void fill(std::vector<int>& cells) {
    cells.assign(100, 1);
}
// NOLINTEND(readability-magic-numbers)

// clang-format off
/// @param cells Cells to empty
void empty(std::vector<int>& cells) {
    cells.clear();
}
// clang-format on

void statements(std::vector<int>& values) {
    // NOLINTNEXTLINE(modernize-loop-convert)
    for (int i = 0; i < 3; i++) {
        values.push_back(i);
    }

    // Removes them again
    // NOLINTNEXTLINE(modernize-loop-convert)
    for (int i = 0; i < 3; i++) {
        values.pop_back();
    }

    // ----------------------------
    // NOLINTNEXTLINE(readability-magic-numbers)
    if (values.capacity() > 100) {
        values.shrink_to_fit();
    }

    // @step: Check the result
    // NOLINTNEXTLINE(readability-container-size-empty)
    if (values.size() == 0) {
        return;
    }
    // @end

    switch (values.size()) {
        case 1:
            values.clear();
            // fall through
        // NOLINTNEXTLINE(bugprone-branch-clone)
        case 2:
            values.clear();
            break;
    }

    try {
        values.clear();
    } catch (...) {
        // NOLINTNEXTLINE(bugprone-empty-catch)
        values.push_back(1);
    }
}
