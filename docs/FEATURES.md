# Semantic Understanding — Feature Specification

An **understanding-first** plugin for JetBrains IDEs and VS Code, designed to reduce cognitive load when reading, navigating, and documenting complex or unfamiliar code.

Sections 1–6 describe the original Rust-first design; section 7 its extension to further languages and providers; section 8 how VS Code realizes the same features with different means. Everything described here is implemented unless marked otherwise.

---

## 1. Virtual Semantic Blocks (Scope-Free Organization)

In Rust, adding `{ ... }` blocks for visual grouping alters variable lifetimes and RAII drop order. Virtual Semantic Blocks provide nestable, foldable logical steps using comments alone.

### 1.1 Comment Syntax
- **Primary syntax:**
  ```rust
  // @step: Validate & normalize incoming header
  // Checks protocol version, required auth headers, and normalizes keys.
  let version = parse_version(&req)?;
  // @end
  ```
  - Optional category hint: `// @step(kind): <summary>` (e.g., `validation`, `io`, `error`, `transform`) to drive card color-coding.
  - **Hover description:** Any immediately contiguous `//` lines (or explicit `// @desc:` lines) directly beneath `// @step:` are parsed as the block's detailed multi-line description.
- **Compatibility mode (optional setting):** Standard JetBrains `// region <desc>` / `// endregion` comments can also be recognized as virtual semantic blocks.

### 1.2 Nesting & Folding Behavior
- `SemanticBlockParser` scans the comments of a file and pairs open/close markers using a stack, supporting arbitrary nesting inside functions and blocks.
- Progressive folding: a large function can be collapsed into high-level `@step` bars first, then individual steps expanded on demand.
- **Default state on file open:** New files open with `@step` blocks expanded; which blocks are collapsed is remembered per file across IDE sessions. Blocks that a syntax error hides when the file is opened are collapsed once they are found again, unless the cursor is in them or they were edited in the meantime.

---

## 2. Semantic Block Folding Cards & AI-Assisted Documentation

Replaces plain `{...}` fold placeholders with rich, color-coded summary cards and interactive documentation actions.

### 2.1 Target Constructs
Custom semantic folding cards apply to:
- **Virtual Semantic Blocks:** `// @step:` / `// region`
- **Key Rust PSI Blocks:** `fn`, `impl`, `match`, `if` / `else`, `loop` / `for` / `while`, and closures (via RustRover's PSI AST).

### 2.2 Card Rendering & Hover Details
- Implemented via `CustomFoldRegionRenderer`:
  - Renders a solid, rounded, color-coded bar spanning the editor/card width.
  - Color-coded by semantic kind / PSI type (e.g., functions/impls, control-flow branches, loops, virtual `@step` blocks).
  - Displays the one-line summary in high-contrast text, plus subtle metadata (e.g., line count).
- **Hover popup:** `EditorMouseMotionListener` + `JBPopupFactory` / `HintManager` displays the multi-line description (from `///` doc comments or contiguous `@step` comment lines) when hovering over a collapsed card.
- **Collapsing with the arrow in the gutter:** The arrow next to the first line of a block collapses the whole block into its card, also where the IDE or a language server folds only a part of it, such as one branch of `if ... else` or `try ... catch`, or the comments below a `@step` marker. Folds that the IDE collapses on its own, such as one-line methods, do not become cards. A line has only one arrow: behind the closing bracket of a preceding block, as in `} catch (...) {`, it may be the one of that block.
- **Hidden code stays safe:** Navigating to code inside of a card expands it. In JetBrains IDEs, a key that would delete or change code hidden by a card only expands the card when pressed for the first time. Commenting is the exception: as with the IDE's own folds, it applies to the hidden code at once, which is visible afterwards.
- Cards and the comment pane appear only in editors for writing code, not in comparisons, previews, or consoles.

### 2.3 Unannotated Block Workflow
When a foldable Rust PSI block has no `///` doc comment or `@step` description, the card/header surfaces two inline actions:
1. **"Add yourself"**
   - Inserts the appropriate comment template (`/// ` for declarations, `// ` for other blocks) at the exact target position and moves the editor cursor there for immediate typing.
2. **"Generate"** *(when an LLM connection is configured in Settings)*
   - Sends the block's code + surrounding lines to the configured model.
   - Writes the generated summary and description **directly into the Rust source file** as comments of the same form via `WriteCommandAction` (undoable with `Ctrl+Z` / `Cmd+Z`), also if the file was renamed in the meantime.
3. **"Add model here"** *(fallback when no model is configured)*
   - Replaces the "Generate" button and opens the plugin's **Settings** page directly (in VS Code, the setup wizard) so the user can configure a model connection.

A block that begins behind other code, such as `} catch (...) {`, `#else`, or a second callback, is described by the comment at the beginning of its body, unless another block starts directly below that comment: a comment only ever describes one block, so a blank line is added where a new description would otherwise end up directly above another block or comment.

A new description, like the `@step` marker above collected lines, goes above tool directives that apply to the code below them, such as `// eslint-disable-next-line`, `//noinspection`, or `# pylint: disable-next=...`, so that they keep their effect; directives for a whole file or a range of lines, such as `// clang-format off`, stay above the description.

Where no comment is possible (inside of a string or behind a line-continuation backslash) or it would describe other code (the block begins on a line that belongs to another block or closes one, and its body has no line of its own for a comment), adding or generating a description is refused with a message, before anything is sent to a model.

### 2.4 Global Fold Controls (Bottom Toolbar / Status Bar)
- **"Collapse All" button:** Placed at the bottom of the screen/editor (e.g., editor bottom bar or status bar widget) to collapse all semantic blocks (both Virtual Semantic Blocks and Rust PSI blocks) into their description boxes/cards in one click.
- **"Expand All" button:** Placed alongside "Collapse All" at the bottom of the screen/editor to expand all collapsed semantic blocks back to full code.
- **Commands:** Both are also available as commands, which can be given shortcuts: in the *Folding* menu and *Find Action* (JetBrains), and in the command palette (VS Code).
- **"Collapse Unchanged Code" command:** Next to them, for reviewing what somebody else has changed, such as an AI agent. Acts once on the active editor: changed blocks and everything around them stay open, all others become cards.
  - **Compared with:** the last commit, including edits that are not saved yet. If the file was not touched since, with the last commit shared with the main branch (the one `origin` names as such, else `main` or `master`), as the changes may already have been committed. The message always says which one it was: with a single edit of one's own, the changes committed on the branch are not shown anymore.
  - **What counts as a change:** a block that was not there before with the same lines, comments, and annotations. So a deleted annotation counts, although no line is left to show it. White space around the code does not count, except in Python and inside of multi-line strings. A block that was only moved is unchanged at its new place, while the code around it is open.
  - **What stays visible:** undescribed blocks of up to five lines that are no functions or types, as their cards would say less than their code. Folds of the IDE or of a language server that hide a change are opened, others are left alone.
  - **Message:** tells how many blocks have changed, and what nothing in the editor can show: the names of functions and types that were removed, and whether other blocks were moved or removed. Each former block is looked for at its place, so that a deleted check is not made up for by a new one elsewhere. Or the message tells why nothing can be compared, for example because the file is new. If the user has gone on to another file before git has answered, nothing happens.
  - **Way back:** running it again without changing the text or a card in between brings the former cards back. Looking into a card does not lose them; *Collapse All*, *Expand All*, and closing the file do.
  - **Known limits:** files in Git LFS and symbolic links count as changed as a whole. Renames are only followed if the file was renamed in the editor; otherwise it counts as new. Functions on a single line are no blocks, so that the message does not name those that were removed. While the code cannot be parsed, some names may be missing or wrong. In VS Code, `editor.foldingImportsByDefault` may hide a changed import if the language server starts only after the command.

### 2.5 Drag-and-Drop Block Reordering
- **Drag handle on block cards:** Each folded semantic block card renders a subtle drag-and-drop grip handle (e.g., `⋮⋮` on the left side of the card).
- **Atomic whole-block move:** Dragging the handle shows a target line insertion indicator and moves the entire block (including its leading `///`/`//` comments, `@step`/`@end` markers, and full body) to the drop location in a single undoable `WriteCommandAction` (adjusting indentation if needed), together with other comments and annotations directly above it. The blank lines that separate it from its neighbours go along.
- **Correct code or no move:** A block is only dropped between whole statements, members, list items, or JSX elements, exchanging the separators of a list where needed; any other drop is refused with a hint naming the reason.

---

## 3. Split-View Line Comments

Separates inline commentary from code lines so long comments never push the main editor's horizontal scrollbar.

### 3.1 Layout & Synchronization
- **Companion pane:** A height-aligned right-side editor/panel docked alongside the main Rust editor, with its own independent horizontal scrollbar.
- **Real-time Y-coordinate alignment:**
  - Maps each line dynamically using `editor.logicalPositionToXY(LogicalPosition(line, 0)).y` rather than fixed line-height multiplication (accounting for soft wraps, folded blocks, and variable-height RustRover inlays such as type hints).
  - Subscribes to `ScrollingModel.addVisibleAreaListener`, `FoldingModel.addListener`, and `InlayModel.addListener`.

### 3.2 Comment Extraction & Editability
- **Extracted comments:** Trailing inline `// ...` comments at the end of code lines are visually collapsed in the main editor (e.g., folded to empty or a subtle `💬` marker) and displayed in the right pane.
- **Optional toggle:** Include standalone `//` comment lines in the split pane.
- **Excluded by default:** `///` doc comments and `// @step:` / `// @end` markers remain in the main editor.
- **Bidirectional editing:** Adding, editing, or deleting a comment in the pane updates the underlying Rust `Document` via `WriteCommandAction` when `Enter` is pressed or the text field loses the focus, preserving standard IDE undo/redo. An edit follows its line while the file changes; if the comment was changed or its line removed in the meantime, nothing is overwritten and the typed text is offered for copying. A comment unfolded in the code stays unfolded until the caret leaves its line.
- **Activation:** Toggled per editor from the status bar or by command; the state is remembered per file.

---

## 4. Complementary Comprehension Aids

### 4.1 Exit-Point / Early-Return Gutter Markers
- Scans Rust PSI for early exit constructs (`?` error propagation, `return`, `break`, `continue`).
- Renders distinct, scannable gutter icons/markers on lines containing early exits so control-flow exits are immediately visible without scanning nested blocks.

### 4.2 Progressive "Fade Unrelated Code" Mode
- **Activation:** Toggled via keyboard shortcut (`Ctrl+Alt+Shift+O`) or the status bar.
- **Behavior:** When hovering over or placing the caret on a variable, parameter, or semantic block, lines that do not reference or belong to that symbol/block are gently dimmed (reduced opacity/contrast), making data and control dependencies stand out.

---

## 5. Settings, Persistence & Security

- **Plugin Settings (`Settings | Tools | Semantic Understanding`):**
  - **Model Connections:** Add/manage local models (e.g., Ollama, LM Studio, OpenAI-compatible local endpoints) or cloud LLM providers (base URL, model ID, API key).
  - **Credential Security:** API keys are stored exclusively via IntelliJ's `PasswordSafe` (never in plain-text XML or project files), each for the server it was entered for (scheme, host, and port), so that no other server ever receives it.
  - **Syntax & Visuals:** Toggle `// region` compatibility, configure card color palette, and set Split-View standalone-comment inclusion.
- **Per-File State:** Remember fold states and Split-View toggle per file/IDE session, also after files or folders were renamed or moved in the editor.
- **Verified Descriptions:** The code a description was last verified against is recorded when the file is saved and merged with what others added to `semantic-hashes.json`; descriptions never verified are judged by `git blame`, which only runs in trusted projects, and only for the files that belong to them; the same applies to reading former versions of files. Both follow files and folders renamed or moved in the editor. An outdated description does not become verified because its block was moved or formatted. Blocks that share their name and description are told apart by their code, so adding, removing, or reordering one of them does not affect the others. A generated description is recorded for the code the model was shown, so that changes made while waiting for the answer make it outdated. Formatting and comments, including the docstrings of nested Python definitions, do not count as changes of the code. `git blame` only sees lines that are there: code that was merely removed or commented out since outdates a description only if it was verified before.
- **Show what changed:** *Show Changes Since Description Was Verified* compares an outdated block with the code its description was about, in the IDE's own comparison: on the left the file with the former code of this block, on the right the file itself, which can be edited there. Other changes of the file are not marked. Offered for outdated blocks in the context menu and *Find Action* (JetBrains), and in the hover of the card and the *Semantic Blocks* view (VS Code). The command palette of VS Code always lists it, and a message tells if the block at the cursor is not outdated.
  - **Marking as accurate:** a check icon in the toolbar of the comparison does it for the compared block, wherever the cursor is. If a block with the same name and description was added or removed in the meantime, nobody can tell which one was compared, so a message asks to compare it again.
  - **Which code that is:** the code the description was last verified against, or, if it never was, the code of the commit in which the description was written. The title tells where it was found.
  - **Where it is looked for:** first among copies on this computer, then in the history of the file, also under its former names. The versions around the time at which the description was verified come first. After 10 seconds, no further versions are read, and the search can be cancelled at any time.
  - **Copies on this computer:** without them, code that was never committed would be lost with the first edit. The code of a block is copied when it stops matching its description, when the description is marked as accurate, and when a model has described it. At most 500 blocks per project are kept, each of up to 100,000 characters, in the data directory of the IDE or VS Code's storage for the workspace, never in the project itself. JetBrains IDEs start anew with each major version.
  - **No guesses:** if the code cannot be found, a message says why. If only the formatting or comments have changed, it says that and offers to mark the description as accurate.
  - **Known limits:**
    - There is no copy if a program changes a file that is not open in the editor, unless its description was marked as accurate or written by a model, and none for files outside of the project or workspace.
    - After a rebase, the verified version may no longer be part of the history. In a partial clone, only versions that were downloaded are found.
    - Blocks with the same name and description are told apart by their order. If one of them is added or removed at the same time as another one is changed, for example by an agent or while the file is closed, the former code may be that of the wrong one.
    - A function that is renamed keeps its verified code if it is open in the editor. Otherwise it counts as never verified, so that the comparison shows the code of the commit in which it was described.
    - If a new function is inserted above one with the same description, Git may take the description of the new one for that of the other, and the comparison shows the other one's code.
    - Edits outside of the block show up as differences until the comparison is opened again.

---

## 6. Phased Implementation Roadmap

### Phase 1: Virtual Semantic Blocks & Basic Cards
- Implement `@step` / `@end` (and optional `region` / `endregion`) comment parser and fold handles.
- Implement `CustomFoldRegionRenderer` for color-coded summary cards and hover popups for multi-line descriptions.
- Add **"Collapse All"** and **"Expand All"** buttons at the bottom of the screen/editor.
- Unit tests for comment pairing, nesting, and description extraction.

### Phase 2: Rust PSI Folding Cards & "Add yourself"
- Extend folding to Rust PSI blocks (`fn`, `impl`, `match`, `if`, `loop`, closures) via `com.jetbrains.rust`.
- Implement interactive card/inlay actions: **"Add yourself"** (comment insertion + caret placement).

### Phase 3: Settings, LLM Integration & "Generate"
- Build `Configurable` settings UI + `PasswordSafe` credential storage for local and cloud LLM providers.
- Implement **"Generate"** (context extraction + async LLM call + `WriteCommandAction` comment insertion) and **"Add model here"** settings redirect.

### Phase 4: Split-View Line Comments
- Implement the docked companion editor/pane, trailing `//` comment folding in the main editor, real-time Y-coordinate synchronization (`VisibleAreaListener`, `FoldingModel`, `InlayModel`), and bidirectional `WriteCommandAction` editing.

### Phase 5: Comprehension & Editing Aids
- Implement **Exit-Point Gutter Markers** (`LineMarkerProvider` / gutter renderer for `?`, `return`, `break`, `continue`).
- Implement **Progressive "Fade Unrelated Code" Mode** (editor highlighter / range dimming driven by Rust PSI reference resolution).
- Implement **Drag-and-Drop Block Reordering** via a grip handle on collapsed semantic block cards (moving the entire block and its comments atomically via `WriteCommandAction`).

---

## 7. Extended Language & Provider Support
- **Two-Line Header Cards:** Render structural blocks such as functions, structs/classes, and `impl` blocks as 2-line-high cards showing both the declaration header/signature and the semantic summary.
- **Annotation Icons on Block Cards:** Display compact icons on folded semantic block cards representing annotations/decorators/attributes relevant to that block (e.g., `@Transactional`, `@Async`, `@lru_cache`, `@Composable`, `#[test]`, or side-effect markers) so behavioral metadata stays visible without cluttering the card text.
- **Provider Setup Wizards:** Add guided setup wizards in Settings for the most common local and cloud LLM providers (e.g., Ollama, LM Studio, OpenAI, Anthropic, Google Gemini) with automatic model discovery.
- **Multi-Language & Cross-IDE Expansion:** Support additional languages across JetBrains IDEs (CLion, IntelliJ IDEA, PyCharm, WebStorm), and VS Code.
  - **C++ note:** CLion's default (Nova) engine offers no C++ PSI to plugins, so the C++ module scans source text. It works in every JetBrains IDE and is shared with the VS Code extension.
  - **Core Generalizations:**
    - Generalize `CommentTemplate` and `SemanticBlockParser` for language-aware comment syntax (`//`, `#`, `/** ... */`, `{/* ... */}`, and inside-body insertion for Python docstrings).
    - Add optional metadata `badges: List<String>` on `SemanticBlock` to surface annotations, dispatchers, or dependency arrays without exploding `SemanticBlockKind`.
    - Add new `SemanticBlockKind` values: `ASYNC`, `RESOURCE` (RAII / `with` / `try-with-resources`), `TYPE` (`class` / `interface` / `type`), `PREPROCESSOR`, and `DSL`.
    - Introduce a `SemanticLanguageSupport` SPI registered via `<depends optional="true" config-file="...">` in `plugin.xml` to replace direct `RustPsiBlockExtractor` calls.
  - **C++:**
    - Recognize intentional bare RAII/lock-guard `{ ... }` blocks as `RESOURCE` / `SCOPE` cards (alongside scope-free `// @step` / `// @end`).
    - Resolve Doxygen comments (`///`, `/** */`) from header files (`.h`/`.hpp`) onto `.cpp` definitions.
    - Fold preprocessor branches (`#ifdef` / `#if` / `#else` / `#endif`) into labeled `PREPROCESSOR` cards.
    - Absorb/summarize multi-line `template <...> requires (...)` and SFINAE headers.
    - Exit-point gutter markers for `throw`, `co_return`, `co_await`, `goto`, and early-return macros (e.g., `RETURN_IF_ERROR(...)`).
  - **Kotlin:**
    - Fold multi-line scope functions (`let`, `apply`, `run`, `also`, `with`, `runCatching`) and trailing-lambda DSLs (Compose, Ktor, Gradle) into `DSL` / `FLOW` cards.
    - Surface coroutine builders and context switches (`launch`, `async`, `coroutineScope`, `flow { ... }`, `withContext(Dispatchers.IO)`) as `ASYNC` / `IO` cards with dispatcher/scope badges.
    - Exit-point gutter markers for Elvis early exits (`?: return`, `?: throw`) and labeled jumps (`return@forEach`, `break@outer`).
    - Dedicated cards for `init` blocks, `companion object`, and multi-line `by lazy { ... }` delegates.
    - KDoc (`/** ... */`) absorption and hover rendering for `@param`, `@return`, `@throws`.
  - **Java:**
    - Absorb annotation stacks (`@Transactional`, `@PreAuthorize`, `@Async`, `@Cacheable`) into cards with badges/icons, and place inserted Javadoc **above** the annotation stack.
    - Fold multi-line `.stream()...collect(...)` pipelines and anonymous inner classes as `TRANSFORM` / `CLOSURE` cards.
    - Treat `try-with-resources` and multi-catch blocks as `RESOURCE` / `ERROR` cards with managed resource summaries on hover.
    - Cards for `static { ... }` initializers and pattern-matching `switch` expressions (`FLOW`).
    - Exit-point gutter markers for `throw` (checked vs. unchecked), `return`, labeled `break`/`continue`, and `finally` blocks.
  - **Python:**
    - Read inner docstrings (`"""..."""`) from the first statement inside `def`/`class`, and insert generated/`+ Add yourself` docstrings inside the body below the signature. Module docstrings are not shown, because no card stands for a whole file.
    - Indentation-aware `# @step` / `# @end` blocks and drag-and-drop normalization.
    - Treat `with` / `async with` context managers as `RESOURCE` / `SCOPE` cards.
    - Surface decorators (`@dataclass`, `@lru_cache`, `@app.route`, `@pytest.fixture`) as badges/icons on folded cards.
    - Distinct exit/suspension gutter markers for `yield` / `yield from` alongside `return`, `raise`, and `await`.
    - Explicit labels for `try ... except ... else ... finally` (`else (no exception)`) and `for ... else` (`else (no break)`).
    - Fold multi-line list/dict/set comprehensions as `TRANSFORM` cards.
  - **TypeScript / JavaScript:**
    - Classify named arrow functions assigned to `const`/`let` as `FUNCTION` (not `CLOSURE`) and attach JSDoc from above the declaration.
    - React/JSX/TSX support: fold `useEffect`/`useMemo`/`useCallback` with dependency-array badges, use `{/* @step: ... */}` / `{/* @end */}` inside JSX, and fold conditional JSX blocks as `FLOW` cards.
    - Fold `.then().catch().finally()` chains and `Promise.all([...])` blocks as `ASYNC` / `TRANSFORM` cards; gutter markers for `await`, `throw`, and `Promise.reject`.
    - Allow folding large multi-line object literals/configs/schemas (Redux slices, Zod schemas, route tables).
    - Fold complex `type`, `interface`, conditional, and mapped types as `TYPE` cards with JSDoc summaries.

---

## 8. VS Code Variant

Both variants extract the same blocks, labels, exit points, comments, and content hashes; shared golden files in `testdata/parity/` enforce that. The editor integration differs where VS Code's extension API does:

| Feature | JetBrains | VS Code |
| --- | --- | --- |
| Collapsed cards | Custom fold regions painted by the plugin | A regular fold that leaves one line per card row visible, painted over with the card; not available in comparisons |
| Result of *Collapse Unchanged Code* | Balloon at the top of the editor | Status bar, and a notification if something was removed or moved, or if there is nothing to compare |
| Card buttons (edit, AI, mark accurate) | Icons on the card | Links in the card's hover, commands, and the *Semantic Blocks* view |
| Keys changing code hidden by a card | The first press only expands the card | The change is made at once and expands the card, since extensions cannot intercept keys |
| Drag-and-drop reordering | Grip handle on the card | Dragging in the *Semantic Blocks* view, plus *Move Block Up/Down* commands; refused with a message where it would split a statement or put code where its kind does not belong |
| Comment pane | One docked inside of each editor, aligned per pixel | A single panel beside the code that follows the active editor, aligned per line; text being typed is saved when it is closed or hidden, and offered again in the next session if the window was closed |
| Fade Unrelated Code | Dims all open editors; follows the mouse | Dims the active editor; follows VS Code's hover requests |
| Sending code to a model | On request | On request, after confirming each remote server once; never in untrusted workspaces |
| *Show Changes Since Description Was Verified* | A new tab each time; the check icon is disabled once the description is verified | One tab per block; the check icon disappears. Indentation is not compared unless `diffEditor.ignoreTrimWhitespace` is off, as in Python, so a message says if nothing else has changed |
| Verified descriptions | `.idea/semantic-hashes.json` | `.vscode/semantic-hashes.json` (same format) |
| API keys | IDE password safe | VS Code secret storage |
