/**
 * Makes text that comes from elsewhere, for example from a model server or a file name, safe to be shown in notifications.
 * They turn `[label](command:...)` into links, which could run any command.
 */
export function plainMessage(text: string): string {
    return text.replaceAll('](', '] (');
}
