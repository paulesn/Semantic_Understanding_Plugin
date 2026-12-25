import { SourceText } from '../../core/source.ts';
import { substringAfterLast } from '../../core/text.ts';
import { type CppDoc, DocComments } from './docComments.ts';
import type { CppFunction, ScopeName } from './structure.ts';
import { scanStructure } from './structureScanner.ts';

const MAX_HEADERS = 16;
/** Larger headers are generated amalgamations that would only slow down editing. */
const MAX_HEADER_LENGTH = 1_000_000;
const HEADER_EXTENSIONS = ['h', 'hpp', 'hh', 'hxx'];
const INCLUDE_DIRECTORIES = ['', '../include/', '../inc/', 'include/'];
const SOURCE_EXTENSION = /\.(?:c|cc|cpp|cxx|c\+\+|cu|ipp|inl|tpp)$/i;

/** Returns the text of a file by its path relative to the source file, or `undefined` if there is none. */
export type ReadRelative = (relativePath: string) => string | undefined;

/** Documentation found in the header called `fileName`. */
export interface HeaderDoc {
    readonly doc: CppDoc;
    readonly fileName: string;
}

interface Header {
    readonly fileName: string;
    readonly index: HeaderIndex;
}

/** Whether definitions in `fileName` may be documented in a header, i.e. it is not a header itself. */
export function isSourceFile(fileName: string): boolean {
    return SOURCE_EXTENSION.test(fileName);
}

/**
 * Finds the documentation that a function defined in a source file has at its declaration in a header.
 *
 * Headers are searched in this order: those named like the source file next to it or in a conventional include
 * directory, then the headers it includes with quotes. Nothing is read until a function is looked up.
 */
export class HeaderDocs {
    readonly #read: ReadRelative;
    /** Paths not tried yet. Of each inner list, the first existing file is used. */
    readonly #remainingPaths: Iterator<readonly string[]>;
    readonly #headers: Header[] = [];

    /**
     * @param fileName Name of the source file, e.g. `parser.cpp`.
     * @param includes Paths of its `#include "..."` directives.
     */
    constructor(fileName: string, includes: readonly string[], read: ReadRelative) {
        this.#read = read;
        this.#remainingPaths = candidatePaths(stemOf(fileName), includes)[Symbol.iterator]();
    }

    /** Returns the documentation of the declaration matching `definition` from the first header that has one. */
    find(definition: CppFunction): HeaderDoc | undefined {
        // Such functions cannot be declared elsewhere
        if (definition.hasInternalLinkage || definition.path.some(({ name }) => name === '')) {
            return undefined;
        }
        for (let position = 0; ; position++) {
            const header = this.#headerAt(position);
            if (header === undefined) {
                return undefined;
            }
            const doc = header.index.find(definition);
            if (doc !== undefined) {
                return { doc, fileName: header.fileName };
            }
        }
    }

    #headerAt(position: number): Header | undefined {
        while (this.#headers.length <= position && this.#headers.length < MAX_HEADERS) {
            const { done, value: locations } = this.#remainingPaths.next();
            if (done === true) {
                return undefined;
            }
            const header = this.#firstExisting(locations);
            if (header !== undefined) {
                this.#headers.push(header);
            }
        }
        return this.#headers[position];
    }

    #firstExisting(paths: readonly string[]): Header | undefined {
        for (const path of paths) {
            const text = this.#read(path);
            if (text !== undefined && text.length <= MAX_HEADER_LENGTH) {
                return { fileName: substringAfterLast(path, '/'), index: indexOf(text) };
            }
        }
        return undefined;
    }
}

/** File name without its last extension. */
function stemOf(fileName: string): string {
    return fileName.replace(/\.[^.]*$/, '');
}

function candidatePaths(stem: string, includes: readonly string[]): string[][] {
    const sameNamed = INCLUDE_DIRECTORIES.flatMap((directory) =>
        HEADER_EXTENSIONS.map((extension) => [`${directory}${stem}.${extension}`]),
    );
    const isSameNamed = (path: string): boolean => stemOf(substringAfterLast(path, '/')) === stem;
    const sorted = [...includes.filter(isSameNamed), ...includes.filter((path) => !isSameNamed(path))];
    return [...sameNamed, ...[...new Set(sorted)].map((path) => INCLUDE_DIRECTORIES.map((directory) => directory + path))];
}

interface Declaration {
    readonly function: CppFunction;
    readonly doc: CppDoc | undefined;
}

/** The documented and undocumented function declarations of one header. */
class HeaderIndex {
    readonly #declarations: ReadonlyMap<string, readonly Declaration[]>;

    constructor(text: string) {
        const source = new SourceText(text);
        const structure = scanStructure(source.text);
        const docs = new DocComments(structure.stream.comments, source.lines);
        const declarations = new Map<string, Declaration[]>();
        for (const declared of structure.functions) {
            const above = docs.above(declared.startLine);
            const hasProse = above !== undefined && above.prose.length > 0;
            const doc = hasProse ? above : docs.trailing({ start: declared.startLine, end: declared.endLine });
            const overloads = declarations.get(declared.name) ?? [];
            overloads.push({ function: declared, doc });
            declarations.set(declared.name, overloads);
        }
        this.#declarations = declarations;
    }

    /**
     * Returns the documentation of the declaration of `definition`: same qualified name and number of parameters. Among
     * several such overloads the parameter types decide; if none is spelled alike, the match would be a guess.
     */
    find({ name, path, parameterTypes }: CppFunction): CppDoc | undefined {
        const candidates = (this.#declarations.get(name) ?? []).filter(
            (it) => it.function.parameterTypes.length === parameterTypes.length && isSamePath(path, it.function.path),
        );
        const isSpelledAlike = (it: Declaration): boolean =>
            it.function.parameterTypes.every((type, index) => type === parameterTypes[index]);
        const matching = candidates.length > 1 ? candidates.filter(isSpelledAlike) : candidates;
        return matching.find(({ doc }) => doc !== undefined)?.doc;
    }
}

/**
 * Compares enclosing scopes. Either side may lack outer namespaces: they can be opened by a macro or be made visible by a
 * `using namespace` directive.
 */
function isSamePath(definition: readonly ScopeName[], declaration: readonly ScopeName[]): boolean {
    const shared = Math.min(definition.length, declaration.length);
    const outer = [...definition.slice(0, definition.length - shared), ...declaration.slice(0, declaration.length - shared)];
    const inner = definition.slice(definition.length - shared);
    return (
        inner.every(({ name }, index) => name === declaration[declaration.length - shared + index]?.name) &&
        outer.every(({ isNamespace }) => isNamespace)
    );
}

const CACHE_SIZE = 64;

/** Least recently used first. Headers change rarely, whereas the source files next to them are analyzed on every edit. */
const indexCache = new Map<string, HeaderIndex>();

/** Returns the index of a header with the given `text`, reusing the result for unchanged text. */
function indexOf(text: string): HeaderIndex {
    const index = indexCache.get(text) ?? new HeaderIndex(text);
    indexCache.delete(text);
    indexCache.set(text, index);
    const [oldest] = indexCache.keys();
    if (indexCache.size > CACHE_SIZE && oldest !== undefined) {
        indexCache.delete(oldest);
    }
    return index;
}
