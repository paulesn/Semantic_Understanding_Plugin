# Python Language Module (`:languages:python`)

Target IDE / Plugin: **PyCharm (`PC`/`PY`)** — `com.intellij.modules.python`.

## Planned Understanding-First Features
- Extract inner docstrings (`"""..."""`) from the first statement inside `def`/`class`/module, and insert generated/`+ Add yourself` docstrings inside the body below the signature.
- Indentation-aware `# @step` / `# @end` virtual blocks (`CommentSyntax.HASH_STYLE`).
- Treat `with` / `async with` context managers as `RESOURCE` cards.
- Surface decorators (`@dataclass`, `@lru_cache`, `@app.route`, `@pytest.fixture`) as icons/badges on folded cards.
- Exit/suspension gutter markers for `yield`, `yield from`, `return`, `raise`, and `await`.
- Explicit labels for `try ... else` and `for ... else` clauses, plus `TRANSFORM` cards for multi-line comprehensions.

## Activating Locally
Add `python` to `includeLanguages` in `gradle.properties` (or pass `-PincludeLanguages=rust,python`).
