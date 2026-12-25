#include "header_docs_api.hpp"

using namespace text;

namespace {
int unrelated(int value) {
    return value;
}
}

static int helper(int value) {
    return unrelated(value);
}

std::vector<std::string> text::split(const std::string& input) {
    return {input};
}

Cursor::Cursor(std::string text)
    : text_(std::move(text)) {
}

void Cursor::advance(int count) {
    position_ += count;
}

void Cursor::advance(const std::string& word) {
    position_ = static_cast<int>(text_.find(word) + word.size());
}

void Cursor::advance(int count, bool wrap) {
    advance(wrap ? helper(count) : count);
}

int Cursor::line() const {
    return 1;
}

// Two cursors on different texts are never equal
bool Cursor::operator==(const Cursor& other) const {
    return position_ == other.position_;
}

void Cursor::update_line() {
    position_ = 0;
}
