# Kotlin Language Module (`:languages:kotlin`)

Target IDE / Plugin: **IntelliJ IDEA (`IC`/`IU`)** — `org.jetbrains.kotlin`.

## Planned Understanding-First Features
- Fold multi-line scope functions (`let`, `apply`, `run`, `also`, `with`, `runCatching`) and trailing-lambda DSLs (Compose, Ktor, Gradle) into `DSL` / `CONTROL_FLOW` cards.
- Surface coroutine builders and context switches (`launch`, `async`, `coroutineScope`, `flow { ... }`, `withContext(Dispatchers.IO)`) as `ASYNC` / `IO` cards with dispatcher/scope badges.
- Exit-point gutter markers for Elvis early exits (`?: return`, `?: throw`) and labeled jumps (`return@forEach`, `break@outer`).
- Dedicated cards for `init` blocks, `companion object`, and multi-line `by lazy { ... }` delegates.
- KDoc (`/** ... */`) absorption and hover rendering for `@param`, `@return`, `@throws`.

## Activating Locally
Add `kotlin` to `includeLanguages` in `gradle.properties` (or pass `-PincludeLanguages=rust,kotlin`).
