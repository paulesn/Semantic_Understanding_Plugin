package com.semanticunderstanding.core.fade

/**
 * Keywords per language id. A keyword under the caret is not a symbol: on a block's first line it must focus
 * the whole block instead.
 *
 * Contextual keywords that are common names (`data`, `value`, `type`, `match`, `from`, ...) are left out, and so
 * are `this`/`self`, whose usages are worth tracing like those of any variable.
 */
object ReservedWords {

    private val BY_LANGUAGE: Map<String, Set<String>> = mapOf(
        "rust" to words(
            """
            as async await break const continue crate dyn else enum extern false fn for if impl in let loop match mod
            move mut pub ref return static struct super trait true type unsafe use where while
            """,
        ),
        "java" to words(
            """
            abstract assert boolean break byte case catch char class const continue default do double else enum extends
            false final finally float for goto if implements import instanceof int interface long native new null
            package private protected public return short static strictfp super switch synchronized throw throws
            transient true try void volatile while
            """,
        ),
        "kotlin" to words(
            """
            abstract as break catch class companion const constructor continue crossinline do else enum false final
            finally for fun if import in infix inline interface internal is lateinit noinline null object operator
            override package private protected public reified return sealed super suspend tailrec throw true try
            typealias typeof val var vararg when where while
            """,
        ),
        "python" to words(
            """
            False None True and as assert async await break class continue def del elif else except finally for from
            global if import in is lambda nonlocal not or pass raise return try while with yield
            """,
        ),
        "cpp" to words(
            """
            alignas alignof asm auto bool break case catch char char16_t char32_t char8_t class co_await co_return
            co_yield concept const const_cast consteval constexpr constinit continue decltype default define delete do
            double dynamic_cast elif else endif enum explicit export extern false final float for friend goto if ifdef
            ifndef include inline int long mutable namespace new noexcept nullptr operator override pragma private
            protected public register reinterpret_cast requires return short signed sizeof static static_assert
            static_cast struct switch template thread_local throw true try typedef typeid typename undef union unsigned
            using virtual void volatile wchar_t while
            """,
        ),
        "tsjs" to words(
            """
            abstract as async await break case catch class const continue debugger declare default delete do else enum
            export extends false finally for function if implements import in infer instanceof interface keyof let new
            null package private protected public readonly return satisfies static super switch throw true try typeof
            var void while with yield
            """,
        ),
    )

    /** Whether [word] is a keyword of the language module [languageId]. */
    fun isReserved(languageId: String?, word: String): Boolean = word in BY_LANGUAGE[languageId].orEmpty()

    private fun words(list: String): Set<String> = list.trim().split(Regex("\\s+")).toSet()
}
