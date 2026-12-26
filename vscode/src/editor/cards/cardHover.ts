import { isTwoLineCard, KIND_LABELS, lineCountOf, type SemanticBlock } from '../../core/blocks/models.ts';
import { isBlank, trim } from '../../core/text.ts';
import { codeSpan } from '../../core/ui/markdown.ts';

/** What the hover of a card offers besides information. */
export interface CardHoverOptions {
    /** URI of the document, passed to commands. */
    readonly uri: string;
    /** Language of the code for syntax highlighting. */
    readonly languageId: string;
    readonly isModelConfigured: boolean;
    /** Whether a description is being generated. */
    readonly isBusy: boolean;
}

const COMMANDS = {
    expand: 'semanticUnderstanding.toggleBlock',
    edit: 'semanticUnderstanding.editDescription',
    generate: 'semanticUnderstanding.generateDescription',
    setUp: 'semanticUnderstanding.setupProvider',
    showChanges: 'semanticUnderstanding.showChanges',
    markAccurate: 'semanticUnderstanding.markAccurate',
    moveUp: 'semanticUnderstanding.moveBlockUp',
    moveDown: 'semanticUnderstanding.moveBlockDown',
} as const;

/** The only commands that links in the hover may run. */
export const HOVER_COMMANDS: readonly string[] = Object.values(COMMANDS);

/** Describes the block behind a card in Markdown. Everything taken from the document is escaped. */
export function cardHoverMarkdown(block: SemanticBlock, options: CardHoverOptions): string {
    const { startLine, endLine, externalDescriptionSource, rawAnnotations, badges } = block;
    const annotations = rawAnnotations.length > 0 ? rawAnnotations : badges;
    const facts = [
        `Lines ${startLine + 1}–${endLine + 1} (${lineCountOf(block)} lines)`,
        externalDescriptionSource === undefined ? '' : `Description from ${escapeMarkdown(externalDescriptionSource)}`,
        annotations.map(codeSpan).join(' '),
        freshnessNote(block),
        ...block.details.map(escapeMarkdown),
    ];
    const sections = [
        `**\\[${KIND_LABELS[block.kind]}\\] ${escapeMarkdown(trim(block.summary))}**`,
        isTwoLineCard(block) ? codeBlock(block.header ?? '', options.languageId) : '',
        facts.filter((fact) => fact !== '').join('  \n'),
        block.description.split('\n').map(trim).map(escapeMarkdown).join('  \n'),
        '---',
        links(block, options).join('&nbsp;&nbsp; '),
    ];
    return sections.filter((section) => !isBlank(section)).join('\n\n');
}

function freshnessNote({ hasExplicitDescription, freshness }: SemanticBlock): string {
    if (!hasExplicitDescription || freshness === 'UNKNOWN') {
        return '';
    }
    return freshness === 'STALE'
        ? '$(warning) **Potentially outdated**: the code changed since the description was written'
        : '$(pass) Description up to date';
}

function links(block: SemanticBlock, { uri, isModelConfigured, isBusy }: CardHoverOptions): string[] {
    const { startLine, endLine, hasExplicitDescription, freshness } = block;
    const link = (icon: string, label: string, command: string, title: string, isAboutBlock = true): string => {
        const query = isAboutBlock ? `?${encodeURIComponent(JSON.stringify([{ uri, startLine, endLine }]))}` : '';
        return `[$(${icon}) ${label}](command:${command}${query} "${title}")`;
    };
    const generate = (): string => {
        if (isBusy) {
            return '$(loading~spin) Generating description...';
        }
        return isModelConfigured
            ? link('sparkle', 'Generate with AI', COMMANDS.generate, 'Let the configured model describe this block')
            : link('settings-gear', 'Add model here', COMMANDS.setUp, 'Set up a model that describes blocks', false);
    };
    return [
        link('unfold', 'Expand', COMMANDS.expand, 'Show the code'),
        hasExplicitDescription
            ? link('edit', 'Edit description', COMMANDS.edit, 'Go to the comment describing this block')
            : link('edit', 'Add description', COMMANDS.edit, 'Write a comment describing this block'),
        ...(hasExplicitDescription && !isBusy ? [] : [generate()]),
        ...(hasExplicitDescription && freshness === 'STALE'
            ? [
                  link('diff', 'Show changes', COMMANDS.showChanges, 'Compare the code with that at the time of the description'),
                  link('check', 'Mark as accurate', COMMANDS.markAccurate, 'The description still matches the code'),
              ]
            : []),
        link('arrow-up', 'Move up', COMMANDS.moveUp, 'Move this block up'),
        link('arrow-down', 'Move down', COMMANDS.moveDown, 'Move this block down'),
    ];
}

/** Escapes everything with a meaning in Markdown, including HTML, links, and the `$(icon)` syntax of VS Code. */
export function escapeMarkdown(text: string): string {
    return text.replace(/[\r\n]+/g, ' ').replace(/[!-/:-@[-`{-~]/g, '\\$&');
}

function codeBlock(code: string, languageId: string): string {
    const longestRun = Math.max(2, ...(code.match(/`+/g) ?? []).map((run) => run.length));
    const fence = '`'.repeat(longestRun + 1);
    return `${fence}${languageId}\n${code.replace(/[\r\n]+/g, ' ')}\n${fence}`;
}
