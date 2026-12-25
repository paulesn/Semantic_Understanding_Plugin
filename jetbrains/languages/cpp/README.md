# C++ Language Module (`:languages:cpp`)

C and C++ in **any** JetBrains IDE: CLion with either engine, Rider, RustRover, IntelliJ IDEA, ... Handled extensions:
`c`, `cc`, `cpp`, `cxx`, `c++`, `h`, `hh`, `hpp`, `hxx`, `h++`, `ipp`, `inl`, `tpp`, `cppm`, `ixx`, `cu`, `cuh`.

## Why this module reads text instead of PSI

CLion Nova has been the default engine since CLion 2025.3 ([CLion language engines][engines]). It analyzes code in a
separate backend process and *"does not expose a frontend PSI model"*; the PSI of the old engine (`com.jetbrains.cidr.lang`)
is only available to users who still run CLion Classic, which is no longer developed and not bundled since 2026.2
([CLion Plugin Development][clion-plugins]). Scanning the source text works everywhere and is easy to port, at the price of
not knowing what a name refers to.

[engines]: https://www.jetbrains.com/help/clion/2026.1/clion-language-engines.html
[clion-plugins]: https://plugins.jetbrains.com/docs/intellij/clion.html

| Class | Responsibility | Uses the IDE |
|---|---|---|
| `CppLexer` | Splits text into tokens, comments, and directives | no |
| `CppPreprocessor` | Pairs `#if ... #endif` and selects the branches to parse | no |
| `CppStatementParser` | Recognizes declarations and statements; built on the look-ahead in `CppTokenReader` and `CppDeclarationReader` | no |
| `CppExitPointFinder` | Exit and suspension points for the gutter | no |
| `CppStructureScanner` | Runs the steps above and adds the preprocessor blocks | no |
| `CppDocComments`, `CppDoxygen` | Find and interpret the comment describing a construct | no |
| `CppHeaderDocs` | Looks up documentation in headers | no |
| `CppOccurrenceFinder` | Occurrences of a name for "Fade Unrelated Code" | no |
| `CppBlockExtractor` | Turns constructs into semantic blocks | no |
| `CppSemanticLanguageSupport` | Connects all this to documents and files; registered in `plugin.xml` | yes |

## Blocks

| Construct | Kind | Label without a description |
|---|---|---|
| Functions, methods, constructors, destructors, operators, out-of-class definitions | `FUNCTION` | `Parser::parse(...)` |
| Test and definition macros at namespace level | `FUNCTION` | `TEST(Parser, ReadsNumbers)` |
| `class`, `struct`, `union`, `enum`, `namespace`, `concept`, multi-line `using X = ...` | `TYPE` | `enum class Color` |
| `extern "C" { }` | `TYPE` | `extern "C"` |
| `if` including its `else` chain, `if constexpr`, `if consteval` | `CONTROL_FLOW` | `if constexpr (N > 1)` |
| `switch` and its multi-line `case` groups | `CONTROL_FLOW` | `switch (kind)`, `case A, B: ...` |
| `for`, `while`, `do` | `LOOP` | `for (x : xs)`, `do ... while (more)` |
| Loop macros (`Q_FOREACH`, `list_for_each`, ...), `forever` | `LOOP` | `list_for_each(pos, head)` |
| Other macros followed by a block inside functions | `CONTROL_FLOW` | `SECTION("empty input")` |
| `try` with its handlers, and each `catch` | `ERROR` | `try / catch`, `catch (const Error& e)` |
| `{ }` declaring a guard in its first three statements | `RESOURCE` | `scope: lock_guard(mutex_)` |
| Other `{ }` | `CONTROL_FLOW` | `scope` |
| Lambdas | `CLOSURE` | `on_error = [&](int code) { ... }` |
| `#if`/`#ifdef`/`#ifndef` ... `#endif`, and each `#elif`/`#else` section | `PREPROCESSOR` | `#ifdef DEBUG` |
| `#pragma region <name>`, `#region <name>` | `PREPROCESSOR` | `<name>` |

- **Templates:** a block starts at its `template <...>` line. The card's header leaves the prefix out; the popup shows it as
  `Template: <typename T> requires Sortable<T>`, however many lines it takes in the source.
- **Attributes** such as `[[nodiscard]]` become badges.
- **Guards** are types called `...Guard`, `...Lock`, `...Locker`, `...Scope`, `Scoped...`, their snake_case variants, and
  `std::scope_exit` and its siblings. The popup lists their declarations (`Manages: ...`).
- **Macros** need no definition: upper-case names in front of, behind, or between declarations are skipped sensibly.
- Include guards are not blocks. A conditional that crosses a block, such as the `#ifdef __cplusplus` around the first line
  of `extern "C" {`, is not a block either.
- When the branches of a conditional open or close different braces, the first branch counts and the rest of the file
  stays intact. Complete statements inside the other branches are still recognized.

## Descriptions

- `///`, `//!`, `/** */`, `/*! */`, and ordinary `//` or `/* */` comments directly above. `} catch (...) {`, `#else`, and
  lambdas inside another block's first line are described by the first `//` lines of their body.
- The first line of prose becomes the summary, further lines the description. `\param`, `@return`, `@throws`, `@tparam`,
  `@note`, `@pre`, ... go to the popup as `Parameter size: ...`, `Returns ...`, and so on. `@brief` and markup such as `\c` are
  removed, and code examples left out.
- Rulers, tool directives (`// NOLINT`), copyright notices, "fall through" remarks, `///<` comments of the previous line, and
  text below a `// @step` marker are not descriptions.
- **Undocumented functions in source files** show the documentation of their declaration. Headers are searched in this order:
  same name in the same directory, `../include`, `../inc`, and `include`; then the `#include "..."` directives relative to
  these directories. The declaration must have the same qualified name and number of parameters; with several such
  overloads, the parameter types decide.

## Exit points

| Construct | Marker |
|---|---|
| `return`, `co_return` | Early return |
| `throw` | Throws |
| `RETURN_IF_ERROR(...)`, `ASSIGN_OR_RETURN(...)`, `RETURN_IF_FAILED(...)`, `BAIL_OUT(...)`, and other upper-case macros with the word `RETURN` or a leading `BAIL` | Propagates error |
| `break` out of a loop, `continue` | Breaks out / Continues loop |
| `goto` | Jumps |
| `co_yield`, `co_await` | Yields / Suspends |

A `break` that ends a `case` is not marked, and neither is anything inside macro definitions.

## Fade Unrelated Code

Parameters, local variables, and labels are searched within their function, all other names in the whole file including
macro definitions. Comments and strings never match. Unrelated members of the same name in other classes do.

## Limits

- K&R-style definitions (`int f(a) int a; { }`) get no card of their own, unlike the statements inside them.
- Macros that hide braces or keywords can hide the construct they belong to.

## Tests

`./gradlew :languages:cpp:test` compares the module with the golden files in `testdata/parity/cpp`, which the VS Code
extension has to satisfy as well, and feeds the scanner thousands of truncated and damaged files. After an intended change,
regenerate the golden files with `PARITY_UPDATE=1` and review the diff.
