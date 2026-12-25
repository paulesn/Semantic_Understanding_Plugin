// Runs the integration tests inside a real, headless VS Code instance and exits with the test result.
//
// Usage: node test/e2e/run.mjs [filter]
//   VSCODE_BIN       VS Code executable (default: `code` binary of a standard installation)
//   E2E_EXTENSION    folder of the extension to test, e.g. an unpacked .vsix (default: this package)
//   E2E_SCREENSHOTS  directory for screenshots taken by tests (default: test/e2e/.artifacts)
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as esbuild from 'esbuild';

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, '..', '..');
const artifacts = process.env.E2E_SCREENSHOTS ?? join(here, '.artifacts');
const debugPort = await freePort();

const candidates = [
    process.env.VSCODE_BIN,
    '/usr/share/code/code',
    '/usr/lib/code/code',
    '/snap/code/current/usr/share/code/code',
    '/Applications/Visual Studio Code.app/Contents/MacOS/Electron',
    join(process.env.LOCALAPPDATA ?? '', 'Programs', 'Microsoft VS Code', 'Code.exe'),
];
const executable = candidates.find((path) => path !== undefined && existsSync(path));
if (executable === undefined) {
    console.error('VS Code was not found. Set VSCODE_BIN to its executable (not the `code` shell wrapper).');
    process.exit(2);
}

const sandbox = await mkdtemp(join(tmpdir(), 'semantic-understanding-e2e-'));
const workspace = join(sandbox, 'workspace');
const suite = join(sandbox, 'suite.cjs');
await mkdir(artifacts, { recursive: true });
await mkdir(join(sandbox, 'user', 'User'), { recursive: true });
await cp(join(here, 'workspace'), workspace, { recursive: true });
await writeFile(
    join(sandbox, 'user', 'User', 'settings.json'),
    JSON.stringify({
        'chat.disableAIFeatures': true,
        'editor.minimap.enabled': false,
        'extensions.ignoreRecommendations': true,
        'git.openRepositoryInParentFolders': 'never',
        'telemetry.telemetryLevel': 'off',
        'update.mode': 'none',
        'window.restoreWindows': 'none',
        'workbench.secondarySideBar.defaultVisibility': 'hidden',
        'workbench.startupEditor': 'none',
        'workbench.tips.enabled': false,
    }),
);
await esbuild.build({
    entryPoints: [join(here, 'suite', 'index.ts')],
    outfile: suite,
    bundle: true,
    platform: 'node',
    format: 'cjs',
    external: ['vscode'],
    sourcemap: 'inline',
    logLevel: 'warning',
});

const child = spawn(
    executable,
    [
        // Renders off-screen: no window appears, yet the DOM is laid out and can be captured.
        '--ozone-platform=headless',
        '--disable-gpu',
        '--no-sandbox',
        '--disable-workspace-trust',
        '--disable-extensions',
        '--skip-welcome',
        '--skip-release-notes',
        '--password-store=basic',
        `--remote-debugging-port=${debugPort}`,
        `--user-data-dir=${join(sandbox, 'user')}`,
        `--extensions-dir=${join(sandbox, 'extensions')}`,
        `--extensionDevelopmentPath=${process.env.E2E_EXTENSION ?? root}`,
        `--extensionTestsPath=${suite}`,
        workspace,
    ],
    {
        stdio: ['ignore', 'pipe', 'pipe'],
        env: {
            ...process.env,
            E2E_ARTIFACTS: artifacts,
            E2E_DEBUG_PORT: String(debugPort),
            E2E_FILTER: process.argv[2] ?? '',
            ELECTRON_RUN_AS_NODE: undefined,
        },
    },
);

const TIMEOUT_MINUTES = 15;
const timeout = setTimeout(() => {
    console.error(`Timed out after ${TIMEOUT_MINUTES} minutes.`);
    child.kill('SIGKILL');
}, TIMEOUT_MINUTES * 60_000);

// VS Code itself is chatty on stdout; only lines the suite marks are relevant unless debugging the harness.
const MARKER = '[e2e] ';
for (const stream of [child.stdout, child.stderr]) {
    let buffer = '';
    stream.setEncoding('utf8');
    stream.on('data', (chunk) => {
        buffer += chunk;
        const lines = buffer.split('\n');
        buffer = lines.pop() ?? '';
        for (const line of lines) {
            if (line.includes(MARKER)) {
                console.log(line.slice(line.indexOf(MARKER) + MARKER.length));
            } else if (process.env.E2E_VERBOSE === '1') {
                console.log(line);
            }
        }
    });
}
child.on('exit', async (code) => {
    clearTimeout(timeout);
    await rm(sandbox, { recursive: true, force: true }).catch(() => undefined);
    process.exit(code ?? 1);
});

/** Finds a port that is not in use. Runs sharing a port would control the windows of each other. */
async function freePort() {
    const server = createServer().listen(0, '127.0.0.1');
    await once(server, 'listening');
    const { port } = server.address();
    server.close();
    await once(server, 'close');
    return port;
}
