package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Covers cases that would make the golden files in `testdata/parity/cpp` hard to read. */
class CppStructureScannerTest {

    private fun blocks(source: String): List<SemanticBlock> {
        val text = source.trimIndent()
        return CppBlockExtractor.extract(CppStructureScanner.scan(text), text.lines())
    }

    private fun labels(source: String): List<String> = blocks(source).map { it.summary }

    private fun exits(source: String): List<String> =
        CppStructureScanner.scan(source.trimIndent()).exits.map { "${it.kind} ${it.label}" }

    // region Functions

    @Test
    fun `finds the name behind macros, attributes, and complex return types`() {
        val functions = blocks(
            """
            EXPORT(void) first(int a) {
            }
            LONG_API bool second(int x) LOCKS_EXCLUDED(mu_) EXCLUDES(other_) {
            }
            __attribute__((noinline)) static decltype(auto) third() noexcept(noexcept(f())) {
            }
            std::function<void(int)> fourth(std::map<int, std::vector<int>> m = {}) {
            }
            ATTRIBUTE(x) static void fifth() {
            }
            double area [[nodiscard]] () {
            }
            """,
        )

        assertEquals(listOf("first", "second", "third", "fourth", "fifth", "area"), functions.map { it.symbolName })
        assertEquals("std::function<void(int)> fourth(std::map<int, std::vector<int>> m = {})", functions[3].header)
        assertEquals("ATTRIBUTE(x) static void fifth()", functions[4].header)
        assertEquals(listOf("[[nodiscard]]"), functions[5].badges)
        assertEquals("double area ()", functions[5].header)
    }

    @Test
    fun `names operators`() {
        val names = blocks(
            """
            struct S {
                T& operator[](int i) {
                }
                bool operator<(const S& s) const {
                }
                auto operator<=>(const S& s) const {
                }
                void operator()() {
                }
                operator std::vector<int>() const {
                }
                void* operator new[](std::size_t size) {
                }
            };
            std::ostream& operator<<(std::ostream& out, const S& s) {
            }
            long operator""_km(unsigned long long value) {
            }
            """,
        ).filter { it.kind == SemanticBlockKind.FUNCTION }.map { it.symbolName }

        assertEquals(
            listOf(
                "operator[]", "operator<", "operator<=>", "operator()", "operator std::vector<int>", "operator new[]",
                "operator<<", "operator\"\"_km",
            ),
            names,
        )
    }

    @Test
    fun `follows member initializers to the body`() {
        val blocks = blocks(
            """
            Foo::Foo(int a) noexcept
                : Base<int>{a}, items_{1, 2},
            #ifdef TRACE
                  trace_(true),
            #endif
                  callback_([this] {
                      run();
                  }), rest_(a)... {
                if (a) {
                }
            }
            """,
        )

        assertEquals(listOf("Foo::Foo(...)", "#ifdef TRACE", "[this] { ... }", "if (a)"), blocks.map { it.summary })
        assertEquals("Foo::Foo(int a) noexcept", blocks[0].header)
        assertEquals(10, blocks[0].endLine)
    }

    @Test
    fun `initializers and calls are not functions`() {
        assertEquals(
            listOf("run(...)"),
            labels(
                """
                int table[] = {
                    1, 2,
                };
                std::vector<int> v{
                    1, 2,
                };
                Foo foo = make(1, Bar{
                    2,
                });
                void run() {
                    Foo x(1), y{
                        2,
                    };
                    config.apply(Options{
                        .size = 1,
                    });
                    return consume(Foo{
                        3,
                    });
                }
                """,
            ),
        )
    }

    @Test
    fun `recognizes test macros by their arguments`() {
        val blocks = blocks(
            """
            BENCHMARK_F(Fixture, Speed)(benchmark::State& state) {
            }
            PYBIND11_MODULE(example, m) {
            }
            SYSCALL_DEFINE3(read, unsigned int, fd, char *, buf)
            {
            }
            """,
        )

        assertEquals(listOf("Speed", "example", "read"), blocks.map { it.symbolName })
        assertEquals("BENCHMARK_F(Fixture, Speed)", blocks[0].summary)
        assertEquals("BENCHMARK_F(Fixture, Speed)(benchmark::State& state)", blocks[0].header)
    }

    @Test
    fun `macros without semicolon do not join the next declaration`() {
        val blocks = blocks(
            """
            BEGIN_NAMESPACE

            DECLARE_LOGGER(net)
            void first() {
            }
            EXPORT_API
            void second() {
            }
            class Window {
                Q_OBJECT
                // Creates the native window
                INVOKABLE
                Window() {
                }
            };
            """,
        )

        assertEquals(
            listOf("void first()", "EXPORT_API void second()", "class Window", "Window()"),
            blocks.map { it.header },
        )
        assertEquals("Creates the native window", blocks[3].summary)
        assertEquals(10, blocks[3].startLine)
    }

    @Test
    fun `functions stay visible while an earlier brace is missing`() {
        assertEquals(
            listOf("if (x)", "second(...)", "Third::Third(...)"),
            labels(
                """
                void first() {
                    if (x) {
                        call();
                    }
                    while (y) {
                void second(const Foo* foo) {
                    call();
                }
                Third::Third() : a_(1) {
                    call();
                }
                """,
            ),
        )
    }

    // endregion

    // region Types

    @Test
    fun `tells type definitions from uses of elaborated types`() {
        assertEquals(
            listOf("struct packet", "fill(...)", "enum class Mode", "union", "class Handle"),
            labels(
                """
                struct packet;
                struct API packet {
                    int size;
                } __attribute__((packed));
                static struct packet *fill(struct packet *p) {
                    struct stat info{};
                }
                enum class Mode : int;
                enum class Mode : int {
                    On, Off
                };
                union {
                    int i;
                };
                typedef struct _Handle Handle, *PHandle;
                class Handle MACRO_FINAL : public Base<decltype(x)> {
                    friend class Other;
                };
                """,
            ),
        )
    }

    @Test
    fun `a missing semicolon after a class does not swallow the next declaration`() {
        assertEquals(
            listOf("struct A", "run(...)"),
            labels(
                """
                struct A {
                    int x;
                }
                void run() {
                    call();
                }
                """,
            ),
        )
    }

    @Test
    fun `summarizes template headers`() {
        val blocks = blocks(
            """
            template <>
            struct hash<Foo> {
            };
            template <class T>
            template <class U>
            void Box<T>::assign(U&& value) {
            }
            template <typename T> requires (sizeof(T) > 4) && std::integral<T> || requires(T t) { t.x; }
            [[nodiscard]] T pick(T a);
            template <typename T>
            requires C<T>
            extern "C" T pick(T a) {
            }
            export template <typename T> void moduleFunction(
                T value) {
            }
            """,
        )

        assertEquals(
            listOf("struct hash<Foo>", "Box<T>::assign(...)", "pick(...)", "moduleFunction(...)"),
            blocks.map { it.summary },
        )
        assertEquals(emptyList<String>(), blocks[0].details)
        assertEquals(listOf("Template: <class T> <class U>"), blocks[1].details)
        assertEquals(listOf("Template: <typename T> requires C<T>"), blocks[2].details)
        assertEquals("extern \"C\" T pick(T a)", blocks[2].header)
    }

    // endregion

    // region Statements

    @Test
    fun `labels statements like their source`() {
        assertEquals(
            listOf(
                "if (a /= 2)", "if !consteval", "if CONSTEXPR (x)", "while (x)", "do ... while (--n > 0)",
                "for co_await (auto x : xs())", "forever", "Q_FOREACH(x, list)", "case 1, 2, default: ...",
                "default, 3: ...",
            ),
            blocks(
                """
                void run() {
                    if (a /* odd */
                        /= 2) return;
                    if !consteval {
                    }
                    if CONSTEXPR (x) {
                    }
                    while (x)
                        --x;
                    do
                        --n;
                    while (--n > 0);
                    for co_await (auto x : xs()) {
                    }
                    forever {
                    }
                    Q_FOREACH(x, list) {
                    }
                    switch (x) {
                        case 1: case 2:
                        default:
                            stop();
                    }
                    switch (y) {
                        default: case 3:
                            stop();
                    }
                }
                """,
            ).map { it.summary }.filterNot { it == "run(...)" || it.startsWith("switch") },
        )
    }

    @Test
    fun `an else branch is part of its if statement`() {
        assertEquals(
            listOf("run(...)" to 0..13, "if (a)" to 1..9, "if (c)" to 6..8, "IF_ENABLED(x)" to 10..12),
            blocks(
                """
                void run() {
                    if (a)
                        one();
                    else if (b) {
                        two();
                    } else {
                        if (c) {
                            three();
                        }
                    }
                    IF_ENABLED(x) {
                    } else {
                    }
                }
                """,
            ).map { it.summary to it.startLine..it.endLine },
        )
    }

    @Test
    fun `only real declarations of guards make a scope a resource`() {
        val scopes = blocks(
            """
            void run() {
                {
                    absl::MutexLock l(&mu_);
                    step();
                }
                {
                    const auto guard = folly::makeGuard([&] { step(); });
                }
                {
                    QMutexLocker locker(&mutex);
                    ScopedTimer timer{"load"};
                }
                {
                    takeLock(mutex);
                }
                {
                    one(); two(); three();
                    std::lock_guard late(mutex);
                }
                {
                    if (x) return;
                    std::lock_guard late(mutex);
                }
                {
                    TraceScope scope;
                }
            }
            """,
        ).drop(1)

        assertEquals(
            listOf(
                "scope: MutexLock(&mu_)", "scope: makeGuard([&] { step(); })", "scope: QMutexLocker(&mutex)", "scope", "scope",
                "scope", "scope: TraceScope",
            ),
            scopes.map { it.summary },
        )
        assertEquals(listOf("Manages: QMutexLocker locker(&mutex); ScopedTimer timer{\"load\"}"), scopes[2].details)
        assertEquals(SemanticBlockKind.CONTROL_FLOW, scopes[3].kind)
    }

    @Test
    fun `finds lambdas but not subscripts, attributes, or bindings`() {
        assertEquals(
            listOf("run(...)", "[a = b[0]](int x) { ... }", "[=]() { ... }", "[](auto x) requires C<decltype(x)> { ... }"),
            labels(
                """
                void run() {
                    items[index](
                        1);
                    auto&& [key, value]{
                        entry};
                    int sizes[]{
                        1};
                    int designated[] = {[0] = {
                        1}};
                    delete[] (
                        items);
                    on([a = b[0]](int x) {
                        call();
                    });
                    return [=]() {
                        call();
                    }();
                    [](auto x) requires C<decltype(x)> {
                        call();
                    }(1);
                }
                """,
            ),
        )
    }

    // endregion

    // region Preprocessor

    @Test
    fun `fragments of conditionals do not derail the rest of the file`() {
        val blocks = blocks(
            """
            void first(int a
            #if A
                , int b) {
            #elif B
                , long b) {
                if (b) {
                    call();
                }
            #else
                ) {
            #endif
                if (a)
            #ifdef C
                    && b
            #endif
                {
                }
            }
            #if 0
            }}}
            #endif
            void second() {
            #ifdef UNIX
                if (error != EAGAIN) {
            #endif
            #ifdef WINDOWS
                if (error != WSAEWOULDBLOCK) {
            #endif
                    call();
                }
            }
            void third() {
            }
            """,
        )

        assertEquals(
            listOf("first(...)", "second(...)", "third(...)"),
            blocks.filter { it.kind == SemanticBlockKind.FUNCTION }.map { it.summary },
        )
        assertEquals("void first(int a, int b)", blocks.first().header)
        assertTrue(blocks.any { it.summary == "if (b)" })
        assertTrue(blocks.any { it.summary == "if (error != EAGAIN)" })
        assertTrue(blocks.none { it.summary == "scope" })
    }

    @Test
    fun `include guards are not blocks`() {
        assertEquals(emptyList<String>(), labels("// Comment\n#pragma once\n#ifndef A_H\n#define A_H\nint x;\n#endif // A_H\n"))
        assertEquals(emptyList<String>(), labels("#if !defined(A_H)\n#define A_H\nint x;\n#endif"))
        assertEquals(listOf("#ifndef A_H"), labels("#ifndef A_H\n#define A_H\nint x;\n#endif\nint y;"))
        assertEquals(listOf("#ifndef A_H"), labels("#ifndef A_H\n#define B_H\nint x;\n#endif"))
    }

    @Test
    fun `comments next to an else section describe the section when they are inside it`() {
        val section = blocks(
            """
            #ifdef A
            int a;
            // End of the first section
            #else
            // Fallback for other systems
            int b;
            #endif
            """,
        ).last()

        assertEquals("Fallback for other systems", section.summary)
        assertEquals(3, section.startLine)
        assertEquals(4..4, section.docLineRange)
        assertEquals(listOf("Alternative to: #ifdef A"), section.details)
    }

    @Test
    fun `a comment describes a clause that contains nothing else`() {
        val source = "void f() {\n    try {\n        g();\n    } catch (A&) {\n        // Nothing to do\n    } catch (...) {\n        h();\n    }\n}"
        assertEquals(listOf("f(...)", "try / catch", "Nothing to do", "catch (...)"), blocks(source).map { it.summary })
    }

    // endregion

    // region Exit points

    @Test
    fun `reports each kind of exit`() {
        assertEquals(
            listOf(
                "RETURN co_return", "AWAIT co_await std::move(task).run<int>(1)", "AWAIT co_await other", "YIELD co_yield 1",
                "THROW throw", "GOTO goto end", "RETURN return a ? b : c", "PROPAGATE BAIL_IF(x)",
            ),
            exits(
                """
                task run() {
                    co_return;
                    f(co_await std::move(task).run<int>(1) + co_await other, 2);
                    co_yield 1;
                    throw;
                    goto end;
                    return a ? b : c;
                    BAIL_IF(x);
                }
                """,
            ),
        )
    }

    @Test
    fun `ignores what only looks like an exit`() {
        assertEquals(
            emptyList<String>(),
            exits(
                """
                RETURN_TYPE(int) f() throw(X);
                extern "C" int (snprintf)(char*, ...) throw ();
                auto g = []() throw() {};
                void h() {
                    char const* s = "return 1; throw 2;"; // return 3;
                    QMetaObject::invokeMethod(x, "f", Q_RETURN_ARG(int, y));
                    returned(x);
                    switch (x) { case 1: { if (y) break; } }
                }
                #define RETURN_IF(x) return x;
                """,
            ),
        )
    }

    @Test
    fun `break leaves the innermost loop or switch`() {
        assertEquals(
            listOf("BREAK break", "BREAK break", "BREAK break", "CONTINUE continue"),
            exits(
                """
                void run() {
                    while (a) if (b) break;
                    switch (a) {
                        case 1: do { break; } while (b);
                        case 2: for (;;) { switch (b) { default: break; } }
                        case 3: break;
                    }
                    for (;;)
                    #ifdef A
                        if (a) { break; } else {
                    #else
                        { continue;
                    #endif
                    }
                }
                """,
            ),
        )
    }

    // endregion

    @Test
    fun `reports nothing for empty or meaningless input`() {
        for (text in listOf("", "\n\n", "}}}", "((((", "{", "#if", "#endif", "\"", "R\"(", "/*", "template <", "operator")) {
            val structure = CppStructureScanner.scan(text)
            assertEquals(text, emptyList<SemanticBlock>(), CppBlockExtractor.extract(structure, text.lines()))
        }
        assertNull(blocks("struct {\n};").single().symbolName)
    }
}
