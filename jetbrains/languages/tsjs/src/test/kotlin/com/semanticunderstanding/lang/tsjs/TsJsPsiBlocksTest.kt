package com.semanticunderstanding.lang.tsjs

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock

/** Block extraction in cases the golden files do not cover. */
class TsJsPsiBlocksTest : BasePlatformTestCase() {

    // region Functions

    fun testFunctionsAreNamedByWhatTheyAreAssignedTo() {
        assertBlocks(
            """
            let a = 1, b = () => {
                run();
            };
            module.exports = () => {
                run();
            };
            exports.c = async function named() {
                run();
            };
            const d = (() => {
                run();
            }) as Handler;
            table['e'] = () => {
                run();
            };
            """,
            "0-2 FUNCTION b(...)",
            "3-5 FUNCTION exports(...)",
            "6-8 FUNCTION c(...)",
            "9-11 FUNCTION d(...)",
            "12-14 FUNCTION table['e'](...)",
        )
    }

    fun testWrappedFunctionsKeepTheirName() {
        val blocks = blocks(
            """
            const Panel = React.memo(React.forwardRef((props, ref) => {
                return null;
            }));
            export default memo(function Page() {
                return null;
            });
            const search = debounce((query) => {
                load(query);
            }, 300);
            const rows = items.map((item) => {
                return item.id;
            });
            """,
        )
        assertEquals(
            listOf(
                "FUNCTION Panel(...)",
                "FUNCTION function Page(...)",
                "FUNCTION search(...)",
                "CLOSURE (item) => { ... }",
            ),
            blocks.map { "${it.kind} ${it.summary}" },
        )
        assertEquals("const Panel = React.memo(React.forwardRef((props, ref)", blocks.first().header)
    }

    fun testAnonymousDefaultExports() {
        val blocks = blocks(
            """
            /** Renders the page. */
            export default async (request) => {
                await render(request);
            };
            """,
        )
        val block = blocks.single()
        assertEquals("Renders the page.", block.summary)
        assertEquals("export default async (request)", block.header)
        assertEquals("default", block.symbolName)
        assertEquals("0-3", "${block.startLine}-${block.endLine}")
    }

    fun testExpressionBodies() {
        assertBlocks(
            """
            const short = items.map((item) =>
                item.id);
            const long = items.map((item) => ({
                id: item.id,
            }));
            const sum = (a, b) =>
                a + b;
            """,
            "2-4 CLOSURE (item) => ...",
            "5-6 FUNCTION sum(...)",
        )
    }

    fun testCurriedFunctionsAreOneBlock() {
        val source = """
            const logger = (store) => (next) => (action) => {
                next(action);
            };
            use((store) => (next) => {
                next(store);
            });
            """
        assertBlocks(source, "0-2 FUNCTION logger(...)", "3-5 CLOSURE (store) => (next) => { ... }")
        assertEquals("const logger = (store) => (next) => (action)", blocks(source).first().header)
    }

    fun testSignaturesWithoutBodyAreNotBlocks() {
        assertBlocks(
            """
            declare function load(
                id: string,
            ): Promise<User>;
            abstract class A {
                abstract run(
                    id: string,
                ): void;
            }
            let create: new (
                id: string,
            ) => User;
            """,
            "3-7 TYPE class A",
        )
    }

    fun testDefaultsOfDestructuredVariablesAreNamed() {
        assertBlocks(
            """
            const {
                a = () => {
                    run();
                },
                b: c = () => {
                    run();
                },
                d: { e = function () {
                    run();
                } },
            } = options, [f = {
                g: 1,
                h: 2,
                i: 3,
            }] = options;
            function j({
                k = () => {
                    run();
                },
            }) {}
            """,
            "1-3 FUNCTION a(...)",
            "4-6 FUNCTION c(...)",
            "7-9 FUNCTION e(...)",
            "10-14 DSL f = {…}",
            "15-19 FUNCTION function j(...)",
            "16-18 CLOSURE () => { ... }",
        )
    }

    fun testParameterDefaultsAreAnonymous() {
        assertBlocks(
            """
            function f(callback = () => {
                run();
            }) {}
            """,
            "0-2 FUNCTION function f(...)",
        )
    }

    fun testSpecialMethodNames() {
        assertBlocks(
            """
            class A {
                delete() {
                    run();
                }
                get() {
                    run();
                }
                static async *[Symbol.asyncIterator]() {
                    run();
                }
            }
            """,
            "0-10 TYPE class A",
            "1-3 FUNCTION delete(...)",
            "4-6 FUNCTION get(...)",
            "7-9 FUNCTION [Symbol.asyncIterator](...)",
        )
    }

    // endregion

    // region Descriptions

    fun testJsDocWithOnlyTagsIsNotReplaced() {
        val block = blocks("/** @returns {number} */\nfunction f() {\n    return 1;\n}").single()
        assertFalse(block.hasExplicitDescription)
        assertEquals(1, block.startLine)
        assertEquals(CommentTemplate.LINE_COMMENT, block.commentTemplate)
        assertEquals(listOf("Returns number"), block.details)

        val described = blocks("/** @returns {number} */\n// Counts.\nfunction f() {\n    return 1;\n}").single()
        assertEquals("Counts.", described.summary)
        assertEquals(listOf("Returns number"), described.details)
    }

    fun testDistantAndForeignCommentsAreIgnored() {
        assertEquals(
            listOf("function a(...)", "function b(...)", "function c(...)"),
            blocks(
                """
                /** File overview. */

                function a() {
                }
                /* plain */
                function b() {
                }
                // eslint-disable-next-line complexity
                function c() {
                }
                """,
            ).map { it.summary },
        )
    }

    fun testJsDocBetweenDecorators() {
        val block = blocks(
            """
            class A {
                @Get('/users')
                /** Lists users. */
                list() {
                }
            }
            """,
        ).last()
        assertEquals("Lists users.", block.summary)
        assertEquals("1-4", "${block.startLine}-${block.endLine}")
        assertEquals("list()", block.header)
        assertEquals(listOf("@Get"), block.badges)
    }

    fun testDecoratedOneLinersAreNotBlocks() {
        assertBlocks(
            """
            class A {
                @Input()
                value = {};
                @Get()
                list() { return []; }
            }
            """,
            "0-5 TYPE class A",
        )
    }

    fun testBlocksSharingALineAreDescribedFromTheInside() {
        val blocks = blocks(
            """
            load((data) => {
                // Shown right away
                show(data);
            }, (error) => {
                // Logged only
                // in production
                log(error);
            });
            """,
        )
        assertEquals(
            listOf("0-2 (data) => { ... }", "3-7 Logged only"),
            blocks.map { "${it.startLine}-${it.endLine} ${it.summary}" },
        )
        assertNull("The line above the first callback is free", blocks.first().insertionLine)
        val second = blocks.last()
        assertEquals("in production", second.description)
        assertEquals(4..5, second.docLineRange)
        assertEquals(4, second.insertionLine)
        assertEquals("    ", second.insertionIndent)
    }

    fun testInnerDescriptionsEndAtTheFirstMarker() {
        val source = """
            try {
                load();
            } catch (e) {
                // Expected offline
                // @step: Report
                // Sends the error home.
                report(e);
                // @end
            }
        """.trimIndent()
        val handler = blocks(source).single { it.annotationTargetLine == 2 }
        assertEquals("Expected offline", handler.summary)
        assertEquals("", handler.description)
        assertEquals(3..3, handler.docLineRange)
    }

    fun testStepDescriptionsAreNotReusedInJsx() {
        val source = """
            const a = <div>
                {/* @step: List */}
                {/* One row per item */}
                {items.map((item) => (
                    <b>{item}</b>
                ))}
                {/* @end */}
                {/* Shown to guests */}
                {/* only */}
                {!user && (
                    <Login />
                )}
            </div>;
            """
        val (loop, condition) = blocks(source, "sample.tsx")
        assertFalse(loop.hasExplicitDescription)
        assertEquals("Shown to guests", condition.summary)
        assertEquals("only", condition.description)
        assertEquals("7-11", "${condition.startLine}-${condition.endLine}")
        assertEquals(9, condition.annotationTargetLine)
    }

    // endregion

    // region React and JSX

    fun testHookDependencies() {
        fun hook(call: String) = blocks("$call;").single().let { "${it.summary} ${it.badges} ${it.details}" }
        assertEquals(
            "useEffect(...) [deps[a, b.c, ...rest]] [Depends on: a, b.c, ...rest]",
            hook("useEffect(() => {\n}, [a, b.c, ...rest])"),
        )
        assertEquals("useEffect(...) [deps[]] [Runs once after mounting]", hook("useEffect(() => {\n}, [])"))
        assertEquals("useEffect(...) [] [Runs after every render]", hook("useEffect(() => {\n})"))
        assertEquals("useMemo(...) [deps[]] []", hook("useMemo(() => {\n}, [])"))
        assertEquals("useMemo(...) [] [Depends on: deps]", hook("useMemo(() => {\n}, deps)"))
        assertEquals(
            "useImperativeHandle(...) [deps[a]] [Depends on: a]",
            hook("useImperativeHandle(ref, () => ({\n}), [a])"),
        )
        assertEquals("useReducer(...) [] []", hook("useReducer((state) => {\n}, [])"))
        assertEquals(
            "const { a, b } = useStore(...) [] []",
            hook("const { a, b } = useStore((state) => {\n}, shallow)"),
        )
        assertEquals(
            "useMemo(...) [deps[firstDependency, secondDepend…]] [Depends on: firstDependency, secondDependency]",
            hook("useMemo(() => {\n}, [firstDependency, secondDependency])"),
        )
    }

    fun testHookCallbacksHaveNoBlockOfTheirOwn() {
        assertBlocks(
            """
            const total = useMemo(
                () => {
                    return sum(items);
                },
                [items],
            );
            """,
            "0-5 DSL const total = useMemo(...)",
        )
        assertBlocks(
            "app.use((req) => {\n});\nuser((a) => {\n});",
            "0-1 CLOSURE (req) => { ... }",
            "2-3 CLOSURE (a) => { ... }",
        )
    }

    fun testJsxExpressions() {
        assertBlocks(
            """
            const a = (
                <main>
                    {a && b.c > 1 && (
                        <A.B x={1} />
                    )}
                    {list?.length ? list.map((x) => (
                        <C key={x} />
                    )) : (
                        <></>
                    )}
                    {React.Children.map(children, (child) => (
                        <D>{child}</D>
                    ))}
                    {render(() => {
                        run();
                    })}
                    {
                        plain
                    }
                    <E icon={ok && (
                        <F />
                    )} />
                </main>
            );
            """,
            "2-4 CONTROL_FLOW {a && b.c > 1 && <A.B>}",
            "5-9 CONTROL_FLOW {list?.length ? list.map(…) : <>}",
            "5-7 CLOSURE (x) => ...",
            "10-12 LOOP {React.Children.map(…)}",
            "13-15 CLOSURE () => { ... }",
            fileName = "sample.tsx",
        )
    }

    fun testCommentTemplateFollowsTheLineAboveTheBlock() {
        val blocks = blocks(
            """
            const a = (
                <div onClick={() => {
                    run();
                }}>
                    <b onClick={() => {
                        run();
                    }} />
                    <b
                        onClick={() => {
                            run();
                        }}
                    />
                </div>
            );
            """,
            "sample.jsx",
        )
        assertEquals(
            listOf(CommentTemplate.LINE_COMMENT, CommentTemplate.JSX_COMMENT, CommentTemplate.LINE_COMMENT),
            blocks.map { it.commentTemplate },
        )
    }

    // endregion

    // region Calls and literals

    fun testPromiseChains() {
        assertBlocks(
            """
            fetch(`/api/${'$'}{id}`)
                .then(parse);
            fetch(url).then((response) => {
                show(response);
            });
            Promise.all([
                a(),
            ]).then(show);
            new Promise((resolve) => {
                resolve();
            }).finally(done);
            cache.then;
            """,
            "0-1 ASYNC fetch(`/api/${'$'}{id}`).then()",
            "2-4 ASYNC fetch(url).then()",
            "5-7 ASYNC Promise.all([…]).then()",
            "8-10 ASYNC new Promise(...).finally()",
        )
    }

    fun testPipelinesNeedArrayMethods() {
        assertBlocks(
            """
            const a = db
                .select()
                .from(users)
                .orderBy(id);
            const b = text
                .split(',')
                .map(Number);
            const c = items.map((item) => {
                return item;
            });
            """,
            "4-6 TRANSFORM text.split(',').map()",
            "7-9 CLOSURE (item) => { ... }",
        )
    }

    fun testLiterals() {
        val literal = "{\n    a: 1,\n    b: 2,\n    c: 3,\n}"
        assertBlocks("const a: A = $literal;", "0-4 DSL const a = {…}")
        assertBlocks("const a = <A>$literal;", "0-4 DSL const a = {…}")
        assertBlocks("export = $literal;", "0-4 DSL export = {…}")
        assertBlocks("export default $literal;", "0-4 DSL export default {…}")
        assertBlocks("this.state = $literal;", "0-4 DSL this.state = {…}")
        assertBlocks("class A {\nprivate state = $literal;\n}", "0-6 TYPE class A", "1-5 DSL state = {…}")
        assertBlocks(
            "call($literal);\nconst a = { b: $literal };\nf(() => ($literal));",
            "5-9 DSL const a = {…}",
            "10-14 CLOSURE () => ...",
        )
    }

    fun testConfigurationCalls() {
        val literal = "{\n    a: 1,\n    b: 2,\n    c: 3,\n}"
        assertBlocks("const schema = z.object($literal).partial();", "0-4 DSL const schema = z.object({…}).partial()")
        assertBlocks("const User = new Schema($literal, options);", "0-4 DSL const User = new Schema({…}, options)")
        assertBlocks("const styles = StyleSheet.create($literal);", "0-4 DSL const styles = StyleSheet.create({…})")
        assertBlocks("const { data } = useQuery($literal);", "0-4 DSL const { data } = useQuery({…})")
        assertBlocks("export default defineConfig((env) => ($literal));", "0-4 DSL export default defineConfig(...)")
        assertBlocks("const user = await prisma.user.create($literal);")
        assertBlocks("const small = z.object({\n    a: 1,\n});")
    }

    fun testTests() {
        assertBlocks(
            """
            test('a', { timeout: 10 }, () => {
                run();
            });
            await test.step("b", async () => {
                run();
            });
            const it2 = it('c', () => {
                run();
            });
            context.subscribe(() => {
                run();
            });
            """,
            "0-2 DSL test('a')",
            "3-5 DSL test.step(\"b\")",
            "6-8 CLOSURE () => { ... }",
            "9-11 CLOSURE () => { ... }",
        )
    }

    // endregion

    // region Statements

    fun testCaseGroups() {
        assertBlocks(
            """
            switch (kind) {
                default:
                case 'a':
                    run();
                case 'b': run();
                case 'c':
            }
            """,
            "0-6 CONTROL_FLOW switch (kind)",
            "1-3 CONTROL_FLOW default, 'a': ...",
        )
    }

    fun testSharedBoundaryLinesBelongToTheBlockTheyOpen() {
        assertBlocks(
            """
            try {
                run();
            } catch ({ message }) {
                log(message);
            } finally { done(); }
            """,
            "0-4 ERROR try / catch / finally",
            "2-4 ERROR catch ({ message })",
        )
    }

    fun testKindsOfTypeDeclarations() {
        assertBlocks(
            """
            const A = class B {
                a = 1;
            };
            export default class C {
                a = 1;
            }
            mixin(class extends D {
                a = 1;
            });
            export declare namespace E {
                const a: 1;
            }
            type F = {
                a: 1;
            }
            """,
            "0-2 TYPE class A",
            "3-5 TYPE class C",
            "6-8 CLOSURE class extends D { ... }",
            "9-11 TYPE namespace E",
            "12-14 TYPE type F",
        )
    }

    fun testIncompleteCodeIsTolerated() {
        val snippets = listOf(
            "function", "function (", "const a = (", "const a = () =>\n", "const = () => {\n}", "class {\n}",
            "class A extends {\n}", "interface {\n}", "type\n= A", "type A =\n", "enum {\n}", "namespace {\n}",
            "declare module {\n}", "if (\n) {\n}", "for (\n) {\n}", "for await {\n}", "while\n{\n}", "do {\n}",
            "switch {\ncase\n}", "switch (a) {\ncase 1:\ncase 2:\n}", "try {\n", "try {\n} catch (", "a:\n",
            "@\nclass A {\n}", "@(\n) class A {\n}", "useEffect(() => {\n", "useEffect(\n)", "it(\n", "it('a',\n",
            "Promise.all(\n", "z.object(\n", "a\n.then(\n", "a.map(\n).filter(\n", "const a = <div>\n{",
            "const a = <div>\n{a &&\n}", "const a = <div>\n{a ?\n}</div>", "const a = <\n",
            "const { = {\n\n\n\n}", "export default\n", "module.exports =\n", "/** open", "",
        )
        for (snippet in snippets) {
            for (fileName in listOf("sample.ts", "sample.tsx", "sample.js")) blocks(snippet, fileName)
        }
    }

    // endregion

    private fun assertBlocks(source: String, vararg expected: String, fileName: String = "sample.ts") {
        val actual = blocks(source, fileName).map { "${it.startLine}-${it.endLine} ${it.kind} ${it.summary}" }
        assertEquals(expected.joinToString("\n"), actual.joinToString("\n"))
    }

    private fun blocks(source: String, fileName: String = "sample.ts"): List<SemanticBlock> {
        val file = myFixture.configureByText(fileName, source.trimIndent())
        return TsJsSemanticLanguageSupport().extractPsiBlocks(file, myFixture.editor.document)
    }
}
