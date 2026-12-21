# Semantic Understanding (JetBrains Plugin)

An **understanding-first** plugin for JetBrains IDEs (built for **RustRover**, with a modular `core/` + `languages/` architecture ready for additional languages) designed to reduce cognitive load when reading, navigating, and documenting complex or unfamiliar code.

## Why This Plugin?

Standard IDE folding collapses code into an opaque `{...}` placeholder, forcing you to either remember what a block does or expand it to read the implementation. Meanwhile, in Rust, wrapping logical steps in extra `{ ... }` scopes changes variable lifetimes and RAII drop order.

**Semantic Understanding** solves this by turning comments and language syntax blocks into **color-coded semantic summary cards**:
- **Read at the level of intent:** Collapse functions, structs, enums, traits, `impl` blocks, `match`/`if` branches, loops, closures, or comment-delimited `@step` blocks into clean summary cards.
- **Keep known names visible:** Structural blocks (`fn`, `struct`, `enum`, `trait`, `impl`) render as **two-line cards** with the declaration header (and highlighted symbol name) on line 1 and the semantic summary on line 2.
- **No redundant comments:** When a block is folded, its leading `///` or `//` comment is absorbed into the card itself rather than cluttering the editor above it.
- **Zero impact on Rust semantics:** Virtual `@step` / `@end` blocks let you group and nest logical phases inside a function using comments alone.

### Unfolded vs. Folded

| Unfolded | Folded |
| --- | --- |
| ![Unfolded Rust control-flow block with leading comment](docs/media/unfolded.png) | ![Folded semantic FLOW card showing the comment as its summary](docs/media/folded.png) |

---

## Features

### Implemented (Phases 1–3)
- **Virtual Semantic Blocks:** Nestable, scope-free blocks using `// @step: <summary>` (or `// @step(kind): <summary>`) ... `// @end`, with optional `// region` / `// endregion` compatibility. Contiguous `//` lines beneath `@step` become the hover description.
- **Right-Click "Collect as Semantic Block" Actions:** Highlight any lines in the editor and choose:
  - **Collect as Semantic Block** — wraps the selection in `@step: ` / `@end` markers and places the caret right where you type the summary.
  - **Collect as Semantic Block with AI** — generates the `@step:` summary and details using your configured LLM (or opens Settings if none is configured yet).
- **Two-Line Structural Cards & Highlighted Names:** `fn`, `struct`, `enum`, `trait`, and `impl` blocks fold into two-line cards showing the declaration header with a highlighted symbol name on line 1 and the summary on line 2. Control-flow (`match`, `if`), loops (`loop`/`for`/`while`), closures, and `@step` blocks render as compact single-line cards.
- **Hover Descriptions & Always-Visible Edit Icon:** Hovering over any collapsed card shows its full multi-line description. Clicking the pencil icon expands the block and jumps to the existing comment for editing—or inserts an indented `/// ` / `// ` template if unannotated.
- **AI-Assisted Generation & Model Settings (`Settings | Tools | Semantic Understanding`):**
  - Unannotated cards show a compact AI Generate icon that calls your configured model in the background, writes the generated comments directly into the source file (undoable with `Ctrl+Z`), and refreshes the collapsed card in place (or opens Settings if no model is configured).
  - Supports **OpenCode Go** (auto-filled endpoint, one-click CLI/env key import, console link, `x-opencode-session` routing, and live **Fetch Models**), **OpenAI-Compatible / Local** (Ollama, LM Studio, OpenAI), **Anthropic**, and **Google Gemini**.
  - API keys are stored securely via IntelliJ's `PasswordSafe`.
- **Hybrid Stale-Description Detection:**
  - Tracks normalized code hashes in `<project>/.idea/semantic-hashes.json` (keyed by file, symbol/kind, and description hash so adding imports or moving blocks never invalidates hashes, and formatting/whitespace changes are ignored).
  - Falls back to async `git blame` when no hash is recorded yet, flagging blocks whose code changed more recently than their comment.
  - Annotated cards display a left-side status dot (**amber** = potentially outdated, **green** = accurate); clicking an amber dot marks the description as accurate and turns it green without expanding the card.
- **Global Fold Controls:** **Collapse All** and **Expand All** buttons in the bottom status bar.

### Roadmap (Phases 4–5 & Backlog)
See [docs/FEATURES.md](docs/FEATURES.md) for the full specification:
- **Phase 4 — Split-View Line Comments:** Height-aligned companion comment pane with independent horizontal scroll and bidirectional editing.
- **Phase 5 — Comprehension & Editing Aids:** Exit-point gutter markers (`?`, `return`, `break`, `continue`), toggleable **Fade Unrelated Code** mode, and **Drag-and-Drop Block Reordering** via a grip handle on collapsed cards.
- **Multi-Language Expansion:** Implement PSI extractors in the scaffolded modules under `languages/` (`cpp`, `java`, `kotlin`, `python`, `tsjs`).

---

## Development & Contributing

Requirements: Java 21+ (or Gradle toolchain auto-provisioning via `./gradlew`).

The project is split into `:core` (language-agnostic UI, folding, freshness tracking, settings, and LLM client) and pluggable `:languages:<lang>` modules (currently `:languages:rust` is active by default).

```bash
# Run unit tests across core and active language modules
./gradlew test

# Launch a RustRover sandbox with the plugin installed
./gradlew runIde
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for architecture details and how to add a new language module, and [AGENTS.md](AGENTS.md) for AI agent guidelines and IntelliJ Platform implementation notes.

## AI Usage

This plugin was developed with intensive use of AI. Depending on the definition it was vibe coded.
It is intented as a helper for me to better understand the code that an AI, an collegue or myself 2 weeks ago wrote. If this plugin is intended for more, it will be tested more and this paragraph will probably change.
