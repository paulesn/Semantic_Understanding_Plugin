#include <fstream>
#include <iostream>
#include <mutex>
#include <shared_mutex>
#include <string>
#include <system_error>

struct TempFileGuard {
    explicit TempFileGuard(std::string path) : path_(std::move(path)) {}
    std::string path_;
};

class Journal {
public:
    void append(const std::string& entry);
    std::string read();

private:
    void flush();
    std::mutex mutex_;
    std::shared_mutex index_mutex_;
    std::string buffer_;
};

void Journal::append(const std::string& entry) {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        buffer_ += entry;
    }
    // Readers may continue while the index is rebuilt
    {
        const std::string path = entry + ".tmp";
        std::scoped_lock both{mutex_, index_mutex_};
        TempFileGuard guard(path);
        flush();
    }
    {
        std::string copy = buffer_;
        std::cout << copy;
    }
    {
        [[maybe_unused]] auto lock = std::unique_lock(mutex_, std::try_to_lock);
        flush();
    }
}

std::string Journal::read() {
    std::string text;
    // A damaged journal is reported but not fatal
    try {
        std::shared_lock reader(index_mutex_);
        std::ifstream input("journal");
        input >> text;
    } catch (const std::ios_base::failure& error) {
        // Reading can be retried later
        std::cerr << error.what();
        return {};
    } catch (std::system_error&) {
        throw;
    } catch (...) {
        std::cerr << "unknown error";
    }

    try {
        flush();
    }
    catch (const std::exception& error) {
        throw std::runtime_error(std::string("flush failed: ") + error.what());
    }
    return text;
}
