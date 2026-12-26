# Semantic Understanding

**Read code at the level of intent, not syntax.**

**Semantic Understanding** is a plugin for **JetBrains IDEs** (RustRover, IntelliJ IDEA, PyCharm, CLion, WebStorm) and an extension for **VS Code**. It turns comments, functions, classes, and logical steps into clean, color-coded summary cards—and lets you move cluttered inline comments into a height-aligned side pane. It supports Rust, Java, Kotlin, C/C++, Python, and TypeScript/JavaScript.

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

The screenshots on this page show the JetBrains plugin. In VS Code, cards look alike but offer their actions when hovered:

![Collapsed cards of structs and functions in VS Code](docs/media/vscode_cards.png)

---

### 2. AI Summaries & Stale-Description Detection
Don't want to write every summary by hand—or worried comments will rot when the code changes?

- **One-click AI generation:** Click the AI icon on any unannotated card (or right-click highlighted code → **Collect as Semantic Block with AI**) to generate a concise summary and hover description in the background using **Ollama / LM Studio**, **OpenAI**, **Anthropic**, **Google Gemini**, **OpenCode Go**, or any OpenAI-compatible model.
- **Automatic staleness tracking:** Every annotated block is tracked via normalized code hashes (stored in `.idea/` or `.vscode/semantic-hashes.json`, ignoring formatting changes and line shifts) with an automatic `git blame` fallback. Potentially outdated cards display an **amber dot** on the left; click it to verify the description and turn it **green**.
- **See what changed:** **Show Changes Since Description Was Verified** compares an outdated block with the code its description was about. Choose it from the context menu (JetBrains) or the hover of the card (VS Code). It also works for code that was never committed.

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

### 4. Exit Points & Focus Mode
Two aids for following control and data flow through unfamiliar code:

- **Exit-point markers** show in the gutter where control flow leaves early (`return`, `throw`, `?`, `break`, `continue`, `panic!`, `co_return`, ...) or is suspended (`await`, `yield`).
- **Fade Unrelated Code** dims everything that neither references the symbol at the cursor nor belongs to the selected block.

| Exit points | Fade Unrelated Code |
| --- | --- |
| ![Gutter markers on lines with early exits](docs/media/exit_points.png) | ![Only the focused method keeps its colors](docs/media/fade_mode.png) |

---

## Installation

The repository contains two independent projects: [`jetbrains/`](jetbrains/) and [`vscode/`](vscode/).

```bash
git clone https://github.com/paulesn/Semantic_Understanding_Plugin.git
cd Semantic_Understanding_Plugin
```

### JetBrains IDEs (`2026.1+`)
Requires **Java 21+** (or Gradle will auto-provision a JDK 21 toolchain).

1. Build the plugin ZIP:
   ```bash
   cd jetbrains && ./gradlew buildPlugin
   ```
2. Go to **Settings / Preferences → Plugins → ⚙️ → Install Plugin from Disk...**
3. Select `jetbrains/build/distributions/semantic-understanding-plugin-*.zip` and restart the IDE.

To try it in a sandbox IDE instead, run `./gradlew runIde` (RustRover), `runIntelliJ`, `runPyCharm`, `runCLion`, or `runWebStorm`. The first run downloads that IDE.

### VS Code (`1.100+`)
Requires **Node.js 22.18+** to build.

1. Build the extension package:
   ```bash
   cd vscode && npm install && npm run package
   ```
2. In VS Code, run **Extensions: Install from VSIX...** and select `vscode/semantic-understanding-*.vsix`.

### Optional: Configure an AI Provider
Run the setup wizard: **Tools → Set Up AI Provider...** in JetBrains IDEs, or **Semantic Understanding: Set Up AI Provider...** from the VS Code command palette. It detects local servers (**Ollama**, **LM Studio**), supports **OpenAI**, **Anthropic**, **Google Gemini**, **OpenCode Go** (with CLI/env key import), and any OpenAI-compatible endpoint, and lists the available models. API keys are stored in the IDE's password safe or VS Code's secret storage, never in settings files.

---

## Detailed Feature List & Language Support

### Highlights
- **Semantic Folding Cards:** Single-line cards for control flow (including multi-line `match` arms, `when` branches, and `case` clauses), loops, closures, resources, pipelines, and `@step` blocks; two-line cards with highlighted symbol names for functions, methods, classes, structs, enums, traits, interfaces, and `impl` blocks.
- **Custom Annotation & Attribute Icons:** Vector icons for common Rust `#[...]` attributes, Java/Kotlin/TypeScript annotations, Python decorators, C++ `[[...]]` attributes, React hook dependencies, and Kotlin dispatchers. Hover to see the full annotation, or switch between **Icons**, **Text badges**, and **Hidden** in the settings.
- **Drag-and-Drop Block Reordering:** Move an entire block, together with its comments and `@step`/`@end` markers, in a single undoable step with automatic indentation adjustment. In JetBrains IDEs, drag the `⋮⋮` grip of a collapsed card; in VS Code, drag blocks in the *Semantic Blocks* view or use **Move Block Up/Down**.
- **Hover Details & Quick Edit:** Hover a collapsed card to read its full description, documented parameters, managed resources, or caught exceptions. Jump directly to its comment, or insert one in the right form (`///`, `/** ... */`, docstring, `#`, `{/* */}`).
- **Right-Click Collect Actions:** Highlight any lines → **Collect as Semantic Block** (inserts `@step:` / `@end` and focuses the cursor) or **Collect as Semantic Block with AI**.
- **Global Controls:** The status bar provides **Collapse All**, **Expand All**, and toggles for split comments, exit points, and fading. In JetBrains IDEs, *Collapse All* and *Expand All* are in the *Folding* menu as well.
- **Review Changes in the Normal Editor:** **Collapse Unchanged Code** leaves only the blocks open that have changed since the last commit, or since the last one shared with the main branch if everything is committed. Run it again to go back. It is in the *Folding* menu (JetBrains) or the Command Palette (VS Code).
- **Per-File Persistence:** Folded blocks (surviving line shifts across sessions) and the split-view state are remembered per file across restarts.
- **Customizable:** Accent colors per block category, number of comment lines on cards, context sent to the model, and fade strength.

### Feature Matrix

Both variants extract the same blocks, labels, and exit points; shared golden files in [`testdata/parity/`](testdata/parity/) enforce this.

Legend: **✅** Supported · **–** Not applicable to the language

| Feature | Rust | Java | Kotlin | C/C++ | Python | TypeScript / JS |
| --- | :---: | :---: | :---: | :---: | :---: | :---: |
| Cards for functions, types, control flow, loops, closures | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Virtual blocks (`@step` / `@end`, `region` / `endregion`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ (also in JSX) |
| Doc-comment integration | `///`, `/** */` | Javadoc | KDoc | Doxygen, also from headers | Docstrings | JSDoc |
| Annotation / attribute badges | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Resource & error-handling cards | – | ✅ | ✅ | ✅ | ✅ | ✅ |
| Async, pipeline & DSL cards | ✅ | ✅ | ✅ | – | ✅ | ✅ (incl. React hooks) |
| Preprocessor cards (`#ifdef`, `#pragma region`) | – | – | – | ✅ | – | – |
| Exit-point markers | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Fade Unrelated Code | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Split-view comments | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| AI summaries & stale-description detection | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |

See [docs/FEATURES.md](docs/FEATURES.md) for the full specification, including where the VS Code variant works differently.

---

## How to Contribute

Contributions, bug reports, and new language modules are very welcome!

```bash
# JetBrains: unit, PSI, and parity tests
cd jetbrains && ./gradlew test

# VS Code: type check, unit and parity tests, then tests in a headless VS Code
cd vscode && npm install && npm test && npm run test:e2e
```

- Read [CONTRIBUTING.md](CONTRIBUTING.md) for the project layout, coding conventions, and a step-by-step guide to adding a language to both variants.
- Read [AGENTS.md](AGENTS.md) for platform invariants and AI coding agent guidelines.

---

## AI Usage

This plugin was developed with intensive use of AI. Depending on the definition it was vibe coded.
It is intended as a helper for me to better understand the code that an AI, a colleague or myself 2 weeks ago wrote. If this plugin is intended for more, it will be tested more and this paragraph will probably change.
