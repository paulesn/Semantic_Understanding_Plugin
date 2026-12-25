package com.semanticunderstanding.lang.cpp

/**
 * Finds the documentation that a function defined in a source file has at its declaration in a header.
 *
 * Headers are searched in this order: those named like the source file next to it or in a conventional include
 * directory, then the headers it includes with quotes. Nothing is read until a function is looked up.
 *
 * @param fileName Name of the source file, e.g. `parser.cpp`.
 * @param includes Paths of its `#include "..."` directives.
 * @param read Returns the text of a file by its path relative to the source file, or `null` if there is none.
 */
internal class CppHeaderDocs(
    fileName: String,
    includes: List<String>,
    private val read: (String) -> String?,
) {

    /** Documentation found in the header called [fileName]. */
    class HeaderDoc(val doc: CppDoc, val fileName: String)

    private class Header(val fileName: String, val index: CppHeaderIndex)

    private val stem = fileName.substringBeforeLast('.')
    private val remainingPaths = ArrayDeque(candidatePaths(stem, includes))
    private val headers = ArrayList<Header>()

    /** Returns the documentation of the declaration matching [definition] from the first header that has one. */
    fun find(definition: CppFunction): HeaderDoc? {
        // Such functions cannot be declared elsewhere.
        if (definition.hasInternalLinkage || definition.path.any { it.name.isEmpty() }) return null
        var position = 0
        while (true) {
            val header = headerAt(position++) ?: return null
            header.index.find(definition)?.let { return HeaderDoc(it, header.fileName) }
        }
    }

    private fun headerAt(position: Int): Header? {
        while (headers.size <= position && headers.size < MAX_HEADERS) {
            val locations = remainingPaths.removeFirstOrNull() ?: return null
            val header = locations.firstNotNullOfOrNull { path ->
                read(path)?.let { Header(path.substringAfterLast('/'), CppHeaderIndex.of(it)) }
            }
            if (header != null) headers.add(header)
        }
        return headers.getOrNull(position)
    }

    companion object {
        private const val MAX_HEADERS = 16
        private val headerExtensions = listOf("h", "hpp", "hh", "hxx")
        private val includeDirectories = listOf("", "../include/", "../inc/", "include/")
        private val sourceExtensions = setOf("c", "cc", "cpp", "cxx", "c++", "cu", "ipp", "inl", "tpp")

        /** Whether definitions in [fileName] may be documented in a header, i.e. it is not a header itself. */
        fun isSourceFile(fileName: String): Boolean =
            fileName.substringAfterLast('.', "").lowercase() in sourceExtensions

        /** Paths to try, relative to the source file. Of each inner list, the first existing file is used. */
        private fun candidatePaths(stem: String, includes: List<String>): List<List<String>> {
            val sameNamed = includeDirectories.flatMap { directory ->
                headerExtensions.map { listOf("$directory$stem.$it") }
            }
            val (sameNamedIncludes, otherIncludes) = includes.partition {
                it.substringAfterLast('/').substringBeforeLast('.') == stem
            }
            val included = (sameNamedIncludes + otherIncludes).map { path -> includeDirectories.map { it + path } }
            return (sameNamed + included).distinct()
        }
    }
}

/** The documented and undocumented function declarations of one header. */
internal class CppHeaderIndex private constructor(text: String) {

    private class Declaration(val function: CppFunction, val doc: CppDoc?)

    private val declarations: Map<String, List<Declaration>>

    init {
        val structure = CppStructureScanner.scan(text)
        val docs = CppDocComments(structure.stream.comments, text.lines())
        declarations = structure.functions
            .map { function ->
                val doc = docs.above(function.startLine)?.takeIf { it.prose.isNotEmpty() }
                Declaration(function, doc ?: docs.trailing(function.startLine..function.endLine))
            }
            .groupBy { it.function.name }
    }

    /**
     * Returns the documentation of the declaration of [definition]: same qualified name and number of parameters. Among
     * several such overloads the parameter types decide; if none is spelled alike, the match would be a guess.
     */
    fun find(definition: CppFunction): CppDoc? {
        val candidates = declarations[definition.name].orEmpty().filter {
            it.function.parameterTypes.size == definition.parameterTypes.size &&
                isSamePath(definition.path, it.function.path)
        }
        val matching = if (candidates.size > 1) {
            candidates.filter { it.function.parameterTypes == definition.parameterTypes }
        } else {
            candidates
        }
        return matching.firstNotNullOfOrNull { it.doc }
    }

    /**
     * Compares enclosing scopes. Either side may lack outer namespaces: they can be opened by a macro or be made visible
     * by a `using namespace` directive.
     */
    private fun isSamePath(definition: List<CppScopeName>, declaration: List<CppScopeName>): Boolean {
        val shared = minOf(definition.size, declaration.size)
        return definition.takeLast(shared).map { it.name } == declaration.takeLast(shared).map { it.name } &&
            (definition.dropLast(shared) + declaration.dropLast(shared)).all { it.isNamespace }
    }

    companion object {
        private const val CACHE_SIZE = 64

        /** Headers change rarely, whereas the source files next to them are analyzed on every edit. */
        private val cache = object : LinkedHashMap<String, CppHeaderIndex>(CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, CppHeaderIndex>): Boolean = size > CACHE_SIZE
        }

        /** Returns the index of a header with the given [text], reusing the result for unchanged text. */
        fun of(text: String): CppHeaderIndex {
            synchronized(cache) { cache[text] }?.let { return it }
            return CppHeaderIndex(text).also { synchronized(cache) { cache[text] = it } }
        }
    }
}
