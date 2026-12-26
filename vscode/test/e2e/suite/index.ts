import { runAll } from './harness.ts';
import './activation.test.ts';
import './analysis.test.ts';
import './split.test.ts';
import './editing.test.ts';
import './blocksView.test.ts';
import './exits.test.ts';
import './fade.test.ts';
import './statusBar.test.ts';
import './ai.test.ts';
import './cards.test.ts';
import './unchanged.test.ts';
import './comparison.test.ts';

/** Entry point called by VS Code's extension test runner. */
export function run(): Promise<void> {
    return runAll();
}
