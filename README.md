# Semantic Understanding (RustRover Plugin)

An **understanding-first** plugin for JetBrains RustRover designed to reduce cognitive load when reading, navigating, and documenting complex or unfamiliar Rust code.

## Why This Plugin?

Standard IDE folding collapses code into an opaque `{...}` placeholder, forcing you to either remember what a block does or expand it to read the implementation. Meanwhile, in Rust, wrapping logical steps in extra `{ ... }` scopes changes variable lifetimes and RAII drop order.

**Semantic Understanding** solves this by turning comments and Rust syntax blocks into **color-coded semantic summary cards**:
- **Read at the level of intent:** Collapse functions, `impl` blocks, `match`/`if` branches, loops, closures, or comment-delimited `@step` blocks into clean summary cards.
- **No redundant comments:** When a block is folded, its leading `///` or `//` comment is absorbed into the card itself rather than cluttering the editor above it.
- **Zero impact on Rust semantics:** Virtual `@step` / `@end` blocks let you group and nest logical phases inside a function using comments alone.

### Unfolded vs. Folded

| Unfolded | Folded |
| --- | --- |
| ![Unfolded Rust control-flow block with leading comment](docs/media/unfolded.png) | ![Folded semantic FLOW card showing the comment as its summary](docs/media/folded.png) |

---

## Features

### Implemented (Phases 1 & 2)
- **Virtual Semantic Blocks:** Nestable, scope-free blocks using `// @step: <summary>` (or `// @step(kind): <summary>`) ... `// @end`, with optional `// region` / `// endregion` compatibility. Contiguous `//` lines beneath `@step` become the hover description.
- **Rust PSI Folding Cards:** Color-coded `CustomFoldRegionRenderer` summary cards for `fn`, `impl`, `match`, `if`, `loop` / `for` / `while`, and multi-line closures.
- **Hover Descriptions:** Hovering over any collapsed card displays its full multi-line comment or doc description.
- **`+ Add yourself` Action:** Unannotated blocks display a `+ Add yourself` pill on the card; clicking it expands the block, inserts an indented `/// ` or `// ` comment template at the exact target line, and places the caret for immediate typing.
- **Global Fold Controls:** **Collapse All** and **Expand All** buttons in the bottom status bar.

### Roadmap (Phases 3–5)
See [docs/FEATURES.md](docs/FEATURES.md) for the full specification:
- **Phase 3 — AI-Assisted Documentation:** Configure local or cloud LLM connections in Settings (`PasswordSafe`-backed) to enable **Generate** (or **Add model here** when unconfigured) on unannotated blocks.
- **Phase 4 — Split-View Line Comments:** Height-aligned companion comment pane with independent horizontal scroll and bidirectional editing.
- **Phase 5 — Comprehension & Editing Aids:** Exit-point gutter markers (`?`, `return`, `break`, `continue`), toggleable **Fade Unrelated Code** mode, and **Drag-and-Drop Block Reordering** via a grip handle on collapsed cards.

---

## Development

Requirements: Java 21+ (or Gradle toolchain auto-provisioning via `./gradlew`).

```bash
# Run unit tests
./gradlew test

# Launch a RustRover sandbox with the plugin installed
./gradlew runIde
```

## AI Usage

This plugin was developed with intensive use of AI. Depending on the definition it was vibe coded.
It is intented as a helper for me to better understand the code that an AI, an collegue or myself 2 weeks ago wrote. If this plugin is intended for more, it will be tested more and this paragraph will probably change.
