# C++ Language Module (`:languages:cpp`)

Target IDE / Plugin: **CLion (`CL`)** — `com.intellij.cidr.lang`.

## Planned Understanding-First Features
- Recognize intentional bare RAII/lock-guard `{ ... }` blocks as `RESOURCE` cards alongside scope-free `// @step` / `// @end`.
- Resolve Doxygen comments (`///`, `/** */`) from header files (`.h`/`.hpp`) onto `.cpp` definitions.
- Fold preprocessor branches (`#ifdef` / `#if` / `#else` / `#endif`) into `PREPROCESSOR` cards.
- Absorb/summarize multi-line `template <...> requires (...)` and SFINAE headers.
- Exit-point gutter markers for `throw`, `co_return`, `co_await`, `goto`, and early-return macros.

## Activating Locally
Add `cpp` to `includeLanguages` in `gradle.properties` (or pass `-PincludeLanguages=rust,cpp`).
