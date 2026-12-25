package com.semanticunderstanding.core.lang

/**
 * Pure helper for formatting and classifying compact annotation/attribute badges
 * (Rust `#[...]`, Java/Kotlin/TypeScript/Python `@...`, C++ `[[...]]`) for display on collapsed semantic
 * block cards.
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
     * Semantic icon category mapping common attributes, annotations, and decorators to custom 14x14 SVG icons
     * under `/icons/badges/`.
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

        /** Context managers and other scoped-resource helpers. */
        RESOURCE("/icons/badges/resource.svg"),

        /** Reactive dependencies, e.g. the dependency array of a React hook (`deps[a, b]`). */
        DEPS("/icons/badges/deps.svg"),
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

    /** `@Name`, `@package.Name`, or Kotlin's `@field:Name`. */
    private val annotationNameRegex = Regex("""@(?:\w+:)?([A-Za-z_$][\w$.]*)""")

    /** Covers Java, Kotlin, and TypeScript literals at once: text blocks, template literals, and `'...'`. */
    private val annotationSyntax = CommentSyntax(
        linePrefix = "//",
        singleQuotedStrings = true,
        multiLineStringDelimiters = listOf("\"\"\"", "`"),
    )

    /**
     * Returns the badge of a Rust attribute with the whitespace-collapsed [source] `#[...]`, or `null` for
     * `#[doc = "..."]`, which is a description in disguise.
     */
    fun rustAttribute(source: String): ExtractedAnnotation? {
        val inner = source.removePrefix("#[").removeSuffix("]").trim()
        if (inner.isEmpty() || inner.startsWith("doc ") || inner.startsWith("doc=")) return null
        return ExtractedAnnotation(compact = formatRustAttribute(inner), full = source)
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

    /**
     * Whether [line] holds nothing but `@Annotation`s (Java, Kotlin, TypeScript) and thus annotates a declaration on
     * a later line, unlike `@Deprecated class A {`.
     */
    fun isAnnotationsOnly(line: String): Boolean {
        // Brackets in string arguments and comments are blanked out
        val code = CommentScanner.scanLine(line, annotationSyntax).code.trimEnd()
        var i = code.indexOfFirst { !it.isWhitespace() }
        if (i < 0) return false
        while (i < code.length) {
            val name = annotationNameRegex.matchAt(code, i) ?: return false
            // Java's "@interface Marker { }" declares an annotation type
            if (name.groupValues[1] == "interface") return false
            i = name.range.last + 1
            if (code.getOrNull(i) == '(') i = indexAfterClosing(code, i) ?: return false
            while (code.getOrNull(i)?.isWhitespace() == true) i++
        }
        return true
    }

    /** Index after the bracket closing the one at [openIndex], or `null` when it is never closed. */
    private fun indexAfterClosing(code: String, openIndex: Int): Int? {
        var depth = 0
        for (i in openIndex until code.length) {
            when (code[i]) {
                '(', '[' -> depth++
                ')', ']' -> if (--depth == 0) return i + 1
            }
        }
        return null
    }

    /**
     * Classifies a formatted [badge] into a semantic [BadgeTone] for text pill tinting.
     */
    fun classifyTone(badge: String): BadgeTone {
        val lower = badge.lowercase()
        return when (classifyCategory(badge)) {
            BadgeCategory.TEST, BadgeCategory.TEST_IGNORED -> BadgeTone.TEST
            BadgeCategory.DEPRECATED -> BadgeTone.DEPRECATED
            BadgeCategory.ASYNC, BadgeCategory.DEPS -> BadgeTone.ASYNC
            BadgeCategory.SECURITY, BadgeCategory.CACHE -> BadgeTone.TRANSACTION
            BadgeCategory.DATABASE -> if ("transactional" in lower || "atomic" in lower) BadgeTone.TRANSACTION else BadgeTone.DEFAULT
            BadgeCategory.CFG -> if ("test" in lower) BadgeTone.TEST else BadgeTone.DEFAULT
            else -> BadgeTone.DEFAULT
        }
    }

    /**
     * Maps a [badge] (e.g., `#[tokio::test]`, `@Transactional`, `@app.route`, `[[nodiscard]]`, `deps[a, b]`) to
     * its corresponding [BadgeCategory] for custom SVG icon rendering.
     *
     * Accepts compact labels as well as full annotation texts; the arguments of the latter tell apart frameworks
     * sharing a name, such as Angular's `@Component({...})` and Spring's `@Component`.
     */
    fun classifyCategory(badge: String): BadgeCategory {
        val trimmed = badge.trim()
        return when {
            trimmed.startsWith("deps[") -> BadgeCategory.DEPS
            trimmed.startsWith("[[") -> classifyCppAttribute(annotationName(trimmed.removePrefix("[[").removeSuffix("]]")))
            trimmed.startsWith("#[") -> classifyRustAttribute(annotationName(trimmed.removePrefix("#[").removeSuffix("]")))
            trimmed.startsWith("@") -> classifyAtAnnotation(trimmed)
            // Kotlin coroutine dispatchers and scopes are shown without a sigil
            trimmed.startsWith("Dispatchers.") || trimmed.substringBefore('(').endsWith("Scope") -> BadgeCategory.ASYNC
            else -> classifyName(annotationName(trimmed)) ?: BadgeCategory.GENERIC
        }
    }

    /**
     * Maps an extracted [annotation] to its [BadgeCategory], consulting its arguments where the name alone is
     * ambiguous.
     */
    fun classifyCategory(annotation: ExtractedAnnotation): BadgeCategory =
        classifyCategory(if (annotation.compact.startsWith("@")) annotation.full else annotation.compact)

    /** Lowercase name without arguments (`#[path = "x"]`, `@Foo(1)`, `[[nodiscard("x")]]`). */
    private fun annotationName(text: String): String =
        text.substringBefore('(').substringBefore('=').trim().lowercase()

    private fun classifyCppAttribute(name: String): BadgeCategory = when (name.substringAfterLast("::")) {
        "nodiscard", "warn_unused_result" -> BadgeCategory.MUST_USE
        "deprecated" -> BadgeCategory.DEPRECATED
        "noreturn" -> BadgeCategory.SHOULD_PANIC
        "likely", "unlikely", "assume", "no_unique_address", "carries_dependency",
        "always_inline", "noinline", "hot", "cold", "flatten", "pure", "const",
        -> BadgeCategory.PERF
        "maybe_unused", "fallthrough", "unused", "suppress" -> BadgeCategory.LINT
        "visibility", "dllexport", "dllimport", "packed", "aligned" -> BadgeCategory.FFI
        else -> BadgeCategory.GENERIC
    }

    private fun classifyRustAttribute(name: String): BadgeCategory = when {
        name == "ignore" -> BadgeCategory.TEST_IGNORED
        name == "should_panic" -> BadgeCategory.SHOULD_PANIC
        name == "path" -> BadgeCategory.GENERIC // Module file location, not a JAX-RS route
        name.endsWith("::test") || name == "rstest" || name == "bench" -> BadgeCategory.TEST
        name == "async_trait" || name.endsWith("::main") -> BadgeCategory.ASYNC
        name == "derive" || name == "serde" || name.startsWith("proc_macro") -> BadgeCategory.DERIVE
        name == "cfg" || name == "cfg_attr" -> BadgeCategory.CFG
        name == "allow" || name == "warn" || name == "deny" || name == "forbid" || name == "expect" ||
            name.startsWith("clippy::") -> BadgeCategory.LINT
        name == "must_use" -> BadgeCategory.MUST_USE
        name == "inline" || name == "cold" || name == "target_feature" -> BadgeCategory.PERF
        name == "repr" || name == "no_mangle" || name == "export_name" || name == "link" -> BadgeCategory.FFI
        name == "tracing::instrument" || name == "instrument" -> BadgeCategory.TRACING
        name == "component" || name == "function_component" -> BadgeCategory.UI // Leptos, Dioxus, Yew
        else -> classifyName(name) ?: BadgeCategory.GENERIC
    }

    private fun classifyAtAnnotation(annotation: String): BadgeCategory {
        // Kotlin use-site targets (@field:NotNull) do not matter
        val sourceName = annotation.removePrefix("@").substringBefore('(').substringAfter(':').trim()
        val name = sourceName.lowercase()
        return when {
            name == "component" && annotation.substringAfter('(', "").trimStart().startsWith("{") -> BadgeCategory.UI
            // unittest.mock's lowercase @patch, as opposed to the HTTP verb of JAX-RS (@PATCH) and NestJS (@Patch)
            sourceName == "patch" || sourceName.startsWith("patch.") || "mock.patch" in sourceName -> BadgeCategory.TEST
            // class-validator: @IsString, @IsEmail, ...
            sourceName.length > 2 && sourceName.startsWith("Is") && sourceName[2].isUpperCase() -> BadgeCategory.VALIDATION
            // Bean scopes: @RequestScope, @ApplicationScoped, @ActivityScoped
            name.endsWith("scope") || name.endsWith("scoped") -> BadgeCategory.DI
            else -> classifyName(name) ?: classifyDottedName(name) ?: BadgeCategory.GENERIC
        }
    }

    /** Python decorators whose meaning depends on the object they are looked up on. */
    private fun classifyDottedName(name: String): BadgeCategory? {
        if ('.' !in name) return null
        val qualifier = name.substringBefore('.')
        val member = name.substringAfterLast('.')
        return when {
            name.startsWith("pytest.mark.") && member in SKIPPED_TEST_MARKS -> BadgeCategory.TEST_IGNORED
            qualifier == "pytest" || qualifier == "hypothesis" -> BadgeCategory.TEST
            qualifier == "unittest" -> if (member.startsWith("skip")) BadgeCategory.TEST_IGNORED else BadgeCategory.TEST
            member == "setter" || member == "getter" || member == "deleter" -> BadgeCategory.OVERRIDE
            member in WEB_ROUTE_MEMBERS -> BadgeCategory.WEB
            qualifier == "event" || member == "on_event" -> BadgeCategory.ASYNC
            else -> classifyName(member)
        }
    }

    /** Classifies a lowercase annotation name shared by several ecosystems, or returns `null` if unknown. */
    private fun classifyName(name: String): BadgeCategory? =
        CATEGORIES_BY_NAME[name] ?: when {
            name.startsWith("json") -> BadgeCategory.DERIVE
            name.startsWith("conditional") -> BadgeCategory.CFG
            name.startsWith("jvm") -> BadgeCategory.FFI
            else -> null
        }

    private val SKIPPED_TEST_MARKS = setOf("skip", "skipif", "xfail")

    /** Members of Flask/FastAPI/aiohttp application and router objects. */
    private val WEB_ROUTE_MEMBERS = setOf(
        "route", "get", "post", "put", "delete", "patch", "head", "options", "websocket", "api_route",
        "middleware", "exception_handler", "errorhandler", "before_request", "after_request", "teardown_request",
    )

    private val CATEGORIES_BY_NAME: Map<String, BadgeCategory> = buildMap {
        fun register(category: BadgeCategory, vararg names: String) = names.forEach { put(it, category) }

        register(BadgeCategory.TEST_IGNORED, "ignore", "disabled", "skip", "skipif")
        register(BadgeCategory.DEPRECATED, "deprecated", "deprecatedsincekotlin")
        register(
            BadgeCategory.TEST,
            "test", "parameterizedtest", "repeatedtest", "testfactory",
            "beforeeach", "aftereach", "beforeall", "afterall", "before", "after", "beforeclass", "afterclass",
            "springboottest", "webmvctest", "datajpatest",
            "fixture", "given", "freeze_time",
        )
        register(
            BadgeCategory.ASYNC,
            "async", "scheduled", "eventlistener", "transactionaleventlistener",
            "cron", "interval", "timeout", "onevent", "process", "processor",
            "task", "shared_task", "periodic_task", "actor", "receiver", "coroutine",
        )
        register(
            BadgeCategory.DERIVE,
            "data", "builder", "value", "getter", "setter",
            "noargsconstructor", "allargsconstructor", "requiredargsconstructor",
            "equalsandhashcode", "tostring", "serializable", "parcelize",
            "dataclass", "define", "attrs", "attr.s", "total_ordering", "computed_field",
            "field_serializer", "model_serializer",
            "type", "expose", "exclude", "transform",
        )
        register(BadgeCategory.CFG, "profile", "optin", "requiresoptin")
        register(BadgeCategory.LINT, "suppress", "suppresswarnings", "safevarargs")
        register(BadgeCategory.MUST_USE, "checkreturnvalue")
        register(BadgeCategory.PERF, "jit", "njit", "memoize_method")
        register(BadgeCategory.FFI, "throws", "native")
        register(BadgeCategory.TRACING, "observed", "timed", "counted", "slf4j", "log4j2")
        register(
            BadgeCategory.WEB,
            "get", "post", "put", "delete", "patch", "head", "options", "all", "route", "path",
            "getmapping", "postmapping", "putmapping", "deletemapping", "patchmapping",
            "requestmapping", "restcontroller", "controller", "responsebody", "crossorigin",
            "httpcode", "header", "redirect", "sse", "resolver", "mutation", "subscription",
            "websocketgateway", "subscribemessage", "messagepattern", "eventpattern",
            "apitags", "apioperation", "apiresponse", "apiproperty",
            "api_view", "require_http_methods", "require_get", "require_post",
        )
        register(
            BadgeCategory.OVERRIDE,
            "override", "functionalinterface",
            "property", "staticmethod", "classmethod", "abstractmethod", "final", "overload",
        )
        register(
            BadgeCategory.DATABASE,
            "transactional", "entity", "table", "repository", "query", "modifying",
            "id", "column", "onetomany", "manytoone", "onetoone", "manytomany",
            "primarycolumn", "primarygeneratedcolumn", "createdatecolumn", "updatedatecolumn", "deletedatecolumn",
            "joincolumn", "jointable", "index", "unique", "viewentity", "atomic",
        )
        register(
            BadgeCategory.SECURITY,
            "preauthorize", "postauthorize", "secured", "rolesallowed",
            "permitall", "denyall", "withmockuser", "useguards", "roles",
            "login_required", "permission_required", "user_passes_test", "staff_member_required", "jwt_required",
            "csrf_exempt", "csrf_protect", "permission_classes", "authentication_classes",
        )
        register(
            BadgeCategory.DI,
            "service", "component", "bean", "configuration", "autowired",
            "inject", "singleton", "qualifier", "provides", "module",
            "injectable", "ngmodule", "global",
        )
        register(
            BadgeCategory.CACHE,
            "cacheable", "cacheevict", "cacheput", "enablecaching",
            "lru_cache", "cache", "cached_property", "cached", "cache_page",
        )
        register(
            BadgeCategory.UI,
            "composable", "preview",
            "input", "output", "directive", "pipe", "hostlistener", "hostbinding",
            "viewchild", "viewchildren", "contentchild", "contentchildren", "customelement",
        )
        register(
            BadgeCategory.VALIDATION,
            "valid", "validated", "notnull", "nullable", "nonnull",
            "notblank", "notempty", "size", "min", "max", "pattern",
            "length", "minlength", "maxlength", "matches", "validatenested", "usepipes",
            "validator", "field_validator", "root_validator", "model_validator", "validates", "validates_schema",
            "validate_call",
        )
        register(BadgeCategory.RESOURCE, "contextmanager", "asynccontextmanager")
    }
}
