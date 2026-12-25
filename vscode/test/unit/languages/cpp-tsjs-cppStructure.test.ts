import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import { ParsedSource } from '../../../src/core/source.ts';
import { cpp } from '../../../src/languages/cpp.ts';
import { trimIndent } from '../textSupport.ts';

// Cases that would make the golden files in testdata/parity/cpp hard to read

function blocks(source: string): SemanticBlock[] {
    return cpp.extractBlocks(new ParsedSource(trimIndent(source)));
}

function labels(source: string): string[] {
    return blocks(source).map((block) => block.summary);
}

function exits(source: string): string[] {
    return cpp.findExitPoints(new ParsedSource(trimIndent(source))).map(({ kind, label }) => `${kind} ${label}`);
}

// region Functions

test('cpp: finds the name behind macros, attributes, and complex return types', () => {
    const functions = blocks(`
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
    `);
    assert.deepEqual(functions.map((block) => block.symbolName), ['first', 'second', 'third', 'fourth', 'fifth', 'area']);
    assert.equal(functions[3]?.header, 'std::function<void(int)> fourth(std::map<int, std::vector<int>> m = {})');
    assert.equal(functions[4]?.header, 'ATTRIBUTE(x) static void fifth()');
    assert.deepEqual(functions[5]?.badges, ['[[nodiscard]]']);
    assert.equal(functions[5].header, 'double area ()');
});

test('cpp: names operators', () => {
    const functions = blocks(`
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
    `).filter((block) => block.kind === 'FUNCTION');
    assert.deepEqual(functions.map((block) => block.symbolName), [
        ...['operator[]', 'operator<', 'operator<=>', 'operator()', 'operator std::vector<int>', 'operator new[]'],
        ...['operator<<', 'operator""_km'],
    ]);
});

test('cpp: follows member initializers to the body', () => {
    const found = blocks(`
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
    `);
    assert.deepEqual(found.map((block) => block.summary), ['Foo::Foo(...)', '#ifdef TRACE', '[this] { ... }', 'if (a)']);
    assert.equal(found[0]?.header, 'Foo::Foo(int a) noexcept');
    assert.equal(found[0].endLine, 10);
});

test('cpp: initializers and calls are not functions', () => {
    const found = labels(`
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
    `);
    assert.deepEqual(found, ['run(...)']);
});

test('cpp: recognizes test macros by their arguments', () => {
    const found = blocks(`
        BENCHMARK_F(Fixture, Speed)(benchmark::State& state) {
        }
        PYBIND11_MODULE(example, m) {
        }
        SYSCALL_DEFINE3(read, unsigned int, fd, char *, buf)
        {
        }
    `);
    assert.deepEqual(found.map((block) => block.symbolName), ['Speed', 'example', 'read']);
    assert.equal(found[0]?.summary, 'BENCHMARK_F(Fixture, Speed)');
    assert.equal(found[0].header, 'BENCHMARK_F(Fixture, Speed)(benchmark::State& state)');
});

test('cpp: macros without semicolon do not join the next declaration', () => {
    const found = blocks(`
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
    `);
    assert.deepEqual(found.map((block) => block.header), ['void first()', 'EXPORT_API void second()', 'class Window', 'Window()']);
    assert.equal(found[3]?.summary, 'Creates the native window');
    assert.equal(found[3].startLine, 10);
});

test('cpp: functions stay visible while an earlier brace is missing', () => {
    const found = labels(`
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
    `);
    assert.deepEqual(found, ['if (x)', 'second(...)', 'Third::Third(...)']);
});

// endregion

// region Types

test('cpp: tells type definitions from uses of elaborated types', () => {
    const found = labels(`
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
    `);
    assert.deepEqual(found, ['struct packet', 'fill(...)', 'enum class Mode', 'union', 'class Handle']);
});

test('cpp: a missing semicolon after a class does not swallow the next declaration', () => {
    const found = labels(`
        struct A {
            int x;
        }
        void run() {
            call();
        }
    `);
    assert.deepEqual(found, ['struct A', 'run(...)']);
});

test('cpp: summarizes template headers', () => {
    const found = blocks(`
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
    `);
    assert.deepEqual(
        found.map(({ summary, details }) => [summary, ...details]),
        [
            ['struct hash<Foo>'],
            ['Box<T>::assign(...)', 'Template: <class T> <class U>'],
            ['pick(...)', 'Template: <typename T> requires C<T>'],
            ['moduleFunction(...)', 'Template: <typename T>'],
        ],
    );
    assert.equal(found[2]?.header, 'extern "C" T pick(T a)');
});

test('cpp: anonymous types have no symbol', () => {
    const [block] = blocks('struct {\n};');
    assert.equal(block?.summary, 'struct');
    assert.equal(block.symbolName, undefined);
});

// endregion

// region Statements

test('cpp: labels statements like their source', () => {
    const found = labels(`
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
    `);
    assert.deepEqual(
        found.filter((label) => label !== 'run(...)' && !label.startsWith('switch')),
        [
            ...['if (a /= 2)', 'if !consteval', 'if CONSTEXPR (x)', 'while (x)', 'do ... while (--n > 0)'],
            ...['for co_await (auto x : xs())', 'forever', 'Q_FOREACH(x, list)', 'case 1, 2, default: ...', 'default, 3: ...'],
        ],
    );
});

test('cpp: an else branch is part of its if statement', () => {
    const found = blocks(`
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
    `);
    assert.deepEqual(
        found.map(({ summary, startLine, endLine }) => [summary, startLine, endLine]),
        [
            ['run(...)', 0, 13],
            ['if (a)', 1, 9],
            ['if (c)', 6, 8],
            ['IF_ENABLED(x)', 10, 12],
        ],
    );
});

test('cpp: only real declarations of guards make a scope a resource', () => {
    const [, ...scopes] = blocks(`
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
    `);
    assert.deepEqual(scopes.map((block) => block.summary), [
        ...['scope: MutexLock(&mu_)', 'scope: makeGuard([&] { step(); })', 'scope: QMutexLocker(&mutex)', 'scope', 'scope'],
        ...['scope', 'scope: TraceScope'],
    ]);
    assert.deepEqual(scopes[2]?.details, ['Manages: QMutexLocker locker(&mutex); ScopedTimer timer{"load"}']);
    assert.deepEqual(scopes.map((block) => block.kind === 'RESOURCE'), [true, true, true, false, false, false, true]);
});

test('cpp: finds lambdas but not subscripts, attributes, or bindings', () => {
    const found = labels(`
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
    `);
    assert.deepEqual(found, [
        ...['run(...)', '[a = b[0]](int x) { ... }', '[=]() { ... }', '[](auto x) requires C<decltype(x)> { ... }'],
    ]);
});

// endregion

// region Preprocessor

test('cpp: fragments of conditionals do not derail the rest of the file', () => {
    const found = blocks(`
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
    `);
    const summaries = found.map((block) => block.summary);
    assert.deepEqual(
        found.filter((block) => block.kind === 'FUNCTION').map((block) => block.summary),
        ['first(...)', 'second(...)', 'third(...)'],
    );
    assert.equal(found[0]?.header, 'void first(int a, int b)');
    assert.ok(summaries.includes('if (b)'));
    assert.ok(summaries.includes('if (error != EAGAIN)'));
    assert.ok(!summaries.includes('scope'));
});

test('cpp: include guards are not blocks', () => {
    assert.deepEqual(labels('// Comment\n#pragma once\n#ifndef A_H\n#define A_H\nint x;\n#endif // A_H\n'), []);
    assert.deepEqual(labels('#if !defined(A_H)\n#define A_H\nint x;\n#endif'), []);
    assert.deepEqual(labels('#ifndef A_H\n#define A_H\nint x;\n#endif\nint y;'), ['#ifndef A_H']);
    assert.deepEqual(labels('#ifndef A_H\n#define B_H\nint x;\n#endif'), ['#ifndef A_H']);
});

test('cpp: comments next to an else section describe the section when they are inside of it', () => {
    const section = blocks(`
        #ifdef A
        int a;
        // End of the first section
        #else
        // Fallback for other systems
        int b;
        #endif
    `).at(-1);
    assert.equal(section?.summary, 'Fallback for other systems');
    assert.equal(section.startLine, 3);
    assert.deepEqual(section.docLines, { start: 4, end: 4 });
    assert.equal(section.insertionLine, 4);
    assert.deepEqual(section.details, ['Alternative to: #ifdef A']);
});

test('cpp: a comment describes a clause that contains nothing else', () => {
    const source = 'void f() {\n    try {\n        g();\n    } catch (A&) {\n        // Nothing to do\n    } catch (...) {\n        h();\n    }\n}';
    assert.deepEqual(blocks(source).map(({ summary }) => summary), ['f(...)', 'try / catch', 'Nothing to do', 'catch (...)']);
});

// endregion

// region Exit points

test('cpp: reports each kind of exit', () => {
    const found = exits(`
        task run() {
            co_return;
            f(co_await std::move(task).run<int>(1) + co_await other, 2);
            co_yield 1;
            throw;
            goto end;
            return a ? b : c;
            BAIL_IF(x);
        }
    `);
    assert.deepEqual(found, [
        ...['RETURN co_return', 'AWAIT co_await std::move(task).run<int>(1)', 'AWAIT co_await other', 'YIELD co_yield 1'],
        ...['THROW throw', 'GOTO goto end', 'RETURN return a ? b : c', 'PROPAGATE BAIL_IF(x)'],
    ]);
});

test('cpp: ignores what only looks like an exit', () => {
    const found = exits(`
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
    `);
    assert.deepEqual(found, []);
});

test('cpp: break leaves the innermost loop or switch', () => {
    const found = exits(`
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
    `);
    assert.deepEqual(found, ['BREAK break', 'BREAK break', 'BREAK break', 'CONTINUE continue']);
});

// endregion

test('cpp: reports nothing for empty or meaningless input', () => {
    for (const text of ['', '\n\n', '}}}', '((((', '{', '#if', '#endif', '"', 'R"(', '/*', 'template <', 'operator']) {
        assert.deepEqual(blocks(text), [], text);
    }
});
