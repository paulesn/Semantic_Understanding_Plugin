import * as vscode from 'vscode';

/**
 * What the text of `document` would be saved as. Git compares bytes, so that all lines with special characters would count
 * as changed in another encoding.
 */
export async function encodeForGit(document: vscode.TextDocument): Promise<Uint8Array> {
    return vscode.workspace.encode(document.getText(), { encoding: document.encoding });
}

/** What an editor would show if `content`, e.g. a former version of the file, was the content of `document`. */
export async function decodeFromGit(content: Uint8Array, { encoding }: vscode.TextDocument): Promise<string> {
    const text = await vscode.workspace.decode(content, { encoding });
    return text.replace(/^\uFEFF/, '');
}
