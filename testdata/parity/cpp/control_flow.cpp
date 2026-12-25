#include <map>
#include <optional>
#include <string>
#include <vector>

enum class Op { Push, Pop, Add, Jump, Halt };
struct Frame { Op op; int operand; };
std::optional<int> next_token();
void log_frame(const Frame& frame);

int run(const std::vector<Frame>& program, std::map<std::string, int>& labels) {
    // Empty programs terminate immediately
    // instead of reporting an error.
    if (program.empty()) {
        return 0;
    } else if (auto it = labels.find("main"); it != labels.end()) {
        labels.erase(it);
    } else {
        labels["main"] = 0;
    }

    std::vector<int> stack;
    for (std::size_t pc = 0; pc < program.size(); ++pc) {
        const Frame& frame = program[pc];
        switch (frame.op) {
            // Both only touch the top of the stack
            case Op::Push:
            case Op::Pop:
                if (frame.op == Op::Push) stack.push_back(frame.operand);
                else stack.pop_back();
                break;
            case Op::Add: {
                int right = stack.back();
                stack.pop_back();
                stack.back() += right;
                [[fallthrough]];
            }
            case Op::Jump:
                pc = frame.operand > 0 ? frame.operand : pc;
                // fall through
            case Op::Halt:
                if (stack.size() > 100)
                    break;
                return stack.empty() ? 0 : stack.back();
            default: break;
        }
    }

    for (const auto& [name, address] :
         labels) {
        if (address < 0) continue;
        while (auto token = next_token()) {
            if (*token == address && !name.empty() && name != "main") [[unlikely]] {
                goto done;
            }
            if (*token > 0) break;
        }
    }

    do {
        stack.pop_back();
    } while (!stack.empty());

    if (stack.empty())
        for (const Frame& frame : program)
            log_frame(frame);
done:
    return -1;
}

const char* describe(int code) {
    switch (code) {
        case 1:
        case 2:
        case 3 ... 9:
            return "small";
        case -1: default:
            return code < 0
                ? "negative" : "large";
    }
}

template <int N>
int unroll() {
    if constexpr (N > 1) {
        return unroll<N - 1>();
    }
    if (N < 0) { return 0; }
    return N;
}
