import { KIND_LABELS } from '../blocks/models.ts';
import { isMarker } from '../blocks/parser.ts';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { isToolDirective } from '../lang/toolDirectives.ts';
import { isBlank, removePrefix, removeSuffix, trim } from '../text.ts';
import type { BlockContext } from './contextExtractor.ts';

/** Messages sent to a language model. */
export interface PromptMessages {
    readonly systemPrompt: string;
    readonly userPrompt: string;
}

const MAX_COMMENT_LINES = 4;

/** Everything that some language treats as the end of a line, and hence of a comment. */
const LINE_BREAK = /\r\n|[\n\r\u0085\u2028\u2029]/;
const STEP_PREFIX = /^@(?:step(?:\([^)]*\))?|desc)[ \t-\r]*:[ \t-\r]*/;

/** Compilers reject files with some of them, and those for the direction of text make code look like something else. */
const CONTROL_CHARACTERS = /[\0-\x08\x0b-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/g;
const COMMENT_SUFFIXES = ['*/}', '*/', '"""', "'''"];

/** Builds the prompt asking for a description of the block in `context`. */
export function buildPrompt(context: BlockContext): PromptMessages {
    const language = isBlank(context.languageName) ? 'source' : context.languageName;
    const section = (title: string, code: string): string[] => [title, `\`\`\`${context.fenceTag}`, code, '```'];

    const systemPrompt = [
        `You write concise, understanding-first descriptions for ${language} code blocks.`,
        'Output rules:',
        "- Line 1: A single concise imperative summary (max 70 characters) explaining the block's intent. Which can be used to understand the block inside the greater picture of the code base.",
        '- Lines 2-3 (optional): 1 to 2 brief sentences with important details, edge cases, or side effects.',
        '- Output plain text ONLY. Do NOT include markdown code fences, bullet points, or comment prefixes.',
    ].join('\n');

    const userPrompt = [
        `Summarize the following ${language} ${KIND_LABELS[context.blockKind]} block.`,
        ...(isBlank(context.beforeContext) ? [] : ['', ...section('Context before block:', context.beforeContext)]),
        '',
        ...section('Target block to describe:', context.blockCode),
        ...(isBlank(context.afterContext) ? [] : ['', ...section('Context after block:', context.afterContext)]),
    ].join('\n');

    return { systemPrompt, userPrompt };
}

/**
 * Reduces a raw model response to at most four lines of plain text, removing Markdown fences, list bullets, and comment
 * delimiters the model added despite being told not to. Lines that would end or begin a comment-delimited block, or
 * instruct a tool, are left out.
 */
export function cleanResponse(rawResponse: string, syntax: CommentSyntax): string[] {
    return rawResponse
        .split(LINE_BREAK)
        .map((line) => trim(line.replace(CONTROL_CHARACTERS, '')))
        .filter((line) => line !== '' && !line.startsWith('```'))
        .map((line) => stripDelimiters(line, syntax))
        .filter((line) => line !== '' && !isMarker(line) && !isToolDirective(line))
        .slice(0, MAX_COMMENT_LINES);
}

function stripDelimiters(line: string, syntax: CommentSyntax): string {
    const withoutPrefixes = syntax.stripPrefixes.reduce((text, prefix) => trim(removePrefix(text, prefix)), line);
    const text = COMMENT_SUFFIXES.reduce((rest, suffix) => trim(removeSuffix(rest, suffix)), withoutPrefixes);
    return trim(removePrefix(removePrefix(text.replace(STEP_PREFIX, ''), '- '), '* '));
}
