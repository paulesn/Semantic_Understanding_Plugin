# Semantic Understanding for VS Code

**Read code at the level of intent, not syntax.** Functions, types, control flow, and logical steps collapse into color-coded cards that show what the code does. Works with Rust, Java, Kotlin, C/C++, Python, and TypeScript/JavaScript, without any setup.

- **Summary cards:** Collapse all blocks from the status bar, or fold any block as usual: instead of `{...}`, you see its comment, signature, attributes, and size. Click a card to expand it, hover it for details and actions.
- **Reviewing changes:** **Collapse Unchanged Code** in the Command Palette leaves only the blocks open that have changed since the last commit, or since the last one shared with the main branch if everything is committed. Run it again to go back.
- **Steps inside of functions:** Wrap lines between `// @step: Summary` and `// @end` to give a phase of a long function its own card. Select code and choose **Collect as Semantic Block** from the context menu to do so.
- **Outdated descriptions:** A dot on each described card shows whether its code has changed since the description was verified. **Show changes** in its hover compares the block with the code the description was about, even if that was never committed.
- **AI summaries:** Let a model of your choice describe blocks: Ollama, LM Studio, OpenAI, Anthropic, Google Gemini, OpenCode Go, or any OpenAI-compatible server.
- **Split-view comments:** Move trailing comments out of the code into a pane beside it, and edit them there.
- **Exit points:** The gutter marks where control flow leaves early (`return`, `throw`, `?`, `break`, ...) or is suspended (`await`, `yield`).
- **Fade Unrelated Code:** Dim everything that has nothing to do with the symbol or block at the cursor.
- **Semantic Blocks view:** An outline of all blocks in the Explorer. Drag blocks to reorder the code.

## Getting Started

Open a source file and click the *Collapse All* icon in the status bar. All commands are listed under **Semantic Understanding** in the Command Palette.

| Action | Shortcut |
| --- | --- |
| Collapse or expand the block at the cursor | `Ctrl+Alt+[` (macOS: `Cmd+Alt+Shift+[`) |
| Toggle *Fade Unrelated Code* | `Ctrl+Alt+Shift+O` (macOS: `Cmd+Alt+Shift+O`) |

To use AI summaries, run **Semantic Understanding: Set Up AI Provider...**

## Privacy

Nothing leaves your machine unless you ask for an AI summary. Then the block and the lines around it are sent to the provider you configured, after you have confirmed that once for each remote server. API keys are kept in VS Code's secret storage. In untrusted workspaces, AI features are switched off.

To show what has changed since a description was verified, the extension keeps copies of verified code on your computer, at most 500 blocks of up to 100,000 characters per workspace. They are in VS Code's storage for the workspace, not in your repository.

## Good to Know

- Cards are built on VS Code's folding. They need `editor.folding` to be on, `editor.foldingStrategy` to be `auto`, and no other extension set as `editor.defaultFoldingRangeProvider`.
- VS Code does not let extensions draw buttons into the code, so the actions of a card are links in its hover.
- Verified descriptions are recorded in `.vscode/semantic-hashes.json`, in the format that the JetBrains plugin uses in `.idea/`. Commit the file to share them with your team.

## Development

```bash
npm install
npm test            # type check, unit tests, and parity tests against the JetBrains plugin
npm run test:e2e    # integration tests in a headless VS Code
npm run package     # semantic-understanding-*.vsix
```

See the [repository](https://github.com/paulesn/Semantic_Understanding_Plugin) for the full specification, the JetBrains plugin, and the contribution guide.
