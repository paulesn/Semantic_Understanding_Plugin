# Contributing to Semantic Understanding

Thanks for your interest in contributing to **Semantic Understanding**! This guide covers local setup, architecture, adding language support, and commit/testing conventions.

---

## Prerequisites

- **Java 21** (if only a JRE is installed locally, Gradle's `foojay-resolver-convention` automatically provisions a JDK 21 toolchain via `./gradlew`).
- **Git** (used for version control and for the optional `git blame` freshness fallback).
- No global Gradle installation is required — always use the bundled `./gradlew` wrapper.

---

## Building & Running Locally

```bash
# Run all unit tests across :core and active language modules
./gradlew test

# Launch a sandboxed RustRover IDE with the plugin installed
./gradlew runIde
```

To build with additional scaffolded language modules enabled:

```bash
./gradlew test -PincludeLanguages=rust,kotlin
```

---

## Project Architecture

The repository is organized into a language-agnostic core and pluggable language modules:

```text
├── core/                  # Folding controller, custom card renderer, freshness hashing,
│                          # LLM client, settings UI, and context-menu actions
├── languages/
│   ├── rust/              # Active Rust PSI extractor & language support
│   ├── cpp/               # Scaffolded C/C++ module
│   ├── java/              # Scaffolded Java module
│   ├── kotlin/            # Scaffolded Kotlin module
│   ├── python/            # Scaffolded Python module
│   └── tsjs/              # Scaffolded TypeScript/JavaScript module
├── src/main/resources/
│   └── META-INF/plugin.xml
└── docs/FEATURES.md       # Full feature specification & roadmap
```

---

## Adding a New Language Module

1. Implement [`SemanticLanguageSupport`](core/src/main/kotlin/com/semanticunderstanding/core/lang/SemanticLanguageSupport.kt) in `languages/<lang>/src/main/kotlin/com/semanticunderstanding/lang/<lang>/`:
   - Specify `id`, `displayName`, `markdownFenceTag`, `fileExtensions`, and `commentSyntax` (e.g., `CommentSyntax.C_STYLE` or `CommentSyntax.HASH_STYLE`).
   - Implement `extractPsiBlocks(psiFile, document)` to emit `SemanticBlock`s (populate `header` and `symbolName` on `FUNCTION`, `TYPE`, and `IMPL` blocks to get two-line header cards automatically).
2. Register your implementation in `languages/<lang>/src/main/resources/META-INF/semantic-understanding-<lang>.xml` under the `com.semanticunderstanding.languageSupport` extension point.
3. Add an optional `<depends optional="true" config-file="semantic-understanding-<lang>.xml">...</depends>` entry in `src/main/resources/META-INF/plugin.xml`.
4. Add JUnit 4 unit tests under `languages/<lang>/src/test/kotlin/...` and verify with `./gradlew test -PincludeLanguages=rust,<lang>`.

---

## Guidelines & Conventions

- **Tests:** Add unit tests for new parsing, hashing, formatting, or extraction logic. Keep pure logic decoupled from IntelliJ UI components so `./gradlew test` stays fast.
- **Documentation:** Add concise KDoc comments to public classes and functions, and keep `docs/FEATURES.md` / `README.md` in sync when adding user-facing features.
- **Security:** Never hardcode or commit API keys, tokens, or secrets. All credentials must be stored via IntelliJ's `PasswordSafe` (`LlmCredentialStore`).
- **Commit Messages:** Follow [Conventional Commits](https://www.conventionalcommits.org/) (e.g., `feat(ui): ...`, `fix(llm): ...`, `docs: ...`, `refactor: ...`).
- **Pull Requests:** Keep PRs focused on a single feature or bug fix, ensure `./gradlew test` passes, and briefly describe how you verified UI changes in `./gradlew runIde`.
