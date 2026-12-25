# TypeScript / JavaScript Language Module (`:languages:tsjs`)

Target IDE / Plugin: every IDE bundling the **`JavaScript`** plugin (WebStorm, IntelliJ IDEA, PyCharm, RustRover, ...).
Files: `ts`, `tsx`, `mts`, `cts`, `js`, `jsx`, `mjs`, `cjs`.

| Class | Responsibility |
|---|---|
| `TsJsSemanticLanguageSupport` | Entry point registered in `META-INF/semantic-understanding-tsjs.xml` |
| `TsJsPsiBlockExtractor` | Decides which PSI elements are blocks, their kind and fallback label |
| `CallDescriber`, `CallLabels` | Hooks, tests, configuration calls, promise chains, and pipelines, recognized by function name |
| `ValueBinding`, `FunctionShape` | What a value is assigned to; where a (curried) function's signature ends |
| `TsJsBlockCollector` | Finds the lines and comments belonging to a block |
| `JsDocReader` | JSDoc tags for the hover popup |
| `JsxContext` | Tells JSX children, where comments are written `{/* ... */}`, from code |
| `TsJsExitPointFinder` | Exit and suspension points for the gutter |

## Blocks

| Construct | Kind | Label without a description |
|---|---|---|
| `function`, generators, methods, accessors, constructors | `FUNCTION` | `function load(...)`, `load(...)`, `get size()` |
| Arrow functions and function expressions assigned to a variable, class field, property, or member, also inside `memo`, `forwardRef`, `observer`, `debounce`, ... | `FUNCTION` | `load(...)` |
| `class`, `interface`, `enum`, `type`, `namespace`, `module`, `declare global` | `TYPE` | `interface User` |
| Class `static { }` | `IMPL` | `static { ... }` |
| Other functions and classes | `CLOSURE` | `async (req, res) => { ... }` |
| `use*` hooks taking a function | `DSL` | `const total = useMemo(...)` |
| `describe`, `it`, `test`, `beforeEach`, ... | `DSL` | `it("adds items")` |
| Object and array literals of at least 5 lines assigned to a name or exported | `DSL` | `const routes = {…}` |
| `createSlice`, `z.object`, `pgTable`, `define*`, `use*`, ... with an argument of at least 5 lines | `DSL` | `const userSlice = createSlice({…})` |
| `.then()` / `.catch()` / `.finally()` chains, `Promise.all`, `allSettled`, `race`, `any` | `ASYNC` | `fetch(url).then().catch()` |
| Chains of at least 2 calls and 3 lines with `map`, `filter`, `reduce`, `sort`, ... | `TRANSFORM` | `items.filter().map()` |
| `{cond && <A/>}` and `{cond ? <A/> : <B/>}` between JSX tags | `CONTROL_FLOW` | `{user && <Profile>}` |
| `{items.map(...)}` between JSX tags | `LOOP` | `{items.map(…)}` |
| `if` including its `else` chain, `switch`, groups of `case` labels, labeled `{ }` | `CONTROL_FLOW` | `if (user.isAdmin)`, `case 'a', 'b': ...` |
| `for`, `for ... of`, `for ... in`, `for await`, `while`, `do` | `LOOP` | `outer: for (const row of rows)` |
| `try`, `catch`, `finally` | `ERROR` | `try / catch / finally`, `catch (error)` |

- Functions and types are two-line cards showing the declaration up to its body. Decorators become badges, and so do
  the dependencies of a hook (`deps[a, b]`).
- Descriptions come from the prose of JSDoc, or else from the `//` lines directly above. `@param`, `@returns`, and
  `@throws` are listed in the hover popup, together with hook dependencies and the types tested with `instanceof` in a
  `catch` block. Block comments, ESLint and TypeScript directives, and "falls through" remarks are not used.
- Between JSX tags, descriptions are read from and written as `{/* ... */}` comments. Virtual blocks use
  `{/* @step: ... */}` and `{/* @end */}` there.
- When several constructs start on one line, the comment above describes the outermost one, the others are described by
  the first comment inside of them. Constructs covering exactly the same lines produce a single block for the outermost.
- Nothing is resolved: functions such as `useEffect`, `z.object`, or `it` are recognized by name.
- JSX elements, nested object literals, and overload signatures are not blocks of their own.

## Exit points

| Construct | Marker |
|---|---|
| `return` | Early return |
| `throw`, `Promise.reject(...)`, calling a promise executor's `reject`, `process.exit(...)` | Throws |
| `break` (except out of a `switch`), `continue`, with label | Breaks out / Continues loop |
| `await`, `for await` | Suspends |
| `yield`, `yield*` | Yields |
| `finally` | Always runs on exit |

## Tests

`./gradlew :languages:tsjs:test` compares the module with the golden files in `testdata/parity/tsjs`, which the VS Code
extension has to satisfy as well. After an intended change, regenerate them with `PARITY_UPDATE=1` and review the diff.
