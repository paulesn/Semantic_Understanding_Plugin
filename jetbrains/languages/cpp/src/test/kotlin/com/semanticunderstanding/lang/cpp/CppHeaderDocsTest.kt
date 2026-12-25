package com.semanticunderstanding.lang.cpp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CppHeaderDocsTest {

    private val requestedPaths = mutableListOf<String>()

    /** Descriptions given to the functions of [source] when [headers] exist relative to it. */
    private fun describe(
        source: String,
        headers: Map<String, String>,
        fileName: String = "net.cpp",
    ): List<Pair<String, String?>> {
        val text = source.trimIndent()
        val structure = CppStructureScanner.scan(text)
        val docs = CppHeaderDocs(fileName, structure.quotedIncludes) { path ->
            requestedPaths.add(path)
            headers[path]?.trimIndent()
        }
        return CppBlockExtractor.extract(structure, text.lines(), docs)
            .filter { it.symbolName != null }
            .map { it.summary to it.externalDescriptionSource }
    }

    @Test
    fun `searches conventional places before other includes`() {
        val source = """
            #include <vector>
            #include "util/log.h"
            #include "net/net.h"
            void send() {
            }
        """
        val header = "/// %s\nvoid send();"
        val found = listOf(
            "net.h", "net.hxx", "../include/net.h", "../inc/net.hh", "include/net.hpp", "net/net.h", "../include/net/net.h",
            "util/log.h",
        )

        for (path in found) {
            val headers = mapOf(path to header.format(path))
            assertEquals(path, listOf(path to path.substringAfterLast('/')), describe(source, headers))
        }
        val all = found.associateWith { header.format(it) }
        for (index in found.indices) {
            assertEquals(found[index], describe(source, all - found.take(index).toSet()).single().first)
        }
        assertTrue(requestedPaths.none { "vector" in it })
    }

    @Test
    fun `continues with the next header until documentation is found`() {
        val headers = mapOf("net.h" to "void send();", "other.h" to "/// Sends\nvoid send();")

        assertEquals(listOf("Sends" to "other.h"), describe("#include \"other.h\"\nvoid send() {\n}", headers))
    }

    @Test
    fun `matches enclosing scopes`() {
        val header = """
            namespace net {
            /// Free
            void close();
            class Socket {
                /// Method
                void close();
                struct Options {
                    /// Nested
                    void close();
                };
            };
            template <typename T> struct Pool {
                /// Templated
                T* take();
            };
            }
        """

        assertEquals(
            listOf(
                "Free" to "net.h", "Method" to "net.h", "Method" to "net.h", "Nested" to "net.h", "Templated" to "net.h",
                "Other::close(...)" to null, "Socket::open(...)" to null,
            ),
            describe(
                """
                void net::close() {
                }
                void net::Socket::close() {
                }
                using namespace net;
                void Socket::close() {
                }
                void Socket::Options::close() {
                }
                template <typename T>
                T* Pool<T>::take() {
                }
                void Other::close() {
                }
                void Socket::open() {
                }
                """,
                mapOf("net.h" to header),
            ),
        )
    }

    @Test
    fun `does not mistake a method for a free function or a private one for a public one`() {
        val headers = mapOf("net.h" to "class A {\n/// Method\nvoid run();\n};\n/// Public\nvoid stop();")

        val source = """
            void run() {
            }
            static void stop() {
            }
            namespace hidden { namespace {
            void stop() {
            }
            } }
        """

        assertEquals(
            listOf("run(...)" to null, "stop(...)" to null, "namespace hidden" to null, "stop(...)" to null),
            describe(source, headers),
        )
    }

    @Test
    fun `chooses overloads by parameters`() {
        val header = """
            /// None
            void f(void);
            /// Integer
            void f(int value);
            /// Text
            void f(const std::map<int, int>& text = {});
            /// Two
            void f(int a, int b = 2);
            /// Constant
            int g(long) const;
            /// Array
            void h(int values[], void (*callback)(int, int));
        """

        assertEquals(
            listOf("None", "Text", "Integer", "Two", "f(...)", "f(...)", "Constant", "Array"),
            describe(
                """
                void f() {
                }
                void f(const std::map<int, int>& other) {
                }
                void f(int) {
                }
                void f(int x, int y) {
                }
                void f(double x) {
                }
                void f(int x, int y, int z) {
                }
                int g(std::int64_t x) const {
                }
                void h(int* values, void (*callback)(int, int)) {
                }
                """,
                mapOf("net.h" to header),
            ).map { it.first },
        )
    }

    @Test
    fun `own comments win over the header`() {
        val block = CppStructureScanner.scan("// Own\nvoid send() {\n}").let { structure ->
            val docs = CppHeaderDocs("net.cpp", emptyList()) { "/// Header\n/// @return X\nvoid send();" }
            CppBlockExtractor.extract(structure, listOf("// Own", "void send() {", "}"), docs).single()
        }

        assertEquals("Own", block.summary)
        assertTrue(block.hasExplicitDescription)
        assertNull(block.externalDescriptionSource)
    }

    @Test
    fun `reads nothing without undocumented functions`() {
        describe("/// Documented\nvoid send() {\n}\nstruct A {\n};", mapOf("net.h" to "/// Header\nvoid send();"))

        assertEquals(emptyList<String>(), requestedPaths)
    }

    @Test
    fun `knows source files by extension`() {
        assertTrue(listOf("a.cpp", "a.C", "a.inl", "a.b.cu").all(CppHeaderDocs::isSourceFile))
        assertTrue(listOf("a.h", "a.hpp", "a.cppm", "cpp").none(CppHeaderDocs::isSourceFile))
    }
}
