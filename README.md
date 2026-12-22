# Semantic Understanding

**Read code at the level of intent, not syntax.**

**Semantic Understanding** is a JetBrains IDE plugin (supporting **RustRover** and **IntelliJ IDEA**) that turns comments, functions, classes, and logical steps into clean, color-coded summary cards—and lets you move cluttered inline comments into a height-aligned side pane.

Whether you are navigating unfamiliar code, reviewing AI-generated changes, or revisiting your own code weeks later, Semantic Understanding helps you grasp *what* the code does before diving into *how* it does it.

---

## Core Features

### 1. Semantic Summary Cards & Virtual Blocks
Standard IDE folding collapses code into an opaque `{...}`. Semantic Understanding replaces collapsed blocks with readable, color-coded cards that absorb their leading comments (`///`, `/** ... */`, or `//`) so there is no visual clutter.

- **Two-line structural cards** keep function, class, struct, interface, and `impl` signatures—with highlighted symbol names—visible on line 1 while showing the intent summary on line 2.
- **Virtual `@step` / `@end` blocks** let you group logical phases inside long functions using comments alone, with zero impact on variable scopes or Rust lifetimes.

| Unfolded | Folded |
| --- | --- |
| ![Unfolded code block with leading comment](docs/media/unfolded.png) | ![Folded semantic card showing the comment as its summary](docs/media/folded.png) |

---

### 2. AI Summaries & Stale-Description Detection
Don't want to write every summary by hand—or worried comments will rot when the code changes?

- **One-click AI generation:** Click the AI icon on any unannotated card (or right-click highlighted code → **Collect as Semantic Block with AI**) to generate a concise summary and hover description in the background using **OpenCode Go**, **Ollama / LM Studio**, **OpenAI-compatible**, **Anthropic**, or **Google Gemini** models.
- **Automatic staleness tracking:** Every annotated block is tracked via normalized code hashes (stored in `.idea/semantic-hashes.json`, ignoring formatting changes and line shifts) with an automatic `git blame` fallback. Potentially outdated cards display an **amber dot** on the left; click it to verify the description and turn it **green**.

| AI Summary Generation | Stale-Description Warning |
| --- | --- |
| ![Unannotated collapsed card with AI generation and quick-edit buttons](docs/media/new_box.png) | ![Collapsed card showing an amber stale-comment warning dot](docs/media/stale_comment_warning.png) |

---

### 3. Split-View Line Comments
Keep your code clean without losing inline explanations. Toggle **Split Comments** from the bottom status bar to dock a resizable, height-aligned comment pane to the right of your editor.

- Trailing `//` comments collapse to a subtle `💬` indicator (or hide completely) in the main editor while staying pixel-aligned to their exact code lines—even across 2-line folded cards, soft wraps, and inlays.
- Scroll long comments horizontally without moving your code, click any comment to edit it in place, or double-click an empty row to add a new comment (fully undoable with `Ctrl+Z` / `Cmd+Z`).

![Split-View Line Comments pane aligned beside the main code editor](docs/media/comment_pane.png)

---

## Installation

### Option 1: Build & Install from Disk (Recommended)
Requires **Java 21+** (or Gradle will auto-provision a JDK 21 toolchain via `./gradlew`).

1. Clone the repository and build the plugin ZIP:
   ```bash
   git clone https://github.com/your-username/semantic-understanding-plugin.git
   cd semantic-understanding-plugin
   ./gradlew buildPlugin
   ```
2. Open **RustRover** or **IntelliJ IDEA** (`2026.1+`).
3. Go to **Settings / Preferences → Plugins → ⚙️ → Install Plugin from Disk...**
4. Select the generated archive in `build/distributions/semantic-understanding-plugin-*.zip` and restart the IDE.

### Option 2: Try Immediately in a Sandbox IDE
Launch a pre-configured test IDE with the plugin already installed:

```bash
# Launch RustRover 2026.1 sandbox
./gradlew runIde

# Launch IntelliJ IDEA 2026.1 sandbox
./gradlew runIntelliJ
```

### Optional: Configure an AI Provider
Open **Settings / Preferences → Tools → Semantic Understanding** to connect **OpenCode Go** (with one-click CLI/env key import and live model fetching), a local model (**Ollama** / **LM Studio**), **Anthropic**, or **Google Gemini**. API keys are stored securely in IntelliJ's `PasswordSafe`.

---

## Detailed Feature List & Language Support

### Highlights
- **Semantic Folding Cards:** Single-line cards for control flow (including multi-line `match` arms, `when` branches, and `switch` arrow rules), loops, closures, and `@step` blocks; two-line cards with highlighted symbol names for functions, methods, classes, structs, enums, traits, interfaces, and `impl` blocks.
- **Custom Annotation & Attribute Icons:** Displays 21 custom vector SVG icons on folded cards for common Rust `#[...]` attributes (`#[test]`, `#[derive]`, `#[cfg]`, `#[tokio::main]`, `#[inline]`, `#[repr]`, etc.) and Java/Kotlin `@...` annotations (`@Override`, `@Transactional`, `@PreAuthorize`, `@Service`, `@Cacheable`, `@Composable`, `@NotNull`, etc.). Hover any icon to see the full un-truncated annotation, or switch between **Icons**, **Text badges**, and **Hidden** in Settings.
- **Drag-and-Drop Block Reordering:** Grab the `⋮⋮` grip handle on any collapsed card to drag and reorder the entire block (together with its comments and `@step`/`@end` markers) in a single undoable `Ctrl+Z` step, with live drop-line snapping, auto-scroll, and automatic indentation adjustment.
- **Hover Details & Quick Edit:** Hover any collapsed card to read its full multi-line description. Click the pencil icon on any card to jump directly to its comment (or insert a `///` / `/** ... */` / `//` template if none exists yet).
- **Right-Click Collect Actions:** Highlight any lines → **Collect as Semantic Block** (inserts `@step:` / `@end` and focuses the cursor) or **Collect as Semantic Block with AI**.
- **Global Controls:** Bottom status bar provides **Collapse All**, **Expand All**, and **Split Comments** toggles.
- **Per-File Persistence:** Both folded/unfolded block states (surviving line shifts across sessions) and Split-View state/pane width are remembered per file across IDE restarts.

### Feature Matrix

Legend: **✅** Supported · **❌** Not applicable / not intended · **TBA** Planned (on the roadmap)

| Feature | Rust | Java | Kotlin | C++ | Python | TypeScript / JS |
| --- | :---: | :---: | :---: | :---: | :---: | :---: |
| Structural PSI cards (functions, classes/structs, interfaces/traits) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Two-line cards with highlighted symbol names | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Control-flow, `match`/`when`/`switch` cases, loop & closure folding | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Custom SVG annotation / attribute icons & hover tooltips | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Drag-and-drop block reordering (`⋮⋮` grip handle + auto-indent) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Persistent fold/unfold state across IDE restarts | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Virtual semantic blocks (`@step` / `@end`, `region` / `endregion`) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Right-click **Collect as Semantic Block** (Manual & AI) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Native doc-comment integration (`///`, JavaDoc, KDoc, docstrings) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| AI-assisted summary generation (OpenCode Go, Local, Cloud) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Hybrid stale-description detection (hashes + `git blame`) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Split-View Line Comments (height-aligned + bidirectional edit) | ✅ | ✅ | ✅ | TBA | TBA | TBA |
| Rust `impl` / `match` & raw-string/lifetime-aware comment parsing | ✅ | ❌ | ❌ | ❌ | ❌ | ❌ |
| C/C++ preprocessor (`#ifdef` / `#region`) semantic blocks | ❌ | ❌ | ❌ | TBA | ❌ | ❌ |
| Exit-point gutter markers (`?`, `return`, `break`, `continue`) | TBA | TBA | TBA | TBA | TBA | TBA |
| Fade Unrelated Code focus mode | TBA | TBA | TBA | TBA | TBA | TBA |

See [docs/FEATURES.md](docs/FEATURES.md) for the full design specification and roadmap.

---

## How to Contribute

Contributions, bug reports, and new language modules are very welcome!

The codebase is organized into a language-agnostic `:core` module and pluggable `:languages:<lang>` modules (`rust`, `java`, `kotlin` are active; `cpp`, `python`, `tsjs` are scaffolded and ready for PSI extractors).

```bash
# Run all unit tests across :core and active language modules
./gradlew test

# Test in RustRover or IntelliJ IDEA
./gradlew runIde
./gradlew runIntelliJ
```

- Read [CONTRIBUTING.md](CONTRIBUTING.md) for the project layout, coding conventions, and a step-by-step guide to adding a new language module.
- Read [AGENTS.md](AGENTS.md) for IntelliJ Platform invariants and AI coding agent guidelines.

---

## AI Usage

This plugin was developed with intensive use of AI. Depending on the definition it was vibe coded.
It is intended as a helper for me to better understand the code that an AI, a colleague or myself 2 weeks ago wrote. If this plugin is intended for more, it will be tested more and this paragraph will probably change.
