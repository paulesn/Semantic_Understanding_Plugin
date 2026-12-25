#include <coroutine>
#include <optional>
#include <stdexcept>
#include <string>

#define RETURN_IF_ERROR(expr) do { if (int status = (expr)) return status; } while (0)
#define ASSIGN_OR_RETURN(lhs, expr) lhs = (expr); if (lhs < 0) return lhs
#define BAIL_OUT(reason) return static_cast<int>(sizeof(reason))
#define ARROW_RETURN_NOT_OK RETURN_IF_ERROR
#define ATTRIBUTE_NO_RETURN(x)
#define FOR_EACH(item, list) for (auto& item : list)

struct Stream {
    struct promise_type {
        Stream get_return_object() { return {}; }
        std::suspend_never initial_suspend() noexcept { return {}; }
        std::suspend_always final_suspend() noexcept { return {}; }
        std::suspend_always yield_value(int) { return {}; }
        void return_void() {}
        void unhandled_exception() { throw; }
    };
};
std::suspend_always read_chunk(int size = 0);
int load(const std::string& path) throw();
int check(int value) noexcept(false);

Stream produce(int count) {
    co_await read_chunk();
    for (int i = 0; i < count; ++i) {
        if (i == 3) co_return;
        co_yield i * 2;
    }
}

int process(std::string (&paths)[4]) {
    int size;
    RETURN_IF_ERROR(load("return; throw"));
    ASSIGN_OR_RETURN(size, load(paths[0]));
    ARROW_RETURN_NOT_OK(
        check(size));
    ATTRIBUTE_NO_RETURN(size);
    FOR_EACH(path, paths) {
        if (path.empty()) break;
        switch (path.size()) {
            case 1: break;
            case 2:
                for (;;) { break; }
                continue;
        }
    }
    auto validate = [](int value) {
        return value > 0 ? value : throw std::out_of_range("value");
    };
    if (validate(size) > 100) goto failed;  // return early
    /* throw nothing; return nothing; */
    if (size == 7) BAIL_OUT("seven");
    return size
        + 1;
failed:
    throw std::runtime_error(
        "processing failed for " + paths[0]);
}
