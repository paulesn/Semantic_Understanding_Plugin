/**
 * Script of the comment pane. It only displays what the extension sends and reports what the user does; all decisions
 * about comments are made by the extension, which knows the document.
 */
import type { HostMessage, PaneEdit, PaneMessage, PaneSize, PaneState } from '../protocol.ts';

declare function acquireVsCodeApi(): { postMessage(message: PaneMessage): void };

/** How long a hint stays visible. */
const HINT_TIME_MS = 5000;

/** A line that is not displayed by then, e.g. because it is folded, does not get the focus any more. */
const FOCUS_TIMEOUT_MS = 2000;

const api = acquireVsCodeApi();
const header = elementById('header');
const count = elementById('count');
const code = elementById('code');
const activeLine = elementById('active-line');
const scroller = elementById('scroller');
const rowList = elementById('rows');
const notice = elementById('notice');
const noticeText = elementById('notice-text');
const enableButton = elementById('enable');
const hint = elementById('hint');

/** Text field for the comment being edited. */
interface Field {
    readonly id: number;
    readonly input: HTMLInputElement;
    /** Whether the result was already sent, so that losing the focus must not send it again. */
    isDone: boolean;
}

let state: PaneState | undefined;
let field: Field | undefined;
let size: PaneSize = { width: 0, height: 0, characterWidth: 0 };
/** Line that has or last had the keyboard focus, and the comment on it, which it moves along with. */
let current: { readonly line: number; readonly id: number | undefined } | undefined;
let requestedFocus: { readonly line: number; readonly until: number } | undefined;
/** Until then, the focus may leave the page for a moment, although it is coming back from the editor. */
let resumedUntil = 0;
let hintTimer: number | undefined;
/** Scroll distance in pixels that has not been reported yet. */
let scrollDistance = 0;
let isScrollScheduled = false;

/** Rows of comments by the identity of the comment. */
const rows = new Map<number, HTMLElement>();
/** Row standing for a line without a comment while it has the focus. */
let emptyRow: HTMLElement | undefined;

window.addEventListener('message', ({ data: message }: MessageEvent<HostMessage>) => {
    switch (message.type) {
        case 'state':
            state = message;
            render(message);
            break;
        case 'focus':
            requestedFocus = { line: message.line, until: Date.now() + FOCUS_TIMEOUT_MS };
            focusRequestedLine();
            break;
        case 'resume':
            // VS Code only focuses the frame around this page if the page had the focus before
            window.focus();
            resumedUntil = Date.now() + FOCUS_TIMEOUT_MS;
            resumeFocus();
            break;
        case 'hint':
            showHint(message.text);
            break;
    }
});

// Without the focus, a page also forgets which of its elements had it
window.addEventListener('focus', () => {
    if (Date.now() < resumedUntil) {
        resumeFocus();
    }
});

code.addEventListener('click', ({ target }) => {
    const line = target instanceof Element ? lineOf(target) : undefined;
    if (line !== undefined) {
        api.postMessage({ type: 'edit', line });
    }
});

code.addEventListener('dblclick', ({ target, clientY }) => {
    const y = clientY - code.getBoundingClientRect().top;
    const line = state?.lines.find(({ top, height }) => top <= y && y < top + height)?.line;
    const isOnRow = target instanceof Element && (lineOf(target) !== undefined || target instanceof HTMLInputElement);
    if (line !== undefined && !isOnRow) {
        api.postMessage({ type: 'edit', line });
    }
});

code.addEventListener(
    'wheel',
    (event) => {
        if (event.ctrlKey || event.shiftKey || Math.abs(event.deltaX) > Math.abs(event.deltaY)) {
            return;
        }
        event.preventDefault();
        const { lineHeight = 0 } = state ?? {};
        const unit = event.deltaMode === WheelEvent.DOM_DELTA_PAGE ? code.clientHeight : event.deltaMode === WheelEvent.DOM_DELTA_LINE ? lineHeight : 1;
        scrollDistance += event.deltaY * unit;
        if (!isScrollScheduled) {
            isScrollScheduled = true;
            requestAnimationFrame(reportScrolling);
        }
    },
    { passive: false },
);

// Focusing or typing makes browsers scroll the element into view even where scroll bars are disabled
scroller.addEventListener('scroll', () => (scroller.scrollTop = 0));
code.addEventListener('scroll', () => (code.scrollTop = 0));

enableButton.addEventListener('click', () => api.postMessage({ type: 'enable' }));

document.addEventListener('keydown', (event) => {
    if (!(event.target instanceof HTMLInputElement) && state?.notice !== 'inactive' && handleKey(event)) {
        event.preventDefault();
        // VS Code would look for a command assigned to the key
        event.stopPropagation();
    }
});

new ResizeObserver(() => reportSize('resize')).observe(document.documentElement);
reportSize('ready');

/** Executes the function of a key outside of text fields; returns `false` if it has none. */
function handleKey({ key, ctrlKey, metaKey, shiftKey, altKey }: KeyboardEvent): boolean {
    const isCommand = ctrlKey || metaKey;
    const line = current?.line ?? state?.activeLine ?? 0;
    if (altKey) {
        return false;
    }
    if (isCommand) {
        switch (key.toLowerCase()) {
            case 'z':
                api.postMessage({ type: shiftKey ? 'redo' : 'undo' });
                return true;
            case 'y':
                api.postMessage({ type: 'redo' });
                return true;
            case 'arrowdown':
            case 'arrowup':
                api.postMessage({ type: 'move', line, direction: key === 'ArrowDown' ? 1 : -1, to: 'line' });
                return true;
            default:
                return false;
        }
    }
    switch (key) {
        case 'ArrowDown':
        case 'ArrowUp':
            api.postMessage({ type: 'move', line, direction: key === 'ArrowDown' ? 1 : -1, to: 'comment' });
            return true;
        case 'Home':
            api.postMessage({ type: 'move', line: -1, direction: 1, to: 'comment' });
            return true;
        case 'End':
            api.postMessage({ type: 'move', line: Number.MAX_SAFE_INTEGER, direction: -1, to: 'comment' });
            return true;
        case 'PageDown':
        case 'PageUp': {
            const rowsPerPage = Math.max(Math.floor(code.clientHeight / (state?.lineHeight ?? 1)) - 1, 1);
            api.postMessage({ type: 'scroll', lines: key === 'PageDown' ? rowsPerPage : -rowsPerPage });
            return true;
        }
        case 'Enter':
        case 'F2':
            api.postMessage({ type: 'edit', line });
            return true;
        case 'Delete':
        case 'Backspace': {
            const focused = [...rows].find(([, row]) => row.contains(document.activeElement));
            if (focused !== undefined) {
                api.postMessage({ type: 'delete', id: focused[0] });
            }
            return true;
        }
        case 'Escape':
            api.postMessage({ type: 'leave' });
            return true;
        default:
            return false;
    }
}

function render(shown: PaneState): void {
    applyFont(shown);
    header.hidden = shown.headerHeight === 0;
    count.textContent = shown.count === 0 ? '' : String(shown.count);
    const moved = shown.comments.find(({ id }) => id === current?.id);
    if (moved !== undefined) {
        setCurrent(moved.line);
    }
    renderRows(shown);
    renderActiveLine(shown);
    renderField(shown.edit);
    renderNotice(shown);
    focusRequestedLine();
}

function setCurrent(line: number): void {
    current = { line, id: state?.comments.find((comment) => comment.line === line)?.id };
}

function applyFont({ font, lineHeight, headerHeight, columns }: PaneState): void {
    const { style } = document.documentElement;
    // Set through the object model because style attributes are not allowed by the content security policy
    style.setProperty('--row-height', `${lineHeight}px`);
    style.setProperty('--header-height', `${headerHeight}px`);
    style.setProperty('--columns', String(columns));
    style.setProperty('--code-font-family', font.family);
    style.setProperty('--code-font-size', `${font.size}px`);
    style.setProperty('--code-font-weight', font.weight);
    style.setProperty('--code-font-features', font.features);
    style.setProperty('--code-letter-spacing', `${font.letterSpacing}px`);
    style.setProperty('--code-tab-size', String(font.tabSize));
    reportSize('resize');
}

function renderRows({ comments, lines, edit }: PaneState): void {
    const tops = new Map(lines.map(({ line, top }) => [line, top]));
    const ids = new Set(comments.map(({ id }) => id));
    for (const [id, row] of rows) {
        if (!ids.has(id)) {
            row.remove();
            rows.delete(id);
        }
    }
    const hasCurrentLine = comments.some(({ line }) => line === current?.line);
    comments.forEach(({ id, line, text }, index) => {
        const row = rows.get(id) ?? createRow('comment');
        const button = row.firstElementChild as HTMLButtonElement;
        rows.set(id, row);
        placeRow(row, line, tops.get(line) ?? 0);
        row.classList.toggle('edited', line === edit?.line);
        if (button.textContent !== text) {
            button.textContent = text;
        }
        button.setAttribute('aria-label', `Line ${line + 1}: ${text === '' ? 'empty comment' : text}`);
        // A single row can be reached with Tab, the others with the arrow keys
        button.tabIndex = (hasCurrentLine ? line === current?.line : index === 0) ? 0 : -1;
        if (rowList.children[index] !== row) {
            rowList.insertBefore(row, rowList.children[index] ?? null);
        }
    });
    if (emptyRow !== undefined) {
        const top = current && tops.get(current.line);
        if (current === undefined || top === undefined || hasCurrentLine) {
            removeEmptyRow();
        } else {
            placeRow(emptyRow, current.line, top);
        }
    }
}

function createRow(kind: 'comment' | 'empty'): HTMLElement {
    const row = document.createElement('div');
    row.className = `row ${kind}`;
    row.setAttribute('role', 'listitem');
    const button = document.createElement('button');
    button.type = 'button';
    button.addEventListener('focus', () => setCurrent(Number(row.dataset['line'])));
    row.append(button);
    return row;
}

function placeRow(row: HTMLElement, line: number, top: number): void {
    row.dataset['line'] = String(line);
    row.style.top = `${top}px`;
}

function removeEmptyRow(): void {
    const row = emptyRow;
    // Removing the row takes the focus from it, which is another reason to remove it
    emptyRow = undefined;
    row?.remove();
}

/** Line whose row contains `element`. */
function lineOf(element: Element): number | undefined {
    const row = element.closest<HTMLElement>('[data-line]');
    return row === null ? undefined : Number(row.dataset['line']);
}

function renderActiveLine({ activeLine: line, lines }: PaneState): void {
    const position = lines.find((candidate) => candidate.line === line);
    activeLine.hidden = position === undefined;
    if (position !== undefined) {
        activeLine.style.top = `${position.top}px`;
        activeLine.style.height = `${position.height}px`;
    }
}

/** Shows the text field for `edit`. An existing one is only moved, so that nothing typed so far is lost. */
function renderField(edit: PaneEdit | undefined): void {
    if (field !== undefined && field.id !== edit?.id) {
        const { input } = field;
        field = undefined;
        input.remove();
    }
    if (edit === undefined) {
        return;
    }
    field ??= createField(edit);
    const { input } = field;
    // An edit scrolled out of view stays at the edge: it must not be forgotten
    const lowest = Math.max(code.clientHeight - (state?.lineHeight ?? 0), 0);
    input.style.top = `${Math.min(Math.max(edit.top, 0), lowest)}px`;
    input.setAttribute('aria-label', `Comment on line ${edit.line + 1}`);
    if (!input.isConnected) {
        code.append(input);
        input.focus({ preventScroll: true });
        input.select();
        removeEmptyRow();
    }
}

function createField({ id, text }: PaneEdit): Field {
    const input = document.createElement('input');
    input.type = 'text';
    input.value = text;
    input.spellcheck = false;
    input.placeholder = 'Comment';
    const created: Field = { id, input, isDone: false };
    const finish = (message: PaneMessage): void => {
        if (!created.isDone && field === created) {
            created.isDone = true;
            // The field stays until the extension has changed the document, instead of showing the old text for a moment
            input.readOnly = true;
            if (state?.edit !== undefined) {
                setCurrent(state.edit.line);
            }
            api.postMessage(message);
        }
    };
    // The pane may disappear without this script being told
    input.addEventListener('input', () => api.postMessage({ type: 'draft', id, text: input.value }));
    input.addEventListener('blur', () => finish({ type: 'commit', id, text: input.value, keepFocus: false }));
    input.addEventListener('keydown', (event) => {
        const isEnter = event.key === 'Enter';
        if (!event.isComposing && (isEnter || event.key === 'Escape')) {
            event.preventDefault();
            event.stopPropagation();
            finish(isEnter ? { type: 'commit', id, text: input.value, keepFocus: true } : { type: 'cancel', id });
        }
    });
    return created;
}

function renderNotice({ notice: reason, fileName }: PaneState): void {
    const texts = {
        none: '',
        noComments: 'No line comments. Double-click next to a line to add one.',
        inactive: fileName === '' ? 'There are no comments to show for the current editor.' : `The comments of ${fileName} are shown in the code.`,
        tooLarge: `${fileName} is too large to show its comments here.`,
    };
    notice.hidden = reason === 'none' || field !== undefined;
    notice.classList.toggle('inactive', reason === 'inactive');
    if (noticeText.textContent !== texts[reason]) {
        noticeText.textContent = texts[reason];
    }
    enableButton.hidden = reason !== 'inactive' || fileName === '';
}

/** Focuses the row that had the focus before the editor got it. */
function resumeFocus(): void {
    requestedFocus ??= { line: current?.line ?? state?.activeLine ?? 0, until: resumedUntil };
    focusRequestedLine();
}

/** Focuses the row of the line requested last as soon as it is visible. */
function focusRequestedLine(): void {
    if (requestedFocus === undefined || state === undefined || field !== undefined) {
        return;
    }
    const { line, until } = requestedFocus;
    if (Date.now() > until || !document.hasFocus()) {
        requestedFocus = undefined;
        return;
    }
    const comment = state.comments.find((candidate) => candidate.line === line);
    const position = state.lines.find((candidate) => candidate.line === line);
    if (comment === undefined && position === undefined) {
        return;
    }
    requestedFocus = undefined;
    setCurrent(line);
    if (comment !== undefined) {
        focusRow(rows.get(comment.id));
        return;
    }
    removeEmptyRow();
    const row = createRow('empty');
    placeRow(row, line, position?.top ?? 0);
    const button = row.firstElementChild;
    button?.setAttribute('aria-label', `Line ${line + 1}: no comment`);
    button?.addEventListener('blur', () => {
        if (emptyRow === row) {
            removeEmptyRow();
        }
    });
    emptyRow = row;
    rowList.append(row);
    focusRow(row);
}

function focusRow(row: HTMLElement | undefined): void {
    const button = row?.firstElementChild;
    if (button instanceof HTMLButtonElement) {
        button.focus({ preventScroll: true });
    }
}

function showHint(text: string): void {
    hint.textContent = text;
    clearTimeout(hintTimer);
    hintTimer = window.setTimeout(() => (hint.textContent = ''), HINT_TIME_MS);
}

/** Scrolls the editor, which the pane then follows, by the whole lines the wheel has moved. */
function reportScrolling(): void {
    isScrollScheduled = false;
    const lines = Math.trunc(scrollDistance / Math.max(state?.lineHeight ?? 0, 1));
    if (lines !== 0) {
        scrollDistance -= lines * Math.max(state?.lineHeight ?? 0, 1);
        api.postMessage({ type: 'scroll', lines });
    }
}

function reportSize(type: 'ready' | 'resize'): void {
    const current = { width: window.innerWidth, height: window.innerHeight, characterWidth: characterWidth() };
    const isChanged = current.width !== size.width || current.height !== size.height || current.characterWidth !== size.characterWidth;
    if (type === 'ready' || isChanged) {
        size = current;
        api.postMessage({ type, size });
    }
}

/** Average width of a character in the font of the editor. */
function characterWidth(): number {
    const context = document.createElement('canvas').getContext('2d');
    if (context === null || state === undefined || state.font.size === 0) {
        return 0;
    }
    const { weight, size: fontSize, family, letterSpacing } = state.font;
    const sample = 'n'.repeat(100);
    context.font = `${weight} ${fontSize}px ${family}`;
    return context.measureText(sample).width / sample.length + letterSpacing;
}

function elementById(id: string): HTMLElement {
    const element = document.getElementById(id);
    if (element === null) {
        throw new Error(`The element #${id} is missing.`);
    }
    return element;
}
