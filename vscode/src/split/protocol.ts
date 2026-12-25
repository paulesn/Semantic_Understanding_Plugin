/** Messages between the extension and the script of the comment pane, plus the values both sides must agree on. */

/** Font settings of the editor next to the pane. */
export interface PaneFont {
    readonly family: string;
    readonly size: number;
    readonly weight: string;
    readonly features: string;
    readonly letterSpacing: number;
    readonly tabSize: number;
}

/** Position of one visible line of code, in pixels below the top of the code area. */
export interface PaneLine {
    readonly line: number;
    readonly top: number;
    /** More than the height of one row when the line is wrapped. */
    readonly height: number;
}

/** A comment on one of the visible lines. */
export interface PaneComment {
    /** Stays the same while the comment moves, or its text changes. No two comments share it, not even in different files. */
    readonly id: number;
    readonly line: number;
    readonly text: string;
}

/** The comment being edited. */
export interface PaneEdit {
    readonly id: number;
    readonly line: number;
    /** Text the edit starts with. */
    readonly text: string;
    /** Far outside of the pane while the line is not visible. */
    readonly top: number;
}

/** Why there are no comments to show. */
export type PaneNotice = 'none' | 'noComments' | 'inactive' | 'tooLarge';

/** Everything the pane displays. */
export interface PaneState {
    readonly type: 'state';
    readonly notice: PaneNotice;
    readonly fileName: string;
    readonly font: PaneFont;
    readonly lineHeight: number;
    /** Height of the bar above the code that has no counterpart in the pane, i.e. the breadcrumbs. */
    readonly headerHeight: number;
    /** Number of comments in the whole file. */
    readonly count: number;
    /** Width of the longest comment in the file, so that the horizontal scroll bar does not change while scrolling. */
    readonly columns: number;
    /** Line of the cursor. */
    readonly activeLine?: number;
    readonly lines: readonly PaneLine[];
    readonly comments: readonly PaneComment[];
    readonly edit?: PaneEdit;
}

/** Messages to the pane. */
export type HostMessage =
    | PaneState
    /** Focuses the row of a line as soon as it is displayed, unless the user has moved on to something else. */
    | { readonly type: 'focus'; readonly line: number }
    /** Gives the focus back to the row that had it last. */
    | { readonly type: 'resume' }
    /** Tells the user briefly why something did not happen. */
    | { readonly type: 'hint'; readonly text: string };

/** Direction of a movement through the file. */
export type Direction = 1 | -1;

/** Messages from the pane. */
export type PaneMessage =
    /** The script is running; also sent when the content is loaded again after the pane was hidden. */
    | { readonly type: 'ready'; readonly size: PaneSize }
    | { readonly type: 'resize'; readonly size: PaneSize }
    | { readonly type: 'scroll'; readonly lines: number }
    /** Edit the comment of a line, or add one. */
    | { readonly type: 'edit'; readonly line: number }
    /** The text typed so far, in case the pane disappears before it can send the result. */
    | { readonly type: 'draft'; readonly id: number; readonly text: string }
    | { readonly type: 'commit'; readonly id: number; readonly text: string; readonly keepFocus: boolean }
    | { readonly type: 'cancel'; readonly id: number }
    /** Delete the comment with the given identity. */
    | { readonly type: 'delete'; readonly id: number }
    /** Move the focus to the next comment, or to the next line whether it has a comment or not. */
    | { readonly type: 'move'; readonly line: number; readonly direction: Direction; readonly to: 'comment' | 'line' }
    | { readonly type: 'undo' }
    | { readonly type: 'redo' }
    /** Continue in the editor. */
    | { readonly type: 'leave' }
    /** Show the comments of the current file in the pane. */
    | { readonly type: 'enable' };

/** Size of the pane in pixels. */
export interface PaneSize {
    readonly width: number;
    readonly height: number;
    /** Width of a character in the font of the editor, or 0 while that font is unknown. */
    readonly characterWidth: number;
}
