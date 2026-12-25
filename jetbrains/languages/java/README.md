# Java Language Module (`:languages:java`)

Target IDE / plugin: **IntelliJ IDEA** — `com.intellij.java`. Everything below is purely syntactic: nothing is resolved,
so cards and gutter markers also work while indexing, in incomplete projects, and in code that does not compile.

## Blocks

| Construct | Kind | Label when undocumented |
|---|---|---|
| Methods, constructors, compact constructors | `FUNCTION` | `place(...)` |
| Classes, interfaces, enums, records, annotation types | `TYPE` | `sealed`/`permits` etc. stay visible in the header |
| Enum constants with a body | `TYPE` | `PLUS` |
| `static { }` and `{ }` initializers | `IMPL` | `static initializer`, `instance initializer` |
| `if` chains (one block including every `else`) | `CONTROL_FLOW` | `if (cond)` |
| `switch` statements and expressions | `CONTROL_FLOW` | `switch (expr)` |
| `case X ->` rules and `case X:` groups | `CONTROL_FLOW` | `case Circle c when c.r() > 1 -> ...`, `case 1, 2: ...` |
| `for`, `while`, `do` | `LOOP` | `for (order : orders)` |
| Labeled statements | as the labeled statement | `outer: for (row : rows)`, `lookup: { ... }` |
| `try` | `ERROR` | `try / catch / finally` |
| `try`-with-resources | `RESOURCE` | `try-with-resources` |
| `catch` and `finally` clauses | `ERROR` | `catch (IOException e)`, `finally` |
| `synchronized` blocks | `RESOURCE` | `synchronized (lock)` |
| Lambdas with a block body | `CLOSURE` | `(key, value) -> { ... }` |
| Anonymous classes | `CLOSURE` | `new Runnable() { ... }` |
| Call chains (at least 2 calls over 3 lines) | `TRANSFORM` | `orders.stream().filter().toList()` |
| … of `CompletableFuture`, Reactor, RxJava, Mutiny | `ASYNC` | `CompletableFuture.supplyAsync().thenApply()` |
| … containing `builder()`, `newBuilder()`, `toBuilder()`, `build()` | `DSL` | `HttpRequest.newBuilder().header().build()` |

- **Annotations** become badges wherever they are written: stacked, on several lines, or in front of the declaration on
  the same line (`@Override public void close() {`). Descriptions are inserted *above* the annotation stack.
- **Hover details** list managed resources (`Manages: conn, stmt`), handled exceptions
  (`Catches: IOException | SQLException`), and the monitor of `synchronized` methods.

## Descriptions

- Declarations are described by their Javadoc (`/** */` or Markdown `///`, without block tags) or by `//` lines above them;
  everything else by the comment directly above it.
- `} catch (...) {`, `} finally {`, and lambdas that do not start their own line are described by the first `//` lines
  *inside* their body, which is also where new descriptions are inserted.
- Not used as descriptions: `@step`/`@end`/`region` markers and the text belonging to a `@step`, tool directives such as
  `//noinspection`, "fall through" remarks above a `case`, and a bare `{@inheritDoc}`.

## Exit points

`return`, `throw`, `yield`, labeled and unlabeled `break`/`continue`, and `finally`. A `break` that merely ends a `switch`
branch is not marked.

`throw new X(...)` is labeled *(checked)* or *(unchecked)*. `X` counts as unchecked if its name says so (`...Error`,
`...RuntimeException`, `IllegalStateException`, ...) or if a checked exception would not compile at that place because
nothing catches it and the method declares no `throws`.

## Tests

```bash
./gradlew :languages:java:test
```

`JavaParityTest` compares against the golden files in `testdata/parity/java`, which the VS Code extension must satisfy
too. After an intended change, regenerate them with `PARITY_UPDATE=1` and review the diff.
