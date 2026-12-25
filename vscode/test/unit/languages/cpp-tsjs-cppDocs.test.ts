import assert from 'node:assert/strict';
import { test } from 'node:test';
import { SourceText } from '../../../src/core/source.ts';
import { cpp } from '../../../src/languages/cpp.ts';
import { extractCppBlocks } from '../../../src/languages/cpp/blockExtractor.ts';
import { type CppDoc, DocComments } from '../../../src/languages/cpp/docComments.ts';
import { HeaderDocs, isSourceFile } from '../../../src/languages/cpp/headerDocs.ts';
import { tokenize } from '../../../src/languages/cpp/lexer.ts';
import { quotedIncludes } from '../../../src/languages/cpp/structure.ts';
import { scanStructure } from '../../../src/languages/cpp/structureScanner.ts';
import { parseSource } from '../paritySupport.ts';
import { linesOf, trimIndent } from '../textSupport.ts';

// region Comments

/** Description of the code on the last line of `source`. */
function docAbove(source: string): CppDoc | undefined {
    const lines = linesOf(source);
    return new DocComments(tokenize(lines.join('\n')).comments, lines).above(lines.length - 1);
}

test('cpp: understands every comment style', () => {
    const lines = ['/// Reads.', '//! Reads.', '// Reads.'];
    for (const comment of [...lines, '/** Reads. */', '/*! Reads. */', '/* Reads. */', '/**\n * Reads.\n **/']) {
        assert.deepEqual(docAbove(`${comment}\nvoid read();`)?.prose, ['Reads.'], comment);
    }
});

test('cpp: renders documentation commands as details', () => {
    const doc = docAbove(String.raw`
        /*!
         * \file reader.hpp
         * \private
         * \headerfile reader.hpp <io/reader.hpp>
         * \brief Reads the \p size next bytes
         *        into a buffer.
         * \param[in] size: Number of bytes,
         *        at most 1024
         * \param out
         * \return The number of bytes read,
         *
         * Blocks until data is available.
         * \retval -1 on failure
         * \pre The reader is open.
         * \code{.cpp}
         * read(1, buffer);
         * \endcode
         * \see \ref write
         */
        void read();
    `);
    assert.deepEqual(doc?.prose, ['Reads the size next bytes', 'into a buffer.', 'Blocks until data is available.']);
    assert.deepEqual(doc.details, [
        'Parameter size: Number of bytes, at most 1024',
        'Parameter out',
        'Returns The number of bytes read,',
        'Returns -1: on failure',
        'Precondition: The reader is open.',
        'See: write',
    ]);
});

test('cpp: comments must be directly above and belong to the code below', () => {
    for (const source of [
        '// Separate\n\nvoid run();',
        'int x; // Trailing\nvoid run();',
        'int x; /* Trailing\n */\nvoid run();',
        '///< Documents the previous member\nvoid run();',
        '// endregion\nvoid run();',
        '// SPDX-License-Identifier: MIT\n// Reads.\nvoid run();',
        '// Copyright (c) 2024 Someone\nvoid run();',
    ]) {
        assert.equal(docAbove(source), undefined, source);
    }
});

test('cpp: lines below a step marker describe the step', () => {
    assert.equal(docAbove('// @step: Load\n// Reads the file.\nif (x) {'), undefined);
    assert.deepEqual(docAbove('// @end\n// Parse it\nif (x) {')?.prose, ['Parse it']);
});

test('cpp: looks past remarks for tools and at the closest style only', () => {
    const doc = docAbove('// Section\n/// Reads.\n// NOLINTNEXTLINE(foo)\n// ----\nvoid run();');
    assert.deepEqual(doc?.prose, ['Reads.']);
    assert.equal(doc.lines.start, 1);
    assert.equal(docAbove('// clang-format off\nvoid run();'), undefined);
});

test('cpp: a description begins below rulers and directives', () => {
    const linesOfDoc = (source: string) => docAbove(source)?.lines;
    assert.deepEqual(linesOfDoc('// ----\n// Reads\n// the file.\n// ----\nvoid run();'), { start: 1, end: 3 });
    assert.deepEqual(linesOfDoc('// NOLINTBEGIN\n// Reads.\nvoid run();'), { start: 1, end: 1 });
    assert.deepEqual(linesOfDoc('/**\n * Reads.\n */\nvoid run();'), { start: 0, end: 2 });
    const details = '// clang-format off\n/// ----\n/// @param a Used\n// NOLINTNEXTLINE\nint size(int a);';
    assert.deepEqual(linesOfDoc(details), { start: 2, end: 3 });
});

test('cpp: a description goes above commands that say nothing', () => {
    assert.deepEqual(docAbove('// ----\n/// \\ingroup io\n// NOLINTNEXTLINE\nvoid run();')?.lines, { start: 1, end: 2 });
    assert.deepEqual(docAbove('/// \\code\n/// run();\n/// \\endcode\nvoid run();')?.lines, { start: 0, end: 2 });
    assert.deepEqual(docAbove('/// \\ingroup io\nvoid run();')?.prose, []);
    assert.equal(docAbove('///\n// ----\nvoid run();'), undefined);
});

test('cpp: a return description stands in for missing prose', () => {
    const doc = docAbove('/// @param a Ignored\n/// @return the size\nint size(int a);');
    assert.deepEqual(doc?.prose, ['Returns the size']);
    assert.deepEqual(doc.details, ['Parameter a: Ignored']);

    const parametersOnly = docAbove('/// @param a Used\nint size(int a);');
    assert.deepEqual(parametersOnly?.prose, []);
    assert.deepEqual(parametersOnly.details, ['Parameter a: Used']);
});

// endregion

// region Headers

/** Summary and origin of the functions in `source` when `headers` exist relative to it. */
function describe(
    source: string,
    headers: Readonly<Record<string, string>>,
    requestedPaths: string[] = [],
): [string, string | undefined][] {
    const text = new SourceText(trimIndent(source));
    const structure = scanStructure(text.text);
    const docs = new HeaderDocs('net.cpp', quotedIncludes(structure.stream), (path) => {
        requestedPaths.push(path);
        const header = headers[path];
        return header === undefined ? undefined : trimIndent(header);
    });
    return extractCppBlocks(structure, text.lines, docs)
        .filter((block) => block.symbolName !== undefined)
        .map((block) => [block.summary, block.externalDescriptionSource]);
}

test('cpp: searches conventional places before other includes', () => {
    const source = `
        #include <vector>
        #include "util/log.h"
        #include "net/net.h"
        void send() {
        }
    `;
    const paths = [
        ...['net.h', 'net.hxx', '../include/net.h', '../inc/net.hh', 'include/net.hpp', 'net/net.h'],
        ...['../include/net/net.h', 'util/log.h'],
    ];
    const headers = paths.map((path): [string, string] => [path, `/// ${path}\nvoid send();`]);
    const requested: string[] = [];
    for (const [index, path] of paths.entries()) {
        const name = path.slice(path.lastIndexOf('/') + 1);
        assert.deepEqual(describe(source, Object.fromEntries(headers.slice(index, index + 1)), requested), [[path, name]]);
        assert.deepEqual(describe(source, Object.fromEntries(headers.slice(index)), requested), [[path, name]]);
    }
    assert.ok(requested.every((path) => !path.includes('vector')));
});

test('cpp: continues with the next header until documentation is found', () => {
    const headers = { 'net.h': 'void send();', 'other.h': '/// Sends\nvoid send();' };
    assert.deepEqual(describe('#include "other.h"\nvoid send() {\n}', headers), [['Sends', 'other.h']]);
});

test('cpp: header documentation must belong to the same scope', () => {
    const header = `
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
    `;
    const source = `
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
    `;
    assert.deepEqual(describe(source, { 'net.h': header }), [
        ['Free', 'net.h'],
        ['Method', 'net.h'],
        ['Method', 'net.h'],
        ['Nested', 'net.h'],
        ['Templated', 'net.h'],
        ['Other::close(...)', undefined],
        ['Socket::open(...)', undefined],
    ]);
});

test('cpp: does not mistake a method for a free function or a private one for a public one', () => {
    const source = `
        void run() {
        }
        static void stop() {
        }
        namespace hidden { namespace {
        void stop() {
        }
        } }
    `;
    assert.deepEqual(describe(source, { 'net.h': 'class A {\n/// Method\nvoid run();\n};\n/// Public\nvoid stop();' }), [
        ['run(...)', undefined],
        ['stop(...)', undefined],
        ['namespace hidden', undefined],
        ['stop(...)', undefined],
    ]);
});

test('cpp: chooses overloads by parameters', () => {
    const header = `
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
    `;
    const source = `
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
    `;
    assert.deepEqual(
        describe(source, { 'net.h': header }).map(([summary]) => summary),
        ['None', 'Text', 'Integer', 'Two', 'f(...)', 'f(...)', 'Constant', 'Array'],
    );
});

test('cpp: own comments win over the header', () => {
    assert.deepEqual(describe('// Own\nvoid send() {\n}', { 'net.h': '/// Header\n/// @return X\nvoid send();' }), [['Own', undefined]]);
});

test('cpp: reads no headers without undocumented functions', () => {
    const requested: string[] = [];
    describe('/// Documented\nvoid send() {\n}\nstruct A {\n};', { 'net.h': '/// Header\nvoid send();' }, requested);
    assert.deepEqual(requested, []);
});

test('cpp: knows source files by extension', () => {
    assert.ok(['a.cpp', 'a.C', 'a.inl', 'a.b.cu'].every(isSourceFile));
    assert.ok(!['a.h', 'a.hpp', 'a.cppm', 'cpp'].some(isSourceFile));
});

test('cpp: documentation in headers with Windows line breaks is found', async () => {
    const source = await parseSource(cpp, 'net.cpp', 'int send() {\r\n    return 1;\r\n}');
    const header = '/// Sends data\r\n/// @return Bytes sent\r\nint send();';
    const readRelative = (path: string): string | undefined => (path === '../include/net.hpp' ? header : undefined);
    const [block] = cpp.extractBlocks(source, { fileName: 'net.cpp', readRelative });
    assert.equal(block?.summary, 'Sends data');
    assert.equal(block.externalDescriptionSource, 'net.hpp');
    assert.deepEqual(block.details, ['Returns Bytes sent']);
    assert.equal(block.hasExplicitDescription, false);
    // Headers do not inherit descriptions themselves
    assert.equal(cpp.extractBlocks(source, { fileName: 'net.h', readRelative })[0]?.summary, 'send(...)');
});

// endregion
