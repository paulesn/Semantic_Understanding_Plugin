#include <algorithm>
#include <functional>
#include <string>
#include <thread>
#include <vector>

struct Task { int priority; std::string name; std::function<void()> action; };

void schedule(std::vector<Task>& tasks, int limit) {
    // Urgent tasks first
    std::sort(tasks.begin(), tasks.end(), [](const Task& a, const Task& b) {
        return a.priority > b.priority;
    });

    auto is_due = [&, count = 0](const Task& task) mutable -> bool {
        if (++count > limit) {
            return false;
        }
        return task.priority > 0;
    };

    std::thread worker([&tasks] {
        // Runs until the queue is empty
        // or an action fails.
        for (auto& task : tasks) {
            task.action();
        }
    });
    worker.join();

    std::transform(tasks.begin(), tasks.end(), tasks.begin(), []<typename T>(T task) noexcept {
        task.priority = 0;
        return task;
    });

    const int table[] = {1, 2, 3};
    std::vector<std::function<int(int)>> steps = {
        [](int x) { return x + 1; },
        [table](int x) {
            return x * table[0];
        },
    };

    auto run = [](auto on_success, auto on_error) { on_success(); on_error(); };
    run([&] {
        tasks.clear();
    }, [] {
        // Nothing to clean up
        std::abort();
    });

    if (std::any_of(tasks.begin(), tasks.end(), [&](const Task& task) {
            return is_due(task);
        })) {
        tasks.pop_back();
    }
}
