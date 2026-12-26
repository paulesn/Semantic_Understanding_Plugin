# Contributing to Semantic Understanding

Thanks for your interest in contributing to **Semantic Understanding**! This guide covers local setup, architecture, adding language support, and commit/testing conventions.

The repository holds two implementations of one product: a Kotlin plugin for JetBrains IDEs in [`jetbrains/`](jetbrains/) and a TypeScript extension for VS Code in [`vscode/`](vscode/). [docs/FEATURES.md](docs/FEATURES.md) specifies both.

---

## Prerequisites

- **Git** (also used at runtime for the optional `git blame` freshness fallback and for *Collapse Unchanged Code*).
- **JetBrains:** Java 21. If only a JRE is installed, Gradle provisions a JDK 21 toolchain. Always use the bundled `./gradlew` wrapper. The first build downloads RustRover, IntelliJ IDEA, and PyCharm SDKs (about 4 GB).
- **VS Code:** Node.js 22.18 or newer, which runs the TypeScript tests without a build step. Integration tests need an installed VS Code.

---

## Building & Running Locally

```bash
cd jetbrains
./gradlew test          # all unit, PSI, and parity tests
./gradlew runIde        # RustRover sandbox; also runIntelliJ, runPyCharm, runCLion, runWebStorm
./gradlew buildPlugin   # installable ZIP in build/distributions/
```

To work on fewer languages (and download fewer SDKs), pass e.g. `-PincludeLanguages=rust,kotlin`.

```bash
cd vscode
npm install
npm test                # type check, unit and parity tests
npm run test:e2e        # tests in a real, headless VS Code; no window appears
npm run watch           # rebuild on change; launch with `code --extensionDevelopmentPath=$PWD`
npm run package         # installable .vsix
```

---

## Architecture

```text
├── jetbrains/
│   ├── core/                Language-agnostic engine
│   │   ├── blocks/          @step/region parser and block model
│   │   ├── lang/            Language SPI, comment handling, annotation badges
│   │   ├── editor/          Folding, reordering, inserting descriptions
│   │   ├── changes/         Comparing the blocks of two versions of a file
│   │   ├── exits/, fade/    Exit-point markers, Fade Unrelated Code
│   │   ├── freshness/       Content hashes, git blame fallback, search for verified code
│   │   ├── git/             Running git, reading former versions of files
│   │   ├── llm/, settings/  Model clients, setup wizard, settings page
│   │   ├── split/           Split-view comment pane
│   │   └── ui/              Card rendering and mouse handling
│   ├── languages/<lang>/    One module per language
│   ├── test-support/        Golden-file harness used by all language modules
│   └── src/                 plugin.xml of the composed plugin
├── vscode/
│   ├── src/core/            Port of jetbrains/core without editor dependencies
│   ├── src/languages/       One LanguageSupport per language
│   ├── src/editor/, split/, settings/   VS Code integration
│   └── test/                unit/ and e2e/
└── testdata/parity/<lang>/  Golden files both implementations must satisfy
```

---

## Adding a New Language

A language is added to both variants, starting with JetBrains because its PSI is the reference.

1. **Fixtures:** Add realistic source files to `testdata/parity/<lang>/` that cover documented and undocumented blocks, annotations, `@step` blocks, comments inside string literals, and all exit points. File names must differ in more than their extension. Also add a file and edits to it to `testdata/parity/changes/` (see [`ChangedSamples`](jetbrains/test-support/kotlin/com/semanticunderstanding/testing/ChangedSamples.kt)).
2. **JetBrains module:** Implement [`SemanticLanguageSupport`](jetbrains/core/src/main/kotlin/com/semanticunderstanding/core/lang/SemanticLanguageSupport.kt) in `jetbrains/languages/<lang>/`.
   - Build blocks with `SemanticBlockFactory`; set `header` and `symbolName` on `FUNCTION`, `TYPE`, and `IMPL` blocks to get two-line cards.
   - `extractPsiBlocks` runs on the UI thread, and in background read actions for copies of a file with other text. It must not read files; do that in `prepare`.
   - Register the class in `src/main/resources/META-INF/semantic-understanding-<lang>.xml`, add the optional `<depends>` to `jetbrains/src/main/resources/META-INF/plugin.xml`, and the module to `includeLanguages` in `gradle.properties`.
   - Copy a `*ParityTest` from another module, run it with `PARITY_UPDATE=1`, and **review the generated `*.expected.json` by hand**.
3. **VS Code:** Implement [`LanguageSupport`](vscode/src/core/lang/languageSupport.ts) in `vscode/src/languages/<lang>.ts`, register it in `registry.ts`, add its grammar to `scripts/build.mjs` and the grammar's copyright to `THIRD_PARTY_NOTICES.md`, and its activation event to `package.json`. `npm test` compares it with the golden files.

---

## Guidelines & Conventions

- **Parity:** Behavior visible in the golden files changes in both variants together; see section 2 of [AGENTS.md](AGENTS.md).
- **Tests:** Add tests for new parsing, hashing, formatting, or extraction logic. Keep pure logic decoupled from IDE classes so tests stay fast.
- **Documentation:** Document public classes and functions concisely, and keep `docs/FEATURES.md` and `README.md` in sync when adding user-facing features.
- **Security:** Never hardcode or commit API keys, tokens, or secrets. Credentials belong in IntelliJ's `PasswordSafe` or VS Code's `SecretStorage`.
- **Commit Messages:** Follow [Conventional Commits](https://www.conventionalcommits.org/) (e.g., `feat(ui): ...`, `fix(vscode): ...`, `docs: ...`).
- **Pull Requests:** Keep PRs focused on a single feature or bug fix, ensure all tests pass, and briefly describe how you verified UI changes.
