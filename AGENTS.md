# AGENTS.md — AI Coding Agent Guide

This file provides repository orientation, architectural invariants, and hard-won IntelliJ Platform rules for AI coding agents working on **Semantic Understanding**.

---

## 1. Repository Layout

- **Root plugin:** `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `src/main/resources/META-INF/plugin.xml`
  - Targets JetBrains IntelliJ Platform `261` (RustRover `2026.1`), Kotlin `2.3.21`, Java 21 toolchain, IntelliJ Platform Gradle Plugin `2.20.1`, Gradle `9.9.4` wrapper.
  - Composes `:core` plus active `:languages:<lang>` modules (controlled by `-PincludeLanguages`, default `rust`).
- **`:core` (`core/src/main/kotlin/com/semanticunderstanding/core/`):** Language-agnostic engine.
  - `blocks/` — `SemanticBlockModels`, `SemanticBlockParser` (`@step`/`@end`, `region`/`endregion`), `SemanticBlockMerger`.
  - `lang/` — `SemanticLanguageSupport` SPI, `SemanticLanguageRegistry`, `CommentSyntax`.
  - `editor/` — `SemanticFoldingController`, `SemanticFoldingEditorFactoryListener`, `SemanticUnderstandingStartupActivity`, `AddYourselfActionHandler`, `GenerateDescriptionActionHandler`, `CollectAsSemanticBlockAction`, `CollectAsSemanticBlockWithAiAction`, `CollectSemanticBlockHelper`.
  - `freshness/` — `FreshnessStatus`, `BlockContentHasher`, `SemanticHashStore` (`.idea/semantic-hashes.json`), `GitBlameFreshnessProvider`, `SemanticFreshnessEvaluator`.
  - `llm/` — `BlockContextExtractor`, `LlmPromptBuilder`, `LlmClient` (Java 21 `HttpClient` + bundled `Gson`).
  - `settings/` — `SemanticUnderstandingSettings`, `LlmCredentialStore` (`PasswordSafe`), `OpenCodeAuthDetector`, `SemanticUnderstandingConfigurable`.
  - `ui/` — `SemanticCardFoldRenderer`, `SemanticCardClickListener`, `SemanticBlockHoverListener`, `SemanticFoldStatusBarWidgetFactory`.
- **`:languages:rust` (`languages/rust/`):** Active Rust implementation (`RustSemanticLanguageSupport`, `RustPsiBlockExtractor`, `META-INF/semantic-understanding-rust.xml`).
- **`:languages/{cpp,java,kotlin,python,tsjs}`:** Scaffolded language modules ready for future PSI extractors.
- **`docs/FEATURES.md`:** Full feature specification and roadmap.

---

## 2. Critical IntelliJ Platform Invariants (Do Not Violate)

1. **`CustomFoldRegion` is permanently non-expandable (`shouldNeverExpand = true`).**
   - Never call `customFoldRegion.isExpanded = true` expecting it to unfold — it is a no-op.
   - **Expanded state** = no `CustomFoldRegion` present (standard/virtual fold handles provide gutter `-` icons).
   - **Collapsed state** = `foldingModel.addCustomLinesFolding(startLine, endLine, renderer)`.
   - **Expanding a card** = `foldingModel.removeFoldRegion(customRegion)` inside `runBatchFoldingOperation`.
2. **Coordinate space for card hit-testing (`EditorPainter` viewport shift).**
   - `EditorPainter` applies a viewport `myYShift` to `targetRegion` during `paint()`.
   - Always record clickable sub-region bounds **relative to `(targetRegion.x, targetRegion.y)`**, and hit-test against `(point.x - region.location.x, point.y - region.location.y)`. Never store raw `targetRegion` coordinates for mouse hit-testing.
3. **Modal Settings dialog `ModalityState`.**
   - Inside `SemanticUnderstandingConfigurable` (or any modal dialog), always pass `ModalityState.stateForComponent(component)` to `ApplicationManager.getApplication().invokeLater({ ... }, modalityState)`. Plain `invokeLater` defaults to `ModalityState.nonModal()` and deadlocks until Settings is closed.
4. **Listener registration.**
   - `EditorFactoryListener` is **not** a `plugin.xml` `<extensions>` point. Register it programmatically in `SemanticUnderstandingStartupActivity` (`<postStartupActivity>`).
5. **Rust PSI & uncommitted documents.**
   - In RustRover PSI, `///` outer doc comments and `#[...]` attributes are children *inside* `RsFunction` / `RsImplItem` `textRange`.
   - Call `PsiDocumentManager.getInstance(project).commitDocument(document)` when uncommitted before extracting PSI blocks.
6. **LLM HTTP & security rules.**
   - Keep `HttpClient.Version.HTTP_1_1` in `LlmClient` to avoid `h2c` upgrade stalls on local servers (Ollama, LM Studio).
   - OpenCode Go endpoints (`OPENCODE_GO` / `opencode.ai`) require the `x-opencode-session` header.
   - **Never** persist API keys in XML, JSON, logs, or repo files — always use `LlmCredentialStore` (`PasswordSafe`).

---

## 3. Development & Testing Workflow

```bash
# Compile and run all unit tests across :core and active language modules
./gradlew test --console=plain

# Launch RustRover sandbox with the plugin loaded
./gradlew runIde
```

### Coding Expectations
- Keep pure logic (parsing, hashing, prompt formatting, JSON serialization, header splitting) decoupled from heavy IDE fixtures so it can be unit-tested fast in `./gradlew test`.
- Write JUnit 4 tests for all new pure helpers and features.
- Include KDoc docstrings on public classes and functions.
- Use **Conventional Commits** (`feat(...)`, `fix(...)`, `refactor(...)`, `docs(...)`, `chore(...)`).
- Never commit `.intellijPlatform/`, `build/`, `.idea/`, or API keys (e.g., `docs/opencode.key`).
