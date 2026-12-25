import { CodeNormalizer, withoutCommonIndentation } from './codeNormalizer.ts';

/** Normalizes Java. The common indentation of a text block is not part of its content. */
export class JavaNormalizer extends CodeNormalizer {
    protected override visitLiteral(_index: number, text: string): void {
        this.append(text.startsWith('"""') ? withoutCommonIndentation(text.split('\n')) : text);
    }
}
