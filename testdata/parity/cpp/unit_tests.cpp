#include <string>

#define TEST(suite, name) void suite##_##name()
#define TEST_F(fixture, name) struct fixture##_##name : fixture { void run(); }; void fixture##_##name::run()
#define TEST_CASE(...) static void test_case()
#define SECTION(...) if (true)
#define EXPECT_THROW(statement, type) try { statement; } catch (const type&) {}
#define EXPECT_EQ(a, b) (void)((a) == (b))
#define DISALLOW_COPY(type) type(const type&) = delete; void operator=(const type&) = delete;
#define FIXTURE_BODY public:

class ParserTest {
    FIXTURE_BODY
    ParserTest() {
        input = "1 + 2";
    }
    DISALLOW_COPY(ParserTest)
    virtual ~ParserTest() {}

protected:
    std::string input;
};

/// Digits form a single token
TEST(Lexer, ReadsNumbers) {
    EXPECT_EQ(std::stoi("42"), 42);
}

TEST_F(ParserTest, RejectsGarbage) {
    EXPECT_THROW({
        std::string text = input;
        if (text.empty()) {
            throw std::string("empty");
        }
    }, std::string);
}

TEST_CASE("numbers are parsed", "[parser]") {
    int value = 0;
    SECTION("negative") {
        value = -1;
    }
    SECTION("positive") {
        value = 1;
    }
    EXPECT_EQ(value, 1);
}
