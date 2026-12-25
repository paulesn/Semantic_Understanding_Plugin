# Kotlin Language Module (`:languages:kotlin`)

Target IDE / Plugin: **IntelliJ IDEA (`IC`/`IU`)** and every other JetBrains IDE bundling `org.jetbrains.kotlin`.
Handles `.kt` and `.kts` files. Works on PSI syntax only, without resolving symbols, so it behaves the same in K1 and
K2 mode, while indexing, and in code that does not compile.

## Semantic Blocks

Only constructs spanning at least two lines become cards. When several constructs cover the same lines, the outermost
one wins (`fun load() = withContext(Dispatchers.IO) { ... }` is one function card).

| Construct | Kind | Fallback label |
|---|---|---|
| Functions, secondary constructors | `FUNCTION` | `fun load(...)`, `constructor(...)` |
| `by lazy { ... }` and other delegate lambdas, property getters and setters | `FUNCTION` | `db by lazy { ... }`, `title get()` |
| Classes, interfaces, objects, type aliases, enum entries with a body | `TYPE` | `sealed interface Shape`, `PLUS { ... }` |
| `init` blocks, companion objects | `IMPL` | `init`, `companion object` |
| `if` chains, `when` and its branches | `CONTROL_FLOW` | `if (x > 0)`, `is Circle -> ...` |
| `let`, `run`, `also`, `with`; `x?.let { ... } ?: run { ... }` | `CONTROL_FLOW` | `user?.let { ... }`, `with(binding) { ... }` |
| `for`, `while`, `do`-`while` | `LOOP` | `for (user in users)` |
| `try`, and each `catch` and `finally`; `runCatching` | `ERROR` | `try / catch`, `catch (e: IOException)` |
| `use`, `useLines`, `withLock`, `withPermit`, `synchronized` | `RESOURCE` | `connection.use { ... }` |
| Coroutine and flow builders, `withContext`, `withTimeout`, `runTest` | `ASYNC` | `viewModelScope.launch { ... }` |
| `withContext(Dispatchers.IO)` | `IO` | `withContext(Dispatchers.IO) { ... }` |
| Compose, Ktor, Gradle, and other DSL calls; `apply`, `buildString`, `buildList`, `sequence` | `DSL` | `Column(...) { ... }`, `get("/users") { ... }` |
| Chains of two or more collection or flow operators over three or more lines | `TRANSFORM` | `orders.filter { ... }.map { ... }` |
| Other calls with a multi-line lambda, lambdas, anonymous functions, object literals | `CLOSURE` | `items.forEach { ... }`, `onClick = { ... }` |

Cards carry these extra facts:

- **Badges:** annotations; coroutine scopes and dispatchers (`viewModelScope`, `Dispatchers.IO`, `ioDispatcher`).
- **Hover details:** `Parameter x: ...`, `Property x: ...`, `Returns ...`, and `Throws X: ...` from KDoc tags,
  `Catches: IOException, ParseException` for `try`, and `Manages: connection` for resources.

## Descriptions

- The prose of a KDoc comment, or the `//` lines directly above a construct, become its card's summary and description.
- If a construct does not start its line's code (`} catch (e: IOException) {`, `}.onFailure { ... }`), the first `//`
  comment inside its body describes it.

## Exit Points

| Marker | Constructs |
|---|---|
| Return | `return`, `return@forEach`, `?: return` |
| Throw | `throw`, `?: throw`, `error("...")`, `TODO()` (`check` and `require` only throw conditionally and are not marked) |
| Break, continue | `break`, `continue@outer`, `?: break` |
| Finally | the `finally` keyword |
| Await | `deferred.await()`, `awaitAll(...)`, `delay(...)` |
| Yield | `yield(x)`, `emit(x)`, `send(x)`, `yieldAll(xs)`, `emitAll(flow)` inside a `sequence`, `iterator`, `flow`, `channelFlow`, `callbackFlow`, or `produce` lambda |

## Code Map

- `KotlinPsiBlockExtractor` maps declarations and control structures to blocks.
- `KotlinCallCards` classifies and labels calls with trailing lambdas by callee name and position.
- `KotlinBlockCollector` decides which lines a block covers and which comment describes it.
- `KotlinExitPointFinder` finds exit and suspension points.
- `KotlinKDocTags` turns KDoc tags into hover details.

## Tests

```bash
./gradlew :languages:kotlin:test --console=plain
```

`KotlinParityTest` compares the module's output with the golden files in `testdata/parity/kotlin`, which the VS Code
extension must reproduce as well. Run with `PARITY_UPDATE=1` to rewrite them, then review the diff.
