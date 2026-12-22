package com.semanticunderstanding.core.lang

/**
 * Pure helper for extracting and formatting compact annotation/attribute badges
 * (Rust `#[...]`, Java/Kotlin `@...`) for display on collapsed semantic block cards.
 */
object AnnotationBadgeHelper {

    /**
     * Visual tint category for an annotation/attribute text badge pill.
     */
    enum class BadgeTone {
        TEST,
        DEPRECATED,
        ASYNC,
        TRANSACTION,
        DEFAULT,
    }

    /**
     * Semantic icon category mapping common Rust `#[...]` attributes and Java/Kotlin `@...`
     * annotations to custom 14x14 SVG icons under `/icons/badges/`.
     */
    enum class BadgeCategory(val iconPath: String) {
        TEST("/icons/badges/test.svg"),
        TEST_IGNORED("/icons/badges/test_ignored.svg"),
        SHOULD_PANIC("/icons/badges/should_panic.svg"),
        DEPRECATED("/icons/badges/deprecated.svg"),
        ASYNC("/icons/badges/async.svg"),
        DERIVE("/icons/badges/derive.svg"),
        CFG("/icons/badges/cfg.svg"),
        LINT("/icons/badges/lint.svg"),
        MUST_USE("/icons/badges/must_use.svg"),
        PERF("/icons/badges/perf.svg"),
        FFI("/icons/badges/ffi.svg"),
        TRACING("/icons/badges/tracing.svg"),
        WEB("/icons/badges/web.svg"),
        OVERRIDE("/icons/badges/override.svg"),
        DATABASE("/icons/badges/database.svg"),
        SECURITY("/icons/badges/security.svg"),
        DI("/icons/badges/di.svg"),
        CACHE("/icons/badges/cache.svg"),
        UI("/icons/badges/ui.svg"),
        VALIDATION("/icons/badges/validation.svg"),
        GENERIC("/icons/badges/generic.svg"),
    }

    /**
     * Pair of a compact display label (e.g., `#[deprecated]`, `@Transactional`) and the
     * full un-truncated source annotation (e.g., `#[deprecated(since = "0.2.0")]`).
     */
    data class ExtractedAnnotation(
        val compact: String,
        val full: String,
    )

    private val rustAttrRegex = Regex("""#\[([^\]]+)]""")
    private val atAnnotationRegex = Regex("""@([A-Za-z_][A-Za-z0-9_.]*)""")

    /**
     * Extracts compact Rust `#[...]` attribute badges belonging to a declaration spanning
     * [elementStartLine]..[endLine].
     */
    fun extractRustAttributesFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): List<String> = extractRustAnnotationsDetailed(lines, elementStartLine, endLine).map { it.compact }.distinct()

    /**
     * Extracts both compact labels and full source text for Rust `#[...]` attributes
     * belonging to a declaration spanning [elementStartLine]..[endLine].
     */
    fun extractRustAnnotationsDetailed(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): List<ExtractedAnnotation> {
        if (elementStartLine !in lines.indices) return emptyList()
        val rawAttrs = mutableListOf<ExtractedAnnotation>()

        // 1. Scan backward above elementStartLine for attributes (skipping doc comments)
        var back = elementStartLine - 1
        val aboveAttrs = mutableListOf<String>()
        while (back >= 0) {
            val trimmed = lines[back].trim()
            when {
                trimmed.startsWith("#[") -> {
                    aboveAttrs.add(0, trimmed)
                    back--
                }
                trimmed.startsWith("///") || trimmed.startsWith("//") -> back--
                else -> break
            }
        }
        aboveAttrs.forEach { collectRustAttrsFromLine(it, rawAttrs) }

        // 2. Scan forward from elementStartLine until declaration code starts
        val maxForward = endLine.coerceAtMost(lines.lastIndex)
        var line = elementStartLine
        while (line <= maxForward) {
            val trimmed = lines[line].trim()
            when {
                trimmed.startsWith("#[") -> {
                    collectRustAttrsFromLine(trimmed, rawAttrs)
                    line++
                }
                trimmed.startsWith("///") || trimmed.startsWith("//") || trimmed.isEmpty() -> line++
                else -> break
            }
        }

        return rawAttrs.distinctBy { it.full }
    }

    /**
     * Extracts compact `@Annotation` badges (Java / Kotlin) belonging to a declaration spanning
     * [elementStartLine]..[endLine].
     */
    fun extractAtAnnotationsFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): List<String> = extractAtAnnotationsDetailed(lines, elementStartLine, endLine).map { it.compact }.distinct()

    /**
     * Extracts both compact labels and full source text for `@Annotation` lines (Java / Kotlin)
     * belonging to a declaration spanning [elementStartLine]..[endLine].
     */
    fun extractAtAnnotationsDetailed(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): List<ExtractedAnnotation> {
        if (elementStartLine !in lines.indices) return emptyList()
        val badges = mutableListOf<ExtractedAnnotation>()

        // 1. Scan backward above elementStartLine for @Annotation lines
        var back = elementStartLine - 1
        val aboveLines = mutableListOf<String>()
        while (back >= 0) {
            val trimmed = lines[back].trim()
            if (trimmed.startsWith("@")) {
                aboveLines.add(0, trimmed)
                back--
            } else {
                break
            }
        }
        aboveLines.forEach { collectAtAnnotationsFromLine(it, badges) }

        // 2. Scan forward from elementStartLine (skipping /** ... */ doc blocks and // comments)
        val maxForward = endLine.coerceAtMost(lines.lastIndex)
        var line = elementStartLine
        var inBlockComment = false
        while (line <= maxForward) {
            val trimmed = lines[line].trim()
            if (inBlockComment) {
                if (trimmed.contains("*/")) inBlockComment = false
                line++
                continue
            }
            when {
                trimmed.isEmpty() || trimmed.startsWith("//") -> line++
                trimmed.startsWith("/*") -> {
                    if (!trimmed.contains("*/")) inBlockComment = true
                    line++
                }
                trimmed.startsWith("@") -> {
                    collectAtAnnotationsFromLine(trimmed, badges)
                    line++
                }
                else -> break
            }
        }

        return badges.distinctBy { it.full }
    }

    /**
     * Classifies a formatted [badge] into a semantic [BadgeTone] for text pill tinting.
     */
    fun classifyTone(badge: String): BadgeTone {
        val lower = badge.lowercase()
        return when {
            "test" in lower -> BadgeTone.TEST
            "deprecated" in lower -> BadgeTone.DEPRECATED
            "async" in lower || "tokio::main" in lower || "scheduled" in lower -> BadgeTone.ASYNC
            "transactional" in lower || "preauthorize" in lower || "secured" in lower || "cacheable" in lower ->
                BadgeTone.TRANSACTION
            else -> BadgeTone.DEFAULT
        }
    }

    /**
     * Maps a formatted [badge] (e.g., `#[tokio::test]`, `#[derive(...)]`, `@Transactional`)
     * to its corresponding [BadgeCategory] for custom SVG icon rendering.
     */
    fun classifyCategory(badge: String): BadgeCategory {
        val normalized = badge.trim()
            .removePrefix("#[")
            .removeSuffix("]")
            .removePrefix("@")
            .substringBefore('(')
            .trim()
            .lowercase()

        return when {
            normalized == "ignore" || normalized == "disabled" -> BadgeCategory.TEST_IGNORED
            normalized == "should_panic" -> BadgeCategory.SHOULD_PANIC
            normalized == "deprecated" || normalized == "deprecatedsincekotlin" -> BadgeCategory.DEPRECATED
            normalized == "test" || normalized.endsWith("::test") || normalized == "rstest" ||
                normalized == "bench" || normalized in TEST_ANNOTATIONS -> BadgeCategory.TEST
            normalized == "async_trait" || normalized.endsWith("::main") ||
                normalized in ASYNC_ANNOTATIONS -> BadgeCategory.ASYNC
            normalized == "derive" || normalized == "serde" || normalized.startsWith("proc_macro") ||
                normalized.startsWith("json") || normalized in DERIVE_ANNOTATIONS -> BadgeCategory.DERIVE
            normalized == "cfg" || normalized == "cfg_attr" || normalized.startsWith("conditional") ||
                normalized in CFG_ANNOTATIONS -> BadgeCategory.CFG
            normalized == "allow" || normalized == "warn" || normalized == "deny" || normalized == "forbid" ||
                normalized.startsWith("clippy::") || normalized in LINT_ANNOTATIONS -> BadgeCategory.LINT
            normalized == "must_use" || normalized == "checkreturnvalue" -> BadgeCategory.MUST_USE
            normalized == "inline" || normalized == "cold" -> BadgeCategory.PERF
            normalized == "repr" || normalized == "no_mangle" || normalized == "export_name" ||
                normalized == "link" || normalized.startsWith("jvm") ||
                normalized in FFI_ANNOTATIONS -> BadgeCategory.FFI
            normalized == "tracing::instrument" || normalized == "instrument" ||
                normalized in TRACING_ANNOTATIONS -> BadgeCategory.TRACING
            normalized in WEB_ANNOTATIONS -> BadgeCategory.WEB
            normalized in OVERRIDE_ANNOTATIONS -> BadgeCategory.OVERRIDE
            normalized in DATABASE_ANNOTATIONS -> BadgeCategory.DATABASE
            normalized in SECURITY_ANNOTATIONS -> BadgeCategory.SECURITY
            normalized in DI_ANNOTATIONS -> BadgeCategory.DI
            normalized in CACHE_ANNOTATIONS -> BadgeCategory.CACHE
            normalized in UI_ANNOTATIONS -> BadgeCategory.UI
            normalized in VALIDATION_ANNOTATIONS -> BadgeCategory.VALIDATION
            else -> BadgeCategory.GENERIC
        }
    }

    private val TEST_ANNOTATIONS = setOf(
        "parameterizedtest", "repeatedtest", "testfactory",
        "beforeeach", "aftereach", "beforeall", "afterall",
        "springboottest", "webmvctest", "datajpatest",
    )

    private val ASYNC_ANNOTATIONS = setOf("async", "scheduled", "eventlistener", "transactionaleventlistener")

    private val DERIVE_ANNOTATIONS = setOf(
        "data", "builder", "value", "getter", "setter",
        "noargsconstructor", "allargsconstructor", "requiredargsconstructor",
        "equalsandhashcode", "tostring", "serializable", "parcelize",
    )

    private val CFG_ANNOTATIONS = setOf("profile", "optin", "requiresoptin")

    private val LINT_ANNOTATIONS = setOf("suppress", "suppresswarnings", "safevarargs")

    private val FFI_ANNOTATIONS = setOf("throws", "native")

    private val TRACING_ANNOTATIONS = setOf("observed", "timed", "counted", "slf4j", "log4j2")

    private val WEB_ANNOTATIONS = setOf(
        "get", "post", "put", "delete", "patch", "head", "path",
        "getmapping", "postmapping", "putmapping", "deletemapping", "patchmapping",
        "requestmapping", "restcontroller", "controller", "responsebody", "crossorigin",
    )

    private val OVERRIDE_ANNOTATIONS = setOf("override", "functionalinterface")

    private val DATABASE_ANNOTATIONS = setOf(
        "transactional", "entity", "table", "repository", "query", "modifying",
        "id", "column", "onetomany", "manytoone", "onetoone", "manytomany",
    )

    private val SECURITY_ANNOTATIONS = setOf(
        "preauthorize", "postauthorize", "secured", "rolesallowed",
        "permitall", "denyall", "withmockuser",
    )

    private val DI_ANNOTATIONS = setOf(
        "service", "component", "bean", "configuration", "autowired",
        "inject", "singleton", "qualifier", "provides", "module",
    )

    private val CACHE_ANNOTATIONS = setOf("cacheable", "cacheevict", "cacheput", "enablecaching")

    private val UI_ANNOTATIONS = setOf("composable", "preview")

    private val VALIDATION_ANNOTATIONS = setOf(
        "valid", "validated", "notnull", "nullable", "nonnull",
        "notblank", "notempty", "size", "min", "max", "pattern",
    )

    private fun collectRustAttrsFromLine(trimmedLine: String, out: MutableList<ExtractedAnnotation>) {
        for (match in rustAttrRegex.findAll(trimmedLine)) {
            val inner = match.groupValues[1].trim()
            if (inner.isEmpty()) continue
            // Skip doc = "..." synthetic attributes
            if (inner.startsWith("doc ") || inner.startsWith("doc=")) continue
            out.add(
                ExtractedAnnotation(
                    compact = formatRustAttribute(inner),
                    full = "#[$inner]",
                )
            )
        }
    }

    private fun formatRustAttribute(inner: String): String {
        val parenIdx = inner.indexOf('(')
        if (parenIdx < 0) {
            return "#[$inner]"
        }
        val name = inner.substring(0, parenIdx).trim()
        val args = inner.substring(parenIdx + 1).removeSuffix(")").trim()
        return when (name) {
            "cfg", "allow", "warn", "deny" -> {
                if (args.length <= 16) "#[$name($args)]" else "#[$name(...)]"
            }
            "derive" -> {
                if (args.length <= 20) "#[derive($args)]" else "#[derive(${args.take(18).trimEnd(',', ' ')}…)]"
            }
            else -> "#[$name]"
        }
    }

    private fun collectAtAnnotationsFromLine(trimmedLine: String, out: MutableList<ExtractedAnnotation>) {
        val len = trimmedLine.length
        var i = 0
        while (i < len) {
            if (trimmedLine[i] != '@') {
                i++
                continue
            }
            val start = i
            i++
            val nameStart = i
            while (i < len && (trimmedLine[i].isLetterOrDigit() || trimmedLine[i] == '_' || trimmedLine[i] == '.')) {
                i++
            }
            if (i == nameStart) continue
            val rawName = trimmedLine.substring(nameStart, i)
            val shortName = rawName.substringAfterLast('.')
            if (shortName.isEmpty()) continue

            // Consume optional balanced (...) argument list so full text includes parameters
            if (i < len && trimmedLine[i] == '(') {
                var depth = 0
                var inString = false
                while (i < len) {
                    val c = trimmedLine[i]
                    if (inString) {
                        if (c == '\\' && i + 1 < len) {
                            i += 2
                            continue
                        }
                        if (c == '"') inString = false
                        i++
                        continue
                    }
                    when (c) {
                        '"' -> inString = true
                        '(' -> depth++
                        ')' -> {
                            depth--
                            if (depth == 0) {
                                i++
                                break
                            }
                        }
                    }
                    i++
                }
            }
            val fullText = trimmedLine.substring(start, i).trim()
            out.add(ExtractedAnnotation(compact = "@$shortName", full = fullText))
        }
    }

    private fun stripParenthesizedArgs(line: String): String {
        val sb = StringBuilder(line.length)
        var depth = 0
        var inString = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (inString) {
                if (c == '\\' && i + 1 < line.length) {
                    i += 2
                    continue
                }
                if (c == '"') inString = false
                i++
                continue
            }
            when (c) {
                '"' -> {
                    inString = true
                    if (depth == 0) sb.append(c)
                }
                '(' -> depth++
                ')' -> if (depth > 0) depth--
                else -> if (depth == 0) sb.append(c)
            }
            i++
        }
        return sb.toString()
    }
}
