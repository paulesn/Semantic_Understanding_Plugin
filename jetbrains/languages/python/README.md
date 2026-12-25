# Python Language Module (`:languages:python`)

Target IDE / Plugin: **PyCharm (`PY`)** — `com.intellij.modules.python`, provided by the bundled Python plugin
(`PythonCore`) and by the same plugin installed in other JetBrains IDEs. Handles `.py`, `.pyi`, `.pyw`, and scripts the
IDE recognizes by their `#!/usr/bin/env python` line.

| Class | Responsibility |
|---|---|
| `PythonSemanticLanguageSupport` | Entry point registered in `META-INF/semantic-understanding-python.xml` |
| `PythonBlockDescriber` | Decides which PSI elements are blocks, their kind, fallback label, and hover facts |
| `PythonPsiBlockExtractor` | Finds the lines, comments, and docstring belonging to a block |
| `PythonDocstringParser` | Splits a docstring into prose and facts about parameters, results, and exceptions |
| `PythonLineComments` | Assigns `#` comment lines to the statement they describe or the suite they end |
| `PythonExitPointFinder` | Exit and suspension points for the gutter |

## Blocks

| Construct | Kind | Label without a description |
|---|---|---|
| `def`, `async def` | `FUNCTION` | `def name(...)`, `async def name(...)` |
| `class` | `TYPE` | `class Name` |
| `if` including its `elif` / `else` chain | `CONTROL_FLOW` | `if __name__ == "__main__"` |
| `match` and its multi-line cases | `CONTROL_FLOW` | `match command`, `case [x, y] if x > 1` |
| `for`, `async for`, `while` | `LOOP` | `for row in rows` |
| `else` of a loop | `CONTROL_FLOW` | `else (no break)` |
| `try` with all of its clauses | `ERROR` | `try / except`, `try / except / finally` |
| `except`, `except*`, `finally` | `ERROR` | `except (KeyError, OSError) as e`, `finally` |
| `else` of a `try` | `CONTROL_FLOW` | `else (no exception)` |
| `with`, `async with` | `RESOURCE` | `with open(path) as f` |
| List, set, and dict comprehensions, generators | `TRANSFORM` | `[… for x in xs if …]`, `sum(… for x in xs)` |
| Method chains, e.g. pandas or SQLAlchemy | `TRANSFORM` | `df.query().groupby()[…].mean()` |
| Dict and list literals of at least 5 lines assigned to a name | `DSL` | `CONFIG = {…}` |
| Multi-line `lambda` | `CLOSURE` | `lambda x: …` |

- Functions and classes are two-line cards showing the signature without decorators. Decorators become badges that keep
  their qualified name (`@app.route`). A decorated function whose code fits on one line is not a block.
- A method chain needs at least 3 lines and 2 method calls whose names are on different lines, so a single call with
  wrapped arguments such as `logging.getLogger(__name__).info(...)` is left alone.
- Suites end with the comments that follow them at a deeper indentation than their header, so a `# @end` or a remark at
  the end of a function belongs to the function.
- When several constructs start on one line, the comment above describes the outermost one. Constructs covering exactly
  the same lines produce a single block for the outermost one, and a line such as `], [` belongs to the block it opens.
- Module docstrings, `type` aliases, and literals or calls other than the ones above are not blocks.

## Descriptions

- Functions and classes are described by their docstring, in any quote style and with `r` or `u` prefix, or else by the
  `#` lines directly above their first decorator. f-strings, bytes, and concatenated literals are no docstrings.
- The card shows the prose above the first section. Parameters, attributes, results, and exceptions documented in
  Google, NumPy, or reStructuredText style are listed in the hover popup; other sections are left out.
- New descriptions of functions and classes are inserted as a docstring on the first line of the body, above any comment
  there. They go into a `#` comment above the block instead if the body is on the same line as the colon, or if there
  already is a docstring without prose.
- Everything else is described by the `#` lines directly above that have the same indentation, which includes `else`,
  `except`, `finally`, and `case`. Tool directives (`# noqa`, `# type: ignore`, ...), separators, and the shebang and
  encoding lines are skipped, and lines below a `# @step` marker belong to that step.
- `try` lists the exceptions it catches in the hover popup, `with` the resources it manages.

## Exit points

| Construct | Marker |
|---|---|
| `return` | Early return |
| `raise`, `sys.exit()`, `exit()`, `quit()`, `os._exit()` | Throws |
| `break`, `continue` | Breaks out / Continues loop |
| `finally` | Always runs on exit |
| `yield`, `yield from` | Yields |
| `await`, `async for` (also in comprehensions), `async with` | Suspends |

## Tests

`./gradlew :languages:python:test` compares the module with the golden files in `testdata/parity/python`, which the VS
Code extension has to satisfy as well. After an intended change, regenerate them with `PARITY_UPDATE=1` and review the
diff.
