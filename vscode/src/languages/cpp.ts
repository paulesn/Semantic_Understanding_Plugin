import { C_STYLE } from '../core/lang/commentSyntax.ts';
import type { LanguageSupport } from '../core/lang/languageSupport.ts';
import type { SourceText } from '../core/source.ts';
import { extractCppBlocks } from './cpp/blockExtractor.ts';
import { HeaderDocs, isSourceFile } from './cpp/headerDocs.ts';
import { findOccurrences } from './cpp/occurrenceFinder.ts';
import { type CppStructure, quotedIncludes } from './cpp/structure.ts';
import { scanStructure } from './cpp/structureScanner.ts';

/** Blocks, exit points, and occurrences are requested separately for each version of a document. */
const structures = new WeakMap<SourceText, CppStructure>();

function structureOf(source: SourceText): CppStructure {
    let structure = structures.get(source);
    if (structure === undefined) {
        structure = scanStructure(source.text);
        structures.set(source, structure);
    }
    return structure;
}

/** C and C++. Works on the source text only, because the preprocessor makes syntax trees of real-world code unreliable. */
export const cpp: LanguageSupport = {
    id: 'cpp',
    displayName: 'C++',
    fenceTag: 'cpp',
    fileExtensions: [
        ...['c', 'cc', 'cpp', 'cxx', 'c++', 'h', 'hh', 'hpp', 'hxx', 'h++', 'ipp', 'inl', 'tpp', 'cppm', 'ixx', 'cu', 'cuh'],
    ],
    languageIds: ['c', 'cpp', 'cuda-cpp'],
    commentSyntax: C_STYLE,
    grammarFor: () => undefined,
    extractBlocks: (source, context) => {
        const structure = structureOf(source);
        const headerDocs =
            context !== undefined && isSourceFile(context.fileName)
                ? new HeaderDocs(context.fileName, quotedIncludes(structure.stream), context.readRelative)
                : undefined;
        return extractCppBlocks(structure, source.lines, headerDocs);
    },
    findExitPoints: (source) => [...structureOf(source).exits],
    findRelatedOccurrences: (source, offset) => findOccurrences(source.text, structureOf(source), offset),
};
