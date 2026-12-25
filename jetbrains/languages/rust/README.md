# Rust Language Module (`:languages:rust`)

Target IDE / Plugin: **RustRover (`RR`)** — `com.jetbrains.rust` (also available for other JetBrains IDEs).

| Class | Responsibility |
|---|---|
| `RustSemanticLanguageSupport` | Entry point registered in `META-INF/semantic-understanding-rust.xml` |
| `RustBlockDescriber` | Decides which PSI elements are blocks, their kind and fallback label |
| `RustPsiBlockExtractor` | Finds the lines, comments, header, and attributes belonging to a block |
| `RustExitPointFinder` | Exit and suspension points for the gutter |

## Blocks

| Construct | Kind | Label without a description |
|---|---|---|
| `fn` with a body | `FUNCTION` | `fn name(...)` |
| `struct` (named or tuple fields), `union`, `enum`, `trait`, `type` alias, `mod`, `macro_rules!` | `TYPE` | `struct Name`, `macro_rules! name`, ... |
| `extern "C" { }` | `TYPE` | `extern "C"` |
| `impl` | `IMPL` | `impl Trait for Type` |
| `if` including its `else if` / `else` chain, `if let` | `CONTROL_FLOW` | `if let Some(x) = next` |
| `match` and its multi-line arms | `CONTROL_FLOW` | `match value`, `Some(x) if x > 3 => ...` |
| `let ... else` with a multi-line `else` | `CONTROL_FLOW` | `let Some(x) = next else` |
| `unsafe { }` | `CONTROL_FLOW` | `unsafe` |
| `for`, `while`, `while let`, `loop` | `LOOP` | `'rows: for row in rows` |
| Closures with a block body | `CLOSURE` | `move \|x\| { ... }` |
| `async { }`, async closures, closures returning an `async` block | `ASYNC` | `async move` |
| Iterator chains of at least 3 lines and 2 calls | `TRANSFORM` | `items.iter().filter().map()` |

- Items, functions, and `impl`s are two-line cards showing the declaration up to its body. `#[...]` attributes of
  items, match arms, and statements become badges, including attributes wrapped over several lines.
- Descriptions come from `///` and `/** */` docs, or else from the `//` lines directly above. `//!` docs, `////`
  rulers, `/* */` comments, and `#[doc = "..."]` are not used, and lines below a `// @step` marker belong to that step.
  Decorative lines (`// -----`) and tool directives are skipped.
- When several constructs start on one line, the comment above describes the outermost one. Constructs covering
  exactly the same lines produce a single block for the outermost one.
- Struct literals, plain `{ }`, `const { }`, and labelled blocks are not blocks of their own.
- A chain counts as a pipeline when it contains a typical iterator call (`iter`, `map`, `filter`, `collect`, ...), so
  builders such as `Request::builder().method(..).uri(..)` are left alone.

## Exit points

| Construct | Marker |
|---|---|
| `?` | Propagates error |
| `return` | Early return |
| `break`, `continue`, with label and value | Breaks out / Continues loop |
| `.await` | Suspends |
| `panic!`, `todo!`, `unimplemented!`, `unreachable!`, `bail!`, `ensure!` (also qualified, e.g. `anyhow::bail!`) | Throws |

Macro arguments are searched only where they are known to be expressions: in the standard formatting, printing,
panicking, and assertion macros, `vec!`, and `dbg!`. Other macros (`tokio::select!`, `tracing::info!`, `matches!`, ...)
receive uninterpreted tokens, so neither blocks nor exit points are reported inside their arguments.

## Tests

`./gradlew :languages:rust:test` compares the module with the golden files in `testdata/parity/rust`, which the VS Code
extension has to satisfy as well. After an intended change, regenerate them with `PARITY_UPDATE=1` and review the diff.
