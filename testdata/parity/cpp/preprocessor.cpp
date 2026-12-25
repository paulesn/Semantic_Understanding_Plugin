#include <cstdio>
#include <string>

#define LOG(message) \
    do {             \
        std::puts(message); \
        return;      \
    } while (0)

#ifdef __cplusplus
extern "C" {
#endif

int platform_version(void);

#ifdef __cplusplus
}
#endif

// Tracing is compiled out of release builds
#if defined(TRACE_LEVEL) && TRACE_LEVEL > 1  // verbose
static void trace(const std::string& text) {
    std::puts(text.c_str());
}
#elif defined(TRACE_FILE)
static void trace(const std::string&) {}
static const char* trace_file = "trace.log";
#else
// Release builds stay silent
static void trace(const std::string&) {}
#endif

#ifdef _WIN32
int read_config(const wchar_t* path) {
    if (path == nullptr) {
        return -1;
    }
#else
int read_config(const char* path) {
    if (path == nullptr) {
        trace("missing path");
        return -2;
    }
#endif
    for (int attempt = 0; attempt < 3; ++attempt) {
#  if TRACE_LEVEL
        trace("retry");
#  endif
        if (platform_version() > 0) return attempt;
    }
    return 0;
}

#pragma region Public API
int open_config() {
    return read_config(nullptr);
}

#pragma region
int close_config();
int reset_config();
#pragma endregion
#pragma endregion

#if 0
Disabled: this isn't valid {{{ code
#endif

bool is_retryable(int error) {
#ifdef __unix__
    if (error == 11) {
#endif
#ifdef _WIN32
    if (error == 10035) {
#endif
        return true;
    }
    return false;
}
