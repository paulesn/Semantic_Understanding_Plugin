// Bundles the extension host code and webview scripts, and copies the tree-sitter grammars it loads at runtime.
import { copyFile, mkdir, readdir, rm } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as esbuild from 'esbuild';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const dist = join(root, 'dist');
const production = process.argv.includes('--production');
const watch = process.argv.includes('--watch');

const GRAMMARS = {
    'tree-sitter-rust.wasm': '@vscode/tree-sitter-wasm/wasm/tree-sitter-rust.wasm',
    'tree-sitter-java.wasm': '@vscode/tree-sitter-wasm/wasm/tree-sitter-java.wasm',
    'tree-sitter-python.wasm': '@vscode/tree-sitter-wasm/wasm/tree-sitter-python.wasm',
    'tree-sitter-tsx.wasm': '@vscode/tree-sitter-wasm/wasm/tree-sitter-tsx.wasm',
    'tree-sitter-typescript.wasm': '@vscode/tree-sitter-wasm/wasm/tree-sitter-typescript.wasm',
    'tree-sitter-kotlin.wasm': '@tree-sitter-grammars/tree-sitter-kotlin/tree-sitter-kotlin.wasm',
    'web-tree-sitter.wasm': 'web-tree-sitter/web-tree-sitter.wasm',
};

if (production) {
    // Everything in this folder is packaged, including source maps of earlier builds
    await rm(dist, { recursive: true, force: true });
}
await mkdir(join(dist, 'grammars'), { recursive: true });
await Promise.all(
    Object.entries(GRAMMARS).map(([name, source]) =>
        copyFile(join(root, 'node_modules', source), join(dist, 'grammars', name)),
    ),
);

const shared = { bundle: true, minify: production, sourcemap: production ? false : 'linked', logLevel: 'info' };

const webviewDir = join(root, 'src', 'split', 'webview');
const webviewEntries = (await readdir(webviewDir).catch(() => []))
    .filter((name) => name.endsWith('.ts') && !name.endsWith('.d.ts'))
    .map((name) => join(webviewDir, name));

const contexts = await Promise.all([
    esbuild.context({
        ...shared,
        entryPoints: [join(root, 'src', 'extension.ts')],
        outfile: join(dist, 'extension.cjs'),
        platform: 'node',
        target: 'node20',
        format: 'cjs',
        external: ['vscode'],
        // The ESM build of web-tree-sitter relies on import.meta.url, which does not exist in a CommonJS bundle.
        alias: { 'web-tree-sitter': join(root, 'node_modules', 'web-tree-sitter', 'web-tree-sitter.cjs') },
    }),
    ...(webviewEntries.length > 0
        ? [esbuild.context({
            ...shared,
            entryPoints: webviewEntries,
            outdir: join(dist, 'webview'),
            platform: 'browser',
            target: 'es2023',
            format: 'iife',
        })]
        : []),
]);

if (watch) {
    await Promise.all(contexts.map((context) => context.watch()));
} else {
    await Promise.all(contexts.map((context) => context.rebuild()));
    await Promise.all(contexts.map((context) => context.dispose()));
}
