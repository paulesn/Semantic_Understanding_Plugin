/* Copyright (c) 2024 Example Corp. */
#ifndef EXAMPLE_TYPES_HPP
#define EXAMPLE_TYPES_HPP

#include <cstdint>
#include <string>

#define EXAMPLE_API __attribute__((visibility("default")))
#define EXAMPLE_OBJECT friend class ObjectInspector;

namespace example::model {

namespace {
constexpr int kLimit = 1'000;
}

// Colors supported by every terminal
enum class Color : std::uint8_t {
    Red,    ///< The default
    Green,
    Blue = 0b100,
};

enum { kSmall = 1,
       kLarge = 2 };

/**
 * A value that is either a number or text.
 *
 * The active member is tracked by the owner.
 */
union Payload {
    double number;
    const char* text;
};

typedef struct {
    int width;
    int height;
} Size;

class ObjectInspector;
template <typename T> class Observable {};

class EXAMPLE_API [[nodiscard]] Widget final
    : public virtual Observable<Widget>,
      private Size {
    EXAMPLE_OBJECT

public:
    explicit Widget(Color color)
        : color_{color} {
        width = kLimit;
    }

    Color color() const { return color_; }
    struct Style;

private:
    Color color_ : 4;
};

struct Widget::Style {
    std::string font;
};

struct alignas(16) Matrix {
    float cells[4][4];
};

inline Size make_size(int width, int height) { return {width, height}; }

enum Color* find_color(const char* name) {
    static Color color{};
    return name ? &color : nullptr;
}

}  // namespace example::model

#endif  // EXAMPLE_TYPES_HPP
