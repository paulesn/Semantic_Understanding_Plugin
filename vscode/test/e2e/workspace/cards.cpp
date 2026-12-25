#include <mutex>
#include <vector>

/// A queue that can be used by several threads.
template <typename T>
class BlockingQueue {
public:
    /// Adds an element and wakes up one waiting thread.
    void push(T value) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            items_.push_back(std::move(value));
        }
        ready_.notify_one();
    }

    [[nodiscard]] bool empty() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return items_.empty();
    }

private:
    std::vector<T> items_;
};

#ifdef WITH_STATISTICS
static int counter = 0;
static int limit = 100;
#endif

namespace orders {

/**
 * Sums up the prices of all items.
 */
[[nodiscard]] int total(const std::vector<int>& prices) {
    int sum = 0;
    // @step: Add everything
    for (int price : prices) {
        sum += price;
    }
    // @end
    return sum;
}

}  // namespace orders
