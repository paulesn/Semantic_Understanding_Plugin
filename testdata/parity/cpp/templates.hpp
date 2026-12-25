#pragma once

#include <concepts>
#include <functional>
#include <type_traits>
#include <utility>
#include <variant>

namespace algo {

/// A type whose values can be ordered and swapped
template <typename T>
concept Sortable = std::swappable<T> && requires(T a, T b) {
    { a < b } -> std::convertible_to<bool>;
};

template <typename T, typename Compare = std::less<>>
    requires Sortable<T>
constexpr void insertion_sort(T* first, T* last, Compare compare = {}) {
    for (T* it = first; it != last; ++it) {
        for (T* hole = it; hole != first && compare(*hole, *(hole - 1)); --hole)
            std::swap(*hole, *(hole - 1));
    }
}

template <
    typename Iterator,
    typename Value = typename std::iterator_traits<Iterator>::value_type,
    std::enable_if_t<std::is_arithmetic_v<Value>, int> = 0
>
Value sum(Iterator first, Iterator last) {
    Value total{};
    while (first != last) total += *first++;
    return total;
}

template <class T, std::size_t N>
class RingBuffer {
public:
    template <typename... Args>
    T& emplace(Args&&... args) requires std::constructible_from<T, Args...> {
        head_ = (head_ + 1) % N;
        return items_[head_] = T(std::forward<Args>(args)...);
    }

    [[nodiscard]] const T& back() const;

private:
    T items_[N];
    std::size_t head_ = 0;
};

template <class T, std::size_t N>
const T& RingBuffer<T, N>::back() const {
    return items_[head_];
}

template <>
class RingBuffer<bool, 0> {
    unsigned bits_ : 3;
};

template <typename T>
using Callback = std::function<void(
    const T& value,
    bool is_last
)>;

template <typename... Handlers>
struct Overloaded : Handlers... {
    using Handlers::operator()...;
};

template <typename T>
auto to_unsigned(T value) requires requires(T x) { x + 1; } {
    if constexpr (std::is_signed_v<T>) {
        return static_cast<std::make_unsigned_t<T>>(value);
    } else {
        return value;
    }
}

}  // namespace algo
