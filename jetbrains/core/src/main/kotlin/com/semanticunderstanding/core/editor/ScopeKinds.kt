package com.semanticunderstanding.core.editor

/** What the lines around a block consist of. */
internal enum class ScopeKind {
    /** Declarations on the top level of a file or namespace. */
    FILE,

    /** Members of a class or the like. */
    MEMBERS,

    /** Statements. */
    CODE,

    /** Branches of a `switch`, `match`, or `when`. */
    CASES,

    /** Arguments, elements, properties, or constants, mostly separated by commas. */
    LIST,

    /** Children of a JSX element. */
    MARKUP,
}

/** Finds out from headers and keywords what a scope consists of and which code can be in it. */
internal object ScopeKinds {

    private class HeaderRule(pattern: String, val kind: ScopeKind) {
        val header = Regex(pattern)
    }

    /**
     * What the braces behind a header (see [CodeLines.headerOf]) contain; the first match counts, and [ScopeKind.CODE] is
     * the default.
     *
     * Kotlin and Java separate the constants of an enum from its members by a semicolon: this is about the constants.
     */
    private val BRACES: Map<String, List<HeaderRule>> = mapOf(
        "cpp" to listOf(
            HeaderRule("""\brequires(?:\(\))?$""", ScopeKind.LIST),
            HeaderRule("""(?:[=(\[,]|\w\[]|\breturn)$""", ScopeKind.LIST),
            HeaderRule("""\bswitch\(\)$""", ScopeKind.CASES),
            HeaderRule(
                """(?:\)|\[])(?: (?:const|noexcept|override|final|mutable|try))*$|->|\b(?:else|do|try)$""",
                ScopeKind.CODE,
            ),
            HeaderRule("""\benum\b""", ScopeKind.LIST),
            HeaderRule("""\bnamespace\b|\bextern$""", ScopeKind.FILE),
            HeaderRule("""\b(?:class|struct|union)\b""", ScopeKind.MEMBERS),
            HeaderRule("""[\w>]$""", ScopeKind.LIST),
        ),
        "java" to listOf(
            HeaderRule("""\bswitch\(\)$""", ScopeKind.CASES),
            HeaderRule("""(?<![.\w])enum \w""", ScopeKind.LIST),
            HeaderRule("""(?<![.\w])(?:class|interface|record) \w|\bnew [\w.<>?, @]+\(\)$""", ScopeKind.MEMBERS),
            HeaderRule("""[=(\[,\]]$""", ScopeKind.LIST),
        ),
        "kotlin" to listOf(
            HeaderRule("""\bwhen(?:\(\))?$""", ScopeKind.CASES),
            HeaderRule("""(?<![.\w:])enum class\b""", ScopeKind.LIST),
            HeaderRule("""(?<![.\w:])(?:class|interface|object)\b""", ScopeKind.MEMBERS),
        ),
        "rust" to listOf(
            HeaderRule("""\bmatch\b""", ScopeKind.CASES),
            // Literal of a struct, whose name is not preceded by a keyword
            HeaderRule(
                """^(?!.*\b(?:if|while|for|match|fn|impl|trait|struct|enum|union|mod|extern)\b)(?:.*(?:[^\w\s>)\]"'] ?|=> ?|\breturn ))?""" +
                    """(?!(?:loop|unsafe|async|const|else|move)\b)[A-Za-z_]\w*(?:::\w+)*(?:(?:::)?<.*>)?$""",
                ScopeKind.LIST,
            ),
            HeaderRule("""^\W*(?:pub(?:\(\))? |unsafe |default )*(?:impl|trait|extern\b(?!.*\bfn))\b""", ScopeKind.MEMBERS),
            HeaderRule("""\bfn\b|->""", ScopeKind.CODE),
            HeaderRule("""!(?: ?\w+)?$|\b(?:struct|enum|union|use)\b|::$""", ScopeKind.LIST),
            HeaderRule("""\bmod \w+$""", ScopeKind.FILE),
            HeaderRule("""\b(?:if|while|for|loop|else|unsafe|async|move|const)\b|\|$""", ScopeKind.CODE),
            HeaderRule("""\b[A-Z]\w*(?:<.*>)?$""", ScopeKind.LIST),
        ),
        "tsjs" to listOf(
            HeaderRule("""\bswitch\(\)$""", ScopeKind.CASES),
            HeaderRule("""\bcase\b.*:$|\bdefault:$""", ScopeKind.CODE),
            HeaderRule(
                """(?:[=(\[,:?<|&]|\b(?:const|let|var|return|default|export|import|type|new|yield|await|in|of))$""",
                ScopeKind.LIST,
            ),
            HeaderRule("""(?<![.\w$])(?:interface|enum) \w""", ScopeKind.LIST),
            HeaderRule("""(?<![.\w$])class\b(?! ?=)""", ScopeKind.MEMBERS),
            HeaderRule("""(?<![.\w$])(?:namespace|module)(?: |$)|\bdeclare global$""", ScopeKind.FILE),
            HeaderRule("""^[^)]*(?<!=)>$""", ScopeKind.LIST),
        ),
    )

    /** Languages in which a `;` separates the constants of an enum from its other members. */
    private val ENUMS_WITH_MEMBERS = setOf("java", "kotlin")
    private val ENUM = Regex("""\benum\b""")

    private const val MODIFIER =
        """(?:public|protected|private|internal|abstract|final|sealed|non-sealed|static|strictfp|open|data|value|inner|""" +
            """inline|suspend|tailrec|operator|infix|const|lateinit|override|expect|actual|external|fun)"""
    private const val MODIFIERS = """(?:$MODIFIER\s+)*"""

    /** Line consisting of modifiers whose declaration stands below. */
    val KOTLIN_MODIFIERS = Regex("""\s*$MODIFIER(?:\s+$MODIFIER)*""")
    private val KOTLIN_DECLARATION =
        Regex("""^$MODIFIERS(?:fun|val|var|class|interface|object|enum|annotation|typealias)\b""")

    /** Annotations, attributes, and template headers in front of a declaration on the same line. */
    private val ANNOTATIONS = Regex(
        """^(?:(?:@(?!interface\b)[\w.:]+(?:\((?:[^()]|\([^()]*\))*\))?|\[\[.*?]]|#\[.*?]|template ?<.*?>(?= ?[a-z]))\s*)+""",
    )

    /** Code that can stand in several kinds of scopes, by how it begins without its annotations. */
    private class ExchangeRule(pattern: String, vararg val scopes: ScopeKind) {
        val code = Regex(pattern)
    }

    private const val RUST_MODIFIERS =
        """^(?:pub(?:\([^)]*\))?\s+)?(?:(?:const|async|unsafe|extern(?:\s*"\w*")?)\s+)*"""

    private val EXCHANGEABLE: Map<String, List<ExchangeRule>> = mapOf(
        "cpp" to listOf(
            // Not "struct A b;", which is a field or variable
            ExchangeRule(
                """^(?:typedef |(?!(?:class|struct|union|enum)\s+(?!class\b|struct\b)[\w:]+(?:<.*>)?[\s*&]+\w+\s*[;,\[]))""" +
                    """(?:class|struct|union|enum|using)\b(?!.*[)=])""",
                ScopeKind.FILE, ScopeKind.MEMBERS, ScopeKind.CODE,
            ),
        ),
        "java" to listOf(
            ExchangeRule("""^$MODIFIERS(?:class|interface|enum|record|@interface)\b""", ScopeKind.FILE, ScopeKind.MEMBERS),
        ),
        "kotlin" to listOf(
            ExchangeRule(KOTLIN_DECLARATION.pattern, ScopeKind.FILE, ScopeKind.MEMBERS),
            ExchangeRule(
                """^(?:(?:suspend|inline|tailrec|data)\s+)*(?:fun|class)\b""",
                ScopeKind.FILE, ScopeKind.MEMBERS, ScopeKind.CODE,
            ),
        ),
        "rust" to listOf(
            ExchangeRule(
                """$RUST_MODIFIERS(?:fn|struct|enum|union|trait|impl|mod|use|static|const|type)\b""",
                ScopeKind.FILE, ScopeKind.CODE,
            ),
            ExchangeRule("""$RUST_MODIFIERS(?:fn|const|type)\b""", ScopeKind.FILE, ScopeKind.MEMBERS, ScopeKind.CODE),
        ),
        "tsjs" to listOf(
            ExchangeRule("""^(?!(?:export|import|declare)\b)""", ScopeKind.FILE, ScopeKind.CODE),
        ),
    )

    /** Constructor, destructor, or static initializer, which only makes sense in its own class. */
    private val CONSTRUCTOR: Map<String, Regex> = mapOf(
        "cpp" to Regex("""^(?:(?:explicit|constexpr|inline|virtual)\s+)*~?\w+\s*\("""),
        "java" to Regex("""^(?:(?:public|protected|private)\s+)?\w+\s*[({]"""),
        "kotlin" to Regex("""^(?:\w+\s+)?constructor\s*\("""),
        "tsjs" to Regex("""^(?:\w+\s+)?constructor\s*\("""),
    )

    /** Labels in front of the statements of a branch. */
    val CASE_LABEL = Regex("""^(?:case|default)\b""")
    private val ARROW = Regex("""^(?:case|default)\b[^:]*->""")
    private val PYTHON_MATCH = Regex("""^match\b.*:$""")

    /** Languages whose branches do not have scopes of their own. */
    private val LABELLED_BRANCHES = setOf("cpp", "java", "tsjs")

    /** Beginning of a JSX tag, or the end of one that spans several lines. */
    private val MARKUP_TAG = Regex("""^(?:<(?:>|[A-Za-z])|>$)""")
    private val TAG_END = Regex("""(?<!=)>$""")

    /** Beginning of a line that JavaScript may join with the one above it. */
    private val JOINING_START = Regex("""^[(\[`]""")
    private val EXPRESSION_END = Regex("""[\w$)\]"'`]$""")

    /** Header of braces behind which a statement is complete: a block, declaration, or control structure. */
    private val STATEMENT_WITH_BODY = Regex(
        """^\W*(?:\w+:)?$|^\W*(?:(?:export|default|async|abstract|declare|const) )*""" +
            """(?:function|class|interface|enum|namespace|module|if|for|while|do|else|try|catch|finally|switch)\b""",
    )

    /** The kind of scope that the block beginning with the line of code [line] is in. */
    fun scopeKindAt(code: CodeLines, line: Int): ScopeKind {
        val text = code.headOf(line)
        val bracket = code.bracketAround(line)
        if (code.isIndentationBased) {
            val header = lineAround(code, line)?.let { code.codeOf(it).trim() }.orEmpty()
            return when {
                bracket != null -> ScopeKind.LIST
                CASE_LABEL.containsMatchIn(text) && PYTHON_MATCH.containsMatchIn(header) -> ScopeKind.CASES
                else -> ScopeKind.CODE
            }
        }
        val tag = if (code.languageId == "tsjs") lineAround(code, line) else null
        if (tag != null && MARKUP_TAG.containsMatchIn(code.textOf(tag))) {
            return if (isTagClosed(code, tag, line)) ScopeKind.MARKUP else ScopeKind.LIST
        }
        if (bracket == null) {
            val isStatement = code.languageId == "kotlin" && !isKotlinDeclaration(text)
            return if (isStatement) ScopeKind.CODE else ScopeKind.FILE
        }
        return kindInBracket(code, bracket, line, isCase = CASE_LABEL.containsMatchIn(text))
    }

    /** Whether a Kotlin declaration begins with [text], which may have annotations in front of it. */
    fun isKotlinDeclaration(text: String): Boolean =
        KOTLIN_DECLARATION.containsMatchIn(text.replace(ANNOTATIONS, ""))

    /** What stands before [line] in the scope [bracket] opens; [isCase] tells labels from the statements below them. */
    fun kindInBracket(code: CodeLines, bracket: Bracket, line: Int, isCase: Boolean): ScopeKind {
        val kind = kindOfBracket(code, bracket)
        val end = if (kind == ScopeKind.LIST) endOfConstants(code, bracket) else null
        return when {
            end != null && line > end -> ScopeKind.MEMBERS
            kind == ScopeKind.CASES && code.languageId in LABELLED_BRANCHES && !isCase -> ScopeKind.CODE
            else -> kind
        }
    }

    /**
     * Whether the JSX tag beginning on the line [tag] ends above [line], which is one of its children then and not an
     * attribute.
     */
    private fun isTagClosed(code: CodeLines, tag: Int, line: Int): Boolean =
        (tag until line).any { code.depthOf(it + 1) == code.depthOf(tag) && TAG_END.containsMatchIn(code.codeOf(it)) }

    /** Whether [line] begins a branch of a `switch` whose statements are only told apart by labels. */
    fun isCaseLabel(code: CodeLines, line: Int): Boolean =
        code.languageId in LABELLED_BRANCHES && CASE_LABEL.containsMatchIn(code.textOf(line))

    /** Whether the label on [line] is followed by an arrow, behind which there is a single statement. */
    fun isArrow(code: CodeLines, line: Int): Boolean = ARROW.containsMatchIn(code.codeOf(line).trim())

    /** The closest line of code above [line] between the same brackets that is indented less, if there is one. */
    fun lineAround(code: CodeLines, line: Int): Int? {
        val bracket = code.bracketAround(line)
        return (line - 1 downTo 0).asSequence()
            .takeWhile { code.depthOf(it) >= (bracket?.depth ?: 0) }
            .firstOrNull { above ->
                val isAligned = code.startsInCode(above) &&
                    !code.hasNoCode(above) &&
                    !code.isDirective(above) &&
                    !code.isSpliced(above)
                isAligned && code.bracketAround(above) === bracket && code.indentOf(above) < code.indentOf(line)
            }
    }

    /** Line of the semicolon between the constants of an enum and its other members, if [bracket] opens one with both. */
    fun endOfConstants(code: CodeLines, bracket: Bracket): Int? =
        if (opensEnum(code, bracket)) code.semicolonIn(bracket) else null

    /** Whether [bracket] opens an enum whose constants can have members of their own. */
    private fun opensEnum(code: CodeLines, bracket: Bracket): Boolean =
        code.languageId in ENUMS_WITH_MEMBERS && bracket.char == '{' && ENUM.containsMatchIn(code.headerOf(bracket))

    private fun kindOfBracket(code: CodeLines, bracket: Bracket): ScopeKind {
        if (bracket.char != '{') return ScopeKind.LIST
        val header = code.headerOf(bracket)
        val outer = bracket.outer
        if (outer != null) {
            if (header == "{" && kindOfBracket(code, outer) == ScopeKind.LIST) return ScopeKind.LIST
            val isInConstant = opensEnum(code, outer) && bracket.line <= (code.semicolonIn(outer) ?: Int.MAX_VALUE)
            if (isInConstant) return ScopeKind.MEMBERS
        }
        return BRACES[code.languageId]?.find { it.header.containsMatchIn(header) }?.kind ?: ScopeKind.CODE
    }

    /** Whether code of a scope of the kind [from] that begins with [text] can also stand in another scope of the kind [to]. */
    fun canChangeScope(languageId: String, text: String, from: ScopeKind, to: ScopeKind): Boolean {
        val code = text.replace(ANNOTATIONS, "")
        if (from == to) {
            val isConstructor =
                from == ScopeKind.MEMBERS && CONSTRUCTOR[languageId]?.containsMatchIn(code) == true
            return from != ScopeKind.LIST && from != ScopeKind.CASES && !isConstructor
        }
        return EXCHANGEABLE[languageId].orEmpty()
            .any { from in it.scopes && to in it.scopes && it.code.containsMatchIn(code) }
    }

    /**
     * The number of statements in a script that JavaScript takes for the rest of the one above them, because that does not
     * end with a semicolon and they begin with a bracket or template literal.
     */
    fun countJoinedStatements(code: CodeLines): Int = code.lines.indices.count { line ->
        val isCandidate =
            code.startsInCode(line) && !code.hasNoCode(line) && JOINING_START.containsMatchIn(code.textOf(line))
        val above = if (isCandidate) code.previousCodeLine(line) else null
        above != null &&
            scopeKindAt(code, line).let { it == ScopeKind.FILE || it == ScopeKind.CODE } &&
            endsWithExpression(code, above)
    }

    private fun endsWithExpression(code: CodeLines, line: Int): Boolean {
        val bracket = code.bracketClosedBy(line)
        return if (bracket?.char == '{') {
            !STATEMENT_WITH_BODY.containsMatchIn(code.headerOf(bracket))
        } else {
            EXPRESSION_END.containsMatchIn(code.codeOf(line))
        }
    }
}
