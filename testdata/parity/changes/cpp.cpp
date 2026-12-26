#include <string>
#include <vector>

namespace shop {

// Keeps orders.
class Store {
public:
    void add(const Order& order) {
        orders_.push_back(order);
        save();
    }

    [[nodiscard]]
    int remove(const std::string& id) {
        int count = 0;
        // Several orders may share an id
        for (auto it = orders_.begin(); it != orders_.end();) {
            if (it->id == id) {
                it = orders_.erase(it);
                ++count;
            } else {
                ++it;
            }
        }
        return count;
    }

private:
    std::vector<Order> orders_;
};

enum {
    kMaxOrders = 100,
    kMaxStores = 20,
};

int check(const Store& store) {
#ifdef DEBUG
    for (int i = 0; i < 3; ++i) {
        verify(store);
        log(store);
        count("check");
        flush();
    }
#endif
    return 0;
}

static const Level levels[] = {
    {
        "low"
    },
    {
        "high"
    },
    {
        "max"
    },
};

const char* query() {
    return R"(
        select *
        from orders
    )";
}

}
