import type { LanguageSupport } from '../core/lang/languageSupport.ts';
import { cpp } from './cpp.ts';
import { java } from './java.ts';
import { kotlin } from './kotlin.ts';
import { python } from './python.ts';
import { rust } from './rust.ts';
import { tsjs } from './tsjs.ts';

export const LANGUAGES: readonly LanguageSupport[] = [rust, java, kotlin, cpp, python, tsjs];

/** Lowercase extension of `path` without the dot, or an empty string. */
export function extensionOf(path: string): string {
    const name = path.slice(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
    const dot = name.lastIndexOf('.');
    return dot > 0 ? name.slice(dot + 1).toLowerCase() : '';
}

/** Finds the language handling `path`, falling back to VS Code's language id for unusual or missing extensions. */
export function resolveLanguage(path: string, languageId?: string): LanguageSupport | undefined {
    const extension = extensionOf(path);
    return (
        LANGUAGES.find((language) => language.fileExtensions.includes(extension)) ??
        LANGUAGES.find((language) => languageId !== undefined && language.languageIds.includes(languageId))
    );
}
