#pragma once

#include <string>
#include <vector>

namespace text {

/// Splits text into words
/// at any kind of whitespace.
/// @param input Text to split
/// @return Words in their original order
std::vector<std::string> split(const std::string& input);

class Cursor {
public:
    /** Creates a cursor at the beginning of the text. */
    explicit Cursor(std::string text);

    /** Moves forward by a number of characters. */
    void advance(int count);
    /** Moves behind the next occurrence of a word. */
    void advance(const std::string& word);
    void advance(int count, bool wrap);

    int line() const; ///< Current line, counted from 1
    bool operator==(const Cursor& other) const;

private:
    // Counts line breaks up to the position
    void update_line();
    std::string text_;
    int position_ = 0;
};

/// Never matches the static function of the same name
int helper(int value);

}  // namespace text
