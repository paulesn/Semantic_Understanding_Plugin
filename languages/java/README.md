# Java Language Module (`:languages:java`)

Target IDE / Plugin: **IntelliJ IDEA (`IC`/`IU`)** — `com.intellij.java`.

## Planned Understanding-First Features
- Absorb annotation stacks (`@Transactional`, `@PreAuthorize`, `@Async`, `@Cacheable`) into cards with annotation icons/badges, placing inserted Javadoc above annotations.
- Fold multi-line `.stream()...collect(...)` pipelines and anonymous inner classes as `TRANSFORM` / `CLOSURE` cards.
- Treat `try-with-resources` and multi-catch blocks as `RESOURCE` / `ERROR` cards with managed resource summaries on hover.
- Dedicated cards for `static { ... }` initializers and pattern-matching `switch` expressions.
- Exit-point gutter markers for `throw`, `return`, labeled `break`/`continue`, and `finally` blocks.

## Activating Locally
Add `java` to `includeLanguages` in `gradle.properties` (or pass `-PincludeLanguages=rust,java`).
