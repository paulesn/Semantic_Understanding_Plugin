# AGENTS.md — AI Coding Agent Guide

Orientation, invariants, and hard-won platform rules for AI coding agents working on **Semantic Understanding**.
The repository holds two implementations of one product; `docs/FEATURES.md` is the specification of both.

---

## 1. Repository Layout

```text
├── jetbrains/          Kotlin plugin for JetBrains IDEs (its own Gradle root)
│   ├── core/           Language-agnostic engine: folding, cards, freshness, LLM, split view, exits, fade
│   ├── languages/      One module per language: rust, java, kotlin, cpp, python, tsjs
│   ├── test-support/   Golden-file harness and plugin.xml access shared by the tests of all modules
│   └── src/            plugin.xml of the composed plugin
├── vscode/             TypeScript extension for VS Code (its own npm package)
│   ├── src/core/       Pure logic, a port of jetbrains/core without IDE dependencies
│   ├── src/languages/  One LanguageSupport per language (tree-sitter; C++ is text-based)
│   ├── src/editor/     Analysis, cards, exit markers, fade, block view, status bar
│   ├── src/split/      Split-view comment pane (webview)
│   ├── src/settings/   Typed settings, provider wizard, LLM service
│   └── test/           unit/ (node:test) and e2e/ (real, headless VS Code)
├── testdata/parity/    Golden files both implementations must satisfy
└── docs/               Specification and screenshots
```

Run Gradle from `jetbrains/` and npm from `vscode/`; there is no build at the root.

---

## 2. Keeping Both Variants in Parity

`testdata/parity/<language>/` pairs a source sample with the blocks, exit points, inline comments, identity keys, and
body hashes expected for it. The JetBrains `*ParityTest` classes and `vscode/test/unit/parity.test.ts` check the same files.

`testdata/parity/moves/` does the same for dragging blocks: `layouts.json` holds more samples, and `<language>.json` tells what
happens when each block is dropped on each other one (`MovedBlocks` describes the format). The rules behind that (`CodeLines`,
`ScopeKinds`, `ScopeLines`, `BlockMovement`) are ported 1:1 to `vscode/src/editor/editing/`; change both together.

`testdata/parity/changes/` holds a file per language and edits to it (`<language>.edits.json`), and `<language>.json` tells which
blocks *Collapse Unchanged Code* finds changed after each (`ChangedSamples` describes the format). `core/changes/` is ported
1:1 to `vscode/src/core/changes/`. When in doubt, a block has to count as changed: nobody looks for a change in a card. What
the editor cannot show, such as a deleted block, has to be in the message. Look for blocks at their place (`hunks`), not by
counting or by name: elsewhere in the file, something similar can always have been added.

`testdata/parity/history/` is written by hand: `log.json` holds output of `git log` and what has to be read from it, `search.json`
which version of a file, which block in it, and which message *Show Changes Since Description Was Verified* comes to
(`fileHistory.test.ts` and `baseline.test.ts` describe the format). `BaselineSearch`, `SearchOutcome`, and `FileLog` are ported 1:1.

When changing what is extracted or how it is labelled:

1. Change the JetBrains extractor, then run `PARITY_UPDATE=1 ./gradlew test` in `jetbrains/`.
2. **Review the diff of the golden files by hand.** An unreviewed golden file freezes a bug into two products.
3. Port the change to `vscode/` until `npm test` passes without touching the golden files again.

Content hashes and identity keys must stay identical in both variants: `.idea/semantic-hashes.json` and
`.vscode/semantic-hashes.json` share one format. A change of the code normalization changes all hashes, so raise
`FORMAT_VERSION` in `SemanticHashStore.kt` and `hashFile.ts` together with it.

---

## 3. JetBrains: Platform Invariants (Do Not Violate)

1. **`CustomFoldRegion` is permanently non-expandable (`shouldNeverExpand = true`).**
   - Never call `customFoldRegion.isExpanded = true` expecting it to unfold — it is a no-op.
   - **Expanded state** = no `CustomFoldRegion` present (standard/virtual fold handles provide gutter `-` icons).
   - **Collapsed state** = `foldingModel.addCustomLinesFolding(startLine, endLine, renderer)`.
   - **Expanding a card** = `foldingModel.removeFoldRegion(customRegion)` inside `runBatchFoldingOperation`.
   - Editor actions of the platform delete such regions or edit the hidden lines unseen. Every action that changes text at the caret needs a `CardGuard` in `plugin.xml`.
   - The platform refuses such a region if an ordinary fold overlaps it, unless that fold lies completely inside of it or extends beyond it on both sides.
   - The gutter shows one arrow per line, that of the shortest fold. The IDE's folds often end elsewhere than the block starting there, so match them with `matchBlockForFold` *and* `matchBlockForArrow`. Tests need the real folds of the language, see `FoldArrows`.
   - The IDE creates some folds collapsed, such as one-line methods. Only folds collapsed by the user become cards that way.
   - Actions of a language plugin can replace the text under a card, such as Move Statement in Python. Match a card with its block by the code, not by the position alone (see `CardMemory`).
   - A handler for pasted text must not swallow text dropped with the mouse: the editor deletes it at its old place even if nothing was inserted.
2. **Coordinate space for card hit-testing (`EditorPainter` viewport shift).**
   - `EditorPainter` applies a viewport `myYShift` to `targetRegion` during `paint()`.
   - Always record clickable sub-region bounds **relative to `(targetRegion.x, targetRegion.y)`**, and hit-test against `(point.x - region.location.x, point.y - region.location.y)`. Never store raw `targetRegion` coordinates for mouse hit-testing.
3. **Modal Settings dialog `ModalityState`.**
   - Inside `SemanticUnderstandingConfigurable` (or any modal dialog), always pass `ModalityState.stateForComponent(component)` to `ApplicationManager.getApplication().invokeLater({ ... }, modalityState)`. Plain `invokeLater` defaults to `ModalityState.nonModal()` and deadlocks until Settings is closed.
4. **No file access on the UI thread.**
   - `extractPsiBlocks` runs on the EDT, where the platform reports file access as an error to the user ("Slow operations are prohibited on EDT"). Read other files in `SemanticLanguageSupport.prepare`, which runs in a background read action.
   - Headless tests do not detect violations; check `idea.log` after `runIde`.
   - Other versions of a file are analyzed as `BlockExtraction.Copy` in a background read action. So `extractPsiBlocks` must neither rely on the UI thread nor on the file being part of the project.
   - Menus and views read the blocks of the latest analysis from `AnalyzedBlocks`, which works on any thread. They never analyze the text themselves.
5. **Listener registration.**
   - `EditorFactoryListener` is **not** a `plugin.xml` `<extensions>` point. Register it programmatically in `SemanticUnderstandingStartupActivity` (`<postStartupActivity>`).
6. **PSI & uncommitted documents.**
   - In RustRover PSI, `///` outer doc comments and `#[...]` attributes are children *inside* `RsFunction` / `RsImplItem` `textRange`. The same holds for Javadoc/KDoc and annotations.
   - Call `PsiDocumentManager.getInstance(project).commitDocument(document)` when uncommitted before extracting PSI blocks.
7. **C++ has no PSI to rely on.** CLion's Nova engine parses out of process, so `languages/cpp` scans source text. Keep `CppLexer`/`CppStructureScanner` free of `com.intellij.*`; they are ported 1:1 to TypeScript.
8. **SDKs.** PyCharm Community no longer exists as of 2026.1: the Python module builds against the unified PyCharm. The TS/JS module builds against IntelliJ IDEA, which bundles the same `JavaScript` plugin as WebStorm.
9. **Comparisons (`DiffManager`).** In the toolbar of a comparison, `CommonDataKeys.EDITOR` is `null`, so an action there has to know its document. Put `CONTEXT_ACTIONS` and `SCROLL_TO_LINE` on the request, but `PLACE` on the chain. The file may have no editor of its own meanwhile, so nobody analyzes edits: call `BlockExtraction.extractCurrent` before relying on the freshness service. Clicks on links in balloons arrive without the lock for reading code: wrap them in `WriteIntentReadAction`.

---

## 4. VS Code: Platform Invariants (Do Not Violate)

1. **There are no custom fold regions.** A card is N real lines left visible by a fold starting at `startLine + N - 1`; their text is hidden by a decoration, and each line shows one horizontal slice of the card's SVG.
2. **Fold state is only observable through `editor.visibleRanges`**, which skips folded lines but covers the visible part only. Keep the last known state for blocks outside of it.
3. **VS Code keeps one folding range per start line**, and the most recently registered provider wins. Language servers register late, so verify after folding and re-register when shadowed. Until then, the user may fold their ranges, which often end before the block (see `matchBlockForArrow`). Take such a fold for a click only if its lines were visible right before: it may also have been scrolled into view, or come from a command.
4. **Folding commands run late.** They wait 200 ms or longer until VS Code has processed the latest folds, so lines computed before may be wrong by then. Wait with `untilFoldsApplied` first, then compute them.
5. **`visibleRanges` is wrong for a moment** after an edit of folded lines (visible lines count as hidden) and in a newly shown editor (its folds and scroll position are not restored yet). Conclude nothing from it until VS Code has reported again.
6. **VS Code never forgets a range that was folded once**, not even after unfolding it or when no provider offers it any more. It blocks folds that cross it until a fold is offered that starts on the same line, or that starts before it and ends inside it (see `FoldingProvider.sweep`).
7. **`src/core` and `src/languages` must not import `vscode`.** That keeps them testable with plain `node --test`.
8. **Normalize line endings.** Analysis runs on `SourceText`, where `\r\n` became `\n`. Convert offsets through `lineAt`/`columnAt`, never apply them to the raw document.
9. **Tree-sitter trees live in WASM memory** and must be `delete()`d when an analysis is superseded.
10. **Provider settings have `application` scope** so that a repository cannot redirect the API key to another host.
11. **Comparisons (`vscode.diff`).** The option `selection` really selects: pass an empty range, or the first key replaces the block. The left side is the active editor when it has the focus. Read `diffEditor` settings with the document, not its URI, as they depend on the language. A button in the title does not tell in which group it was clicked, so show it for the comparison in front only, by a `when` clause with `diffEditorOriginalUri`.

---

## 5. LLM & Security Rules (Both Variants)

- OpenCode Go endpoints (`opencode.ai`) require the `x-opencode-session` header.
- JetBrains: keep `HttpClient.Version.HTTP_1_1` in `LlmClient` to avoid `h2c` upgrade stalls on local servers (Ollama, LM Studio).
- **Never** persist API keys in settings, JSON, logs, or repo files. JetBrains uses `LlmCredentialStore` (`PasswordSafe`), VS Code uses `SecretStorage`.
- No `git` subprocess in untrusted projects or workspaces, nor for files outside of them: `git` runs commands from the repository's own configuration. Start it only through `GitProcess` / `runGit.ts`, for the paths that `gitPathsOf` / `gitPaths` allow. Read former versions of files with `GitObjects` / `objects.ts`: `--filters` and `--textconv` would execute programs, and so would `git diff-tree` and `git log` without `--no-show-signature`. Use `git log` only with `FileLog.ARGUMENTS` / `LOG_ARGUMENTS`: settings of the user can hide versions without any error. VS Code: no LLM requests in untrusted workspaces either.
- Copies of verified code (`CodeCopies`) stay on this computer, outside of the project. Look them up by description and code: many blocks have the same code. Never write code into `semantic-hashes.json`, which is shared.
- API keys belong to an origin (scheme, host, port). Never send a key anywhere else, not even after the user has edited the Base URL.
- Text from a model ends up in source files. Pass it through `DescriptionCommentFormatter` / `descriptionComments.ts`, which keep it from leaving the comment.

---

## 6. Development & Testing Workflow

```bash
# JetBrains: all unit, PSI, and parity tests
cd jetbrains && ./gradlew test --console=plain

# VS Code: type check, unit and parity tests, then integration tests in a headless VS Code
cd vscode && npm install && npm test && npm run test:e2e
```

### Coding Expectations
- Keep pure logic (parsing, hashing, prompt formatting, serialization) decoupled from IDE classes so it can be unit-tested fast.
- Write tests for all new helpers and features: JUnit 4 in `jetbrains/`, `node:test` in `vscode/`.
- Document public classes and functions (KDoc / JSDoc).
- Use **Conventional Commits** (`feat(...)`, `fix(...)`, `refactor(...)`, `docs(...)`, `chore(...)`), with `jetbrains` or `vscode` in the scope when only one variant is affected.
- Never commit `.intellijPlatform/`, `build/`, `.idea/`, `node_modules/`, `dist/`, or API keys (e.g., `docs/opencode.key`).
