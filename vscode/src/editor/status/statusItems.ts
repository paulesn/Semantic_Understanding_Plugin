/** Modes that can be switched on and off in the status bar. */
export interface Modes {
    /** Whether the comment pane shows the comments of the active editor. */
    readonly comments: boolean;
    readonly exitPoints: boolean;
    readonly fade: boolean;
}

/** Content of one item in the status bar. */
export interface StatusItem {
    /** Unique within the extension; VS Code remembers by it which items the user has hidden. */
    readonly id: string;
    /** Shown in the menu for hiding items. */
    readonly name: string;
    readonly command: string;
    readonly text: string;
    /** Markdown. */
    readonly tooltip: string;
    /** Read out by screen readers instead of `text`. */
    readonly label: string;
}

/** Describes the items of the status bar from left to right. */
export function statusItems(modes: Modes): readonly StatusItem[] {
    return [
        {
            id: 'collapseAll',
            name: 'Collapse All Blocks',
            command: 'semanticUnderstanding.collapseAll',
            text: '$(collapse-all)',
            tooltip: '**Collapse All**\n\nShow every semantic block of this file as a card.',
            label: 'Collapse all semantic blocks into cards',
        },
        {
            id: 'expandAll',
            name: 'Expand All Cards',
            command: 'semanticUnderstanding.expandAll',
            text: '$(expand-all)',
            tooltip: '**Expand All**\n\nShow the code of all cards in this file.',
            label: 'Expand all cards',
        },
        toggle(modes.comments, {
            id: 'comments',
            name: 'Split Comments',
            shortName: 'Comments',
            command: 'semanticUnderstanding.toggleSplitComments',
            explanation: 'Show the line comments of this file in a pane beside the code.',
        }),
        toggle(modes.exitPoints, {
            id: 'exitPoints',
            name: 'Exit-Point Markers',
            shortName: 'Exits',
            command: 'semanticUnderstanding.toggleExitPoints',
            explanation: 'Mark lines in the gutter where control flow leaves early, such as `return`, `throw`, or `break`.',
        }),
        toggle(modes.fade, {
            id: 'fade',
            name: 'Fade Unrelated Code',
            shortName: 'Fade',
            command: 'semanticUnderstanding.toggleFade',
            explanation: 'Dim everything unrelated to the symbol or block at the cursor. Elsewhere, such as on blank lines, nothing is dimmed.',
        }),
    ];
}

interface Toggle {
    readonly id: string;
    readonly name: string;
    readonly shortName: string;
    readonly command: string;
    readonly explanation: string;
}

/** Both icons have the same width, so that switching a mode does not move the other items. */
function toggle(isOn: boolean, { id, name, shortName, command, explanation }: Toggle): StatusItem {
    const state = isOn ? 'on' : 'off';
    return {
        id,
        name,
        command,
        text: `$(${isOn ? 'circle-filled' : 'circle-outline'}) ${shortName}`,
        tooltip: `**${name}: ${state}**\n\n${explanation}\n\nClick to switch ${isOn ? 'off' : 'on'}.`,
        label: `${name}, ${state}`,
    };
}
