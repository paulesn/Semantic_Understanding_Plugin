import * as vscode from 'vscode';
import type { ProviderId } from '../core/llm/presets.ts';

const SECTION = 'semanticUnderstanding';

export type { ProviderId };

/** Typed snapshot of all `semanticUnderstanding.*` settings; see `contributes.configuration` in package.json. */
export interface Settings {
    readonly cards: {
        readonly maxSummaryLines: number;
        readonly annotations: 'icons' | 'text' | 'hidden';
        readonly expandOnClick: boolean;
        readonly accentColors: Readonly<Record<string, string>>;
    };
    readonly recognizeRegions: boolean;
    readonly llm: {
        readonly provider: ProviderId;
        readonly baseUrl: string;
        readonly model: string;
        readonly contextLinesBefore: number;
        readonly contextLinesAfter: number;
    };
    readonly comments: { readonly showIndicator: boolean; readonly includeStandalone: boolean };
    readonly exitPoints: { readonly enabled: boolean; readonly showSuspensionPoints: boolean };
    readonly fade: { readonly enabled: boolean; readonly onHover: boolean; readonly opacity: number };
}

/** Reads the settings effective for `scope`, clamping numbers edited by hand into their valid range. */
export function readSettings(scope?: vscode.ConfigurationScope): Settings {
    const config = vscode.workspace.getConfiguration(SECTION, scope);
    const number = (key: string, fallback: number, min: number, max: number): number => {
        const value = config.get<unknown>(key);
        return typeof value === 'number' && Number.isFinite(value) ? Math.min(Math.max(Math.round(value), min), max) : fallback;
    };
    return {
        cards: {
            maxSummaryLines: number('cards.maxSummaryLines', 1, 1, 10),
            annotations: config.get('cards.annotations', 'icons'),
            expandOnClick: config.get('cards.expandOnClick', true),
            accentColors: config.get('cards.accentColors', {}),
        },
        recognizeRegions: config.get('recognizeRegions', true),
        llm: {
            provider: config.get<ProviderId>('provider', 'openai-compatible'),
            baseUrl: config.get('baseUrl', '').trim(),
            model: config.get('model', '').trim(),
            contextLinesBefore: number('contextLinesBefore', 25, 0, 200),
            contextLinesAfter: number('contextLinesAfter', 10, 0, 200),
        },
        comments: {
            showIndicator: config.get('comments.showIndicator', true),
            includeStandalone: config.get('comments.includeStandalone', false),
        },
        exitPoints: {
            enabled: config.get('exitPoints.enabled', true),
            showSuspensionPoints: config.get('exitPoints.showSuspensionPoints', true),
        },
        fade: {
            enabled: config.get('fade.enabled', false),
            onHover: config.get('fade.onHover', true),
            opacity: number('fade.opacity', 35, 10, 90),
        },
    };
}

/** Persists one setting in the user's settings, where VS Code keeps its own view toggles as well. */
export async function updateSetting(key: string, value: unknown): Promise<void> {
    await vscode.workspace.getConfiguration(SECTION).update(key, value, vscode.ConfigurationTarget.Global);
}

/** Whether `event` touches any setting of this extension below `key` (or any at all when omitted). */
export function affectsSettings(event: vscode.ConfigurationChangeEvent, key?: string): boolean {
    return event.affectsConfiguration(key === undefined ? SECTION : `${SECTION}.${key}`);
}
