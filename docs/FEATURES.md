# Semantic Understanding Plugin — Feature Specification

An **understanding-first** RustRover plugin designed to reduce cognitive load when reading, navigating, and documenting complex or unfamiliar Rust code.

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
- A `FoldingBuilderEx` scans `PsiComment` elements and pairs open/close markers using a stack, supporting arbitrary nesting inside functions and blocks.
- Progressive folding: a large function can be collapsed into high-level `@step` bars first, then individual steps expanded on demand.
- **Default state on file open:** New files open with `@step` blocks expanded; per-file fold state is persisted across IDE sessions using standard IntelliJ folding state.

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

### 2.3 Unannotated Block Workflow
When a foldable Rust PSI block has no `///` doc comment or `@step` description, the card/header surfaces two inline actions:
1. **"Add yourself"**
   - Inserts the appropriate comment template (`// @step: ` or `/// `) at the exact target position and moves the editor cursor there for immediate typing.
2. **"Generate"** *(when an LLM connection is configured in Settings)*
   - Sends the block's AST/code + surrounding local context to the configured model.
   - Writes the generated summary and description **directly into the Rust source file** as `// @step:` or `///` comments via `WriteCommandAction` (undoable with `Ctrl+Z` / `Cmd+Z`).
3. **"Add model here"** *(fallback when no model is configured)*
   - Replaces the "Generate" button and opens the plugin's **Settings** page directly so the user can configure a model connection.

### 2.4 Global Fold Controls (Bottom Toolbar / Status Bar)
- **"Collapse All" button:** Placed at the bottom of the screen/editor (e.g., editor bottom bar or status bar widget) to collapse all semantic blocks (both Virtual Semantic Blocks and Rust PSI blocks) into their description boxes/cards in one click.
- **"Expand All" button:** Placed alongside "Collapse All" at the bottom of the screen/editor to expand all collapsed semantic blocks back to full code.

### 2.5 Drag-and-Drop Block Reordering *(TODO)*
- **Drag handle on block cards:** Each folded semantic block card renders a subtle drag-and-drop grip handle (e.g., `⋮⋮` on the left side of the card).
- **Atomic whole-block move:** Dragging the handle shows a target line insertion indicator and moves the entire block (including its leading `///`/`//` comments, `@step`/`@end` markers, and full body) to the drop location in a single undoable `WriteCommandAction` (adjusting indentation if needed).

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
- **Bidirectional editing:** Typing, editing, or deleting in the comment pane updates the underlying Rust `Document` in real time via `WriteCommandAction`, preserving standard IDE undo/redo.
- **Activation:** Toggled per-editor or via a global editor toolbar button; per-file state is remembered.

---

## 4. Complementary Comprehension Aids

### 4.1 Exit-Point / Early-Return Gutter Markers
- Scans Rust PSI for early exit constructs (`?` error propagation, `return`, `break`, `continue`).
- Renders distinct, scannable gutter icons/markers on lines containing early exits so control-flow exits are immediately visible without scanning nested blocks.

### 4.2 Progressive "Fade Unrelated Code" Mode
- **Activation:** Toggled via keyboard shortcut or toolbar action.
- **Behavior:** When hovering over or placing the caret on a variable, parameter, or semantic block, lines that do not reference or belong to that symbol/block are gently dimmed (reduced opacity/contrast), making data and control dependencies stand out.

---

## 5. Settings, Persistence & Security

- **Plugin Settings (`Settings | Tools | Semantic Understanding`):**
  - **Model Connections:** Add/manage local models (e.g., Ollama, LM Studio, OpenAI-compatible local endpoints) or cloud LLM providers (base URL, model ID, API key).
  - **Credential Security:** API keys are stored exclusively via IntelliJ's `PasswordSafe` (never in plain-text XML or project files).
  - **Syntax & Visuals:** Toggle `// region` compatibility, configure card color palette, and set Split-View standalone-comment inclusion.
- **Per-File State:** Remember fold states and Split-View toggle per file/IDE session.

---

## 6. Phased Implementation Roadmap

### Phase 1: Virtual Semantic Blocks & Basic Cards
- Implement `@step` / `@end` (and optional `region` / `endregion`) comment parser and `FoldingBuilderEx`.
- Implement `CustomFoldRegionRenderer` for color-coded summary cards and hover popups for multi-line descriptions.
- Add **"Collapse All"** and **"Expand All"** buttons at the bottom of the screen/editor.
- Unit tests for comment pairing, nesting, and description extraction.

### Phase 2: Rust PSI Folding Cards & "Add yourself"
- Extend `FoldingBuilderEx` to Rust PSI blocks (`fn`, `impl`, `match`, `if`, `loop`, closures) via `com.jetbrains.rust`.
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

## 7. Future / Backlog TODOs
- **Two-Line Header Cards:** Render structural blocks such as functions, structs/classes, and `impl` blocks as 2-line-high cards showing both the declaration header/signature and the semantic summary.
- **Annotation Icons on Block Cards:** Display compact icons on folded semantic block cards representing annotations/decorators/attributes relevant to that block (e.g., `@Transactional`, `@Async`, `@lru_cache`, `@Composable`, `#[test]`, or side-effect markers) so behavioral metadata stays visible without cluttering the card text.
- **Provider Setup Wizards:** Add guided setup wizards in Settings for the most common local and cloud LLM providers (e.g., Ollama, LM Studio, OpenAI, Anthropic, Google Gemini) with automatic model discovery.
- **Multi-Language & Cross-IDE Expansion:** Expand support to additional languages across JetBrains IDEs (CLion, IntelliJ IDEA, PyCharm, WebStorm), and explore plugin variants for other IDEs such as VS Code.
  - **Core Generalizations:**
    - Generalize `CommentTemplate` and `SemanticBlockParser` for language-aware comment syntax (`//`, `#`, `/** ... */`, `{/* ... */}`, and inside-body insertion for Python docstrings).
    - Add optional metadata `badges: List<String>` on `SemanticBlock` to surface annotations, dispatchers, or dependency arrays without exploding `SemanticBlockKind`.
    - Add new `SemanticBlockKind` values: `ASYNC`, `RESOURCE` (RAII / `with` / `try-with-resources`), `TYPE` (`class` / `interface` / `type`), `PREPROCESSOR`, and `DSL`.
    - Introduce an IntelliJ `LanguageExtension` SPI registered via `<depends optional="true" config-file="...">` in `plugin.xml` to replace direct `RustPsiBlockExtractor` calls.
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
    - Read inner docstrings (`"""..."""`) from the first statement inside `def`/`class`/module, and insert generated/`+ Add yourself` docstrings inside the body below the signature.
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

