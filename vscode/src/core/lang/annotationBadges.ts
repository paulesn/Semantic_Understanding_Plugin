import {
    isWhitespace,
    removePrefix,
    removeSuffix,
    substringAfter,
    substringAfterLast,
    substringBefore,
    trim,
    trimEnd,
    trimStart,
} from '../text.ts';
import { scanLine } from './commentScanner.ts';
import type { CommentSyntax } from './commentSyntax.ts';

/** A badge: a compact label such as `@Transactional`, and the full source text of the annotation behind it. */
export interface ExtractedAnnotation {
    readonly compact: string;
    readonly full: string;
}

/** Tint of a text badge. */
export type BadgeTone = 'TEST' | 'DEPRECATED' | 'ASYNC' | 'TRANSACTION' | 'DEFAULT';

/**
 * Icon categories of annotations, attributes, and decorators. `RESOURCE` stands for context managers and other scoped
 * resources, `DEPS` for reactive dependencies such as the dependency array of a React hook (`deps[a, b]`).
 */
export const BADGE_CATEGORIES = [
    'TEST',
    'TEST_IGNORED',
    'SHOULD_PANIC',
    'DEPRECATED',
    'ASYNC',
    'DERIVE',
    'CFG',
    'LINT',
    'MUST_USE',
    'PERF',
    'FFI',
    'TRACING',
    'WEB',
    'OVERRIDE',
    'DATABASE',
    'SECURITY',
    'DI',
    'CACHE',
    'UI',
    'VALIDATION',
    'RESOURCE',
    'DEPS',
    'GENERIC',
] as const;

export type BadgeCategory = (typeof BADGE_CATEGORIES)[number];

/** Path of the 14x14 icon of `category`, relative to the extension's root directory. */
export function badgeIconPath(category: BadgeCategory): string {
    return `media/icons/badges/${category.toLowerCase()}.svg`;
}

/** `@Name`, `@package.Name`, or Kotlin's `@field:Name`. */
const ANNOTATION_NAME = /@(?:\w+:)?([A-Za-z_$][\w$.]*)/y;

/** Covers Java, Kotlin, and TypeScript literals at once: text blocks, template literals, and `'...'`. */
const ANNOTATION_SYNTAX: CommentSyntax = {
    linePrefix: '//',
    lineSuffix: '',
    stripPrefixes: [],
    alternates: [],
    singleQuotedStrings: true,
    multiLineStringDelimiters: ['"""', '`'],
    indentationBased: false,
    unicodeEscapes: false,
    nestedBlockComments: false,
};

/**
 * Returns the badge of a Rust attribute with the whitespace-collapsed source `#[...]`, or `undefined` for
 * `#[doc = "..."]`, which is a description in disguise.
 */
export function rustAttribute(source: string): ExtractedAnnotation | undefined {
    const inner = trim(removeSuffix(removePrefix(source, '#['), ']'));
    if (inner === '' || inner.startsWith('doc ') || inner.startsWith('doc=')) {
        return undefined;
    }
    return { compact: compactRustAttribute(inner), full: source };
}

function compactRustAttribute(inner: string): string {
    const paren = inner.indexOf('(');
    if (paren < 0) {
        return `#[${inner}]`;
    }
    const name = trim(inner.slice(0, paren));
    const args = trim(removeSuffix(inner.slice(paren + 1), ')'));
    switch (name) {
        case 'cfg':
        case 'allow':
        case 'warn':
        case 'deny':
            return args.length <= 16 ? `#[${name}(${args})]` : `#[${name}(...)]`;
        case 'derive':
            return args.length <= 20 ? `#[derive(${args})]` : `#[derive(${trimEnd(args.slice(0, 18), ', ')}…)]`;
        default:
            return `#[${name}]`;
    }
}

/**
 * Whether `line` holds nothing but `@Annotation`s (Java, Kotlin, TypeScript) and thus annotates a declaration on a later
 * line, unlike `@Deprecated class A {`.
 */
export function isAnnotationsOnly(line: string): boolean {
    if (!line.includes('@')) {
        return false;
    }
    // Brackets in string arguments and comments are blanked out
    const code = trim(scanLine(line, ANNOTATION_SYNTAX).code);
    let i = 0;
    while (i < code.length) {
        ANNOTATION_NAME.lastIndex = i;
        const name = ANNOTATION_NAME.exec(code);
        // Java's "@interface Marker { }" declares an annotation type
        if (name === null || name[1] === 'interface') {
            return false;
        }
        i = ANNOTATION_NAME.lastIndex;
        if (code[i] === '(') {
            const end = indexAfterClosing(code, i);
            if (end === undefined) {
                return false;
            }
            i = end;
        }
        while (isWhitespace(code.charAt(i))) {
            i++;
        }
    }
    return code !== '';
}

/** Index after the bracket closing the one at `openIndex`, or `undefined` when it is never closed. */
function indexAfterClosing(code: string, openIndex: number): number | undefined {
    let depth = 0;
    for (let i = openIndex; i < code.length; i++) {
        const char = code[i];
        if (char === '(' || char === '[') {
            depth++;
        } else if ((char === ')' || char === ']') && --depth === 0) {
            return i + 1;
        }
    }
    return undefined;
}

/** Tint of the text badge labelled `badge`. */
export function badgeTone(badge: string): BadgeTone {
    const lower = badge.toLowerCase();
    switch (badgeCategory(badge)) {
        case 'TEST':
        case 'TEST_IGNORED':
            return 'TEST';
        case 'DEPRECATED':
            return 'DEPRECATED';
        case 'ASYNC':
        case 'DEPS':
            return 'ASYNC';
        case 'SECURITY':
        case 'CACHE':
            return 'TRANSACTION';
        case 'DATABASE':
            return lower.includes('transactional') || lower.includes('atomic') ? 'TRANSACTION' : 'DEFAULT';
        case 'CFG':
            return lower.includes('test') ? 'TEST' : 'DEFAULT';
        default:
            return 'DEFAULT';
    }
}

/** Maps an extracted annotation to its icon category, consulting its arguments where the name alone is ambiguous. */
export function annotationCategory(annotation: ExtractedAnnotation): BadgeCategory {
    return badgeCategory(annotation.compact.startsWith('@') ? annotation.full : annotation.compact);
}

/**
 * Maps a badge (`#[tokio::test]`, `@Transactional`, `@app.route`, `[[nodiscard]]`, `deps[a, b]`) to its icon category.
 *
 * Accepts compact labels as well as full annotation texts; the arguments of the latter tell apart frameworks sharing a
 * name, such as Angular's `@Component({...})` and Spring's `@Component`.
 */
export function badgeCategory(badge: string): BadgeCategory {
    const trimmed = trim(badge);
    if (trimmed.startsWith('deps[')) {
        return 'DEPS';
    }
    if (trimmed.startsWith('[[')) {
        return classifyCppAttribute(annotationName(removeSuffix(trimmed.slice(2), ']]')));
    }
    if (trimmed.startsWith('#[')) {
        return classifyRustAttribute(annotationName(removeSuffix(trimmed.slice(2), ']')));
    }
    if (trimmed.startsWith('@')) {
        return classifyAtAnnotation(trimmed);
    }
    // Kotlin coroutine dispatchers and scopes are shown without a sigil
    if (trimmed.startsWith('Dispatchers.') || substringBefore(trimmed, '(').endsWith('Scope')) {
        return 'ASYNC';
    }
    return classifyName(annotationName(trimmed)) ?? 'GENERIC';
}

/** Lowercase name without arguments (`#[path = "x"]`, `@Foo(1)`, `[[nodiscard("x")]]`). */
function annotationName(text: string): string {
    return trim(substringBefore(substringBefore(text, '('), '=')).toLowerCase();
}

function classifyCppAttribute(name: string): BadgeCategory {
    return CPP_ATTRIBUTES.get(substringAfterLast(name, '::')) ?? 'GENERIC';
}

function classifyRustAttribute(name: string): BadgeCategory {
    if (name.endsWith('::test')) {
        return 'TEST';
    }
    if (name.endsWith('::main')) {
        return 'ASYNC';
    }
    if (name.startsWith('proc_macro')) {
        return 'DERIVE';
    }
    if (name.startsWith('clippy::')) {
        return 'LINT';
    }
    return RUST_ATTRIBUTES.get(name) ?? classifyName(name) ?? 'GENERIC';
}

function classifyAtAnnotation(annotation: string): BadgeCategory {
    // Kotlin use-site targets (@field:NotNull) do not matter
    const sourceName = trim(substringAfter(substringBefore(annotation.slice(1), '('), ':'));
    const name = sourceName.toLowerCase();
    if (name === 'component' && trimStart(substringAfter(annotation, '(', '')).startsWith('{')) {
        return 'UI';
    }
    // unittest.mock's lowercase @patch, as opposed to the HTTP verb of JAX-RS (@PATCH) and NestJS (@Patch)
    if (sourceName === 'patch' || sourceName.startsWith('patch.') || sourceName.includes('mock.patch')) {
        return 'TEST';
    }
    // class-validator: @IsString, @IsEmail, ...
    if (/^Is\p{Uppercase}/u.test(sourceName)) {
        return 'VALIDATION';
    }
    // Bean scopes: @RequestScope, @ApplicationScoped, @ActivityScoped
    if (name.endsWith('scope') || name.endsWith('scoped')) {
        return 'DI';
    }
    return classifyName(name) ?? classifyDottedName(name) ?? 'GENERIC';
}

/** Python decorators whose meaning depends on the object they are looked up on. */
function classifyDottedName(name: string): BadgeCategory | undefined {
    if (!name.includes('.')) {
        return undefined;
    }
    const qualifier = substringBefore(name, '.');
    const member = substringAfterLast(name, '.');
    if (name.startsWith('pytest.mark.') && SKIPPED_TEST_MARKS.has(member)) {
        return 'TEST_IGNORED';
    }
    if (qualifier === 'pytest' || qualifier === 'hypothesis') {
        return 'TEST';
    }
    if (qualifier === 'unittest') {
        return member.startsWith('skip') ? 'TEST_IGNORED' : 'TEST';
    }
    if (member === 'setter' || member === 'getter' || member === 'deleter') {
        return 'OVERRIDE';
    }
    if (WEB_ROUTE_MEMBERS.has(member)) {
        return 'WEB';
    }
    if (qualifier === 'event' || member === 'on_event') {
        return 'ASYNC';
    }
    return classifyName(member);
}

/** Classifies a lowercase annotation name shared by several ecosystems. */
function classifyName(name: string): BadgeCategory | undefined {
    const known = SHARED_NAMES.get(name);
    if (known !== undefined) {
        return known;
    }
    if (name.startsWith('json')) {
        return 'DERIVE';
    }
    if (name.startsWith('conditional')) {
        return 'CFG';
    }
    return name.startsWith('jvm') ? 'FFI' : undefined;
}

type NamesByCategory = Partial<Record<BadgeCategory, string>>;

/** Turns white-space separated name lists into a lookup table. */
function categoriesByName(names: NamesByCategory): ReadonlyMap<string, BadgeCategory> {
    return new Map(
        BADGE_CATEGORIES.flatMap((category) =>
            (names[category] ?? '')
                .split(/\s+/)
                .filter((name) => name !== '')
                .map((name) => [name, category] as const),
        ),
    );
}

const SKIPPED_TEST_MARKS: ReadonlySet<string> = new Set(['skip', 'skipif', 'xfail']);

/** Members of Flask/FastAPI/aiohttp application and router objects. */
const WEB_ROUTE_MEMBERS: ReadonlySet<string> = new Set([
    ...['route', 'get', 'post', 'put', 'delete', 'patch', 'head', 'options', 'websocket', 'api_route'],
    ...['middleware', 'exception_handler', 'errorhandler', 'before_request', 'after_request', 'teardown_request'],
]);

const CPP_ATTRIBUTES = categoriesByName({
    MUST_USE: 'nodiscard warn_unused_result',
    DEPRECATED: 'deprecated',
    SHOULD_PANIC: 'noreturn',
    PERF: `likely unlikely assume no_unique_address carries_dependency always_inline noinline hot cold flatten pure
        const`,
    LINT: 'maybe_unused fallthrough unused suppress',
    FFI: 'visibility dllexport dllimport packed aligned',
});

const RUST_ATTRIBUTES = categoriesByName({
    TEST_IGNORED: 'ignore',
    SHOULD_PANIC: 'should_panic',
    GENERIC: 'path', // Module file location, not a JAX-RS route
    TEST: 'rstest bench',
    ASYNC: 'async_trait',
    DERIVE: 'derive serde',
    CFG: 'cfg cfg_attr',
    LINT: 'allow warn deny forbid expect',
    MUST_USE: 'must_use',
    PERF: 'inline cold target_feature',
    FFI: 'repr no_mangle export_name link',
    TRACING: 'tracing::instrument instrument',
    UI: 'component function_component', // Leptos, Dioxus, Yew
});

const SHARED_NAMES = categoriesByName({
    TEST_IGNORED: 'ignore disabled skip skipif',
    DEPRECATED: 'deprecated deprecatedsincekotlin',
    TEST: `test parameterizedtest repeatedtest testfactory beforeeach aftereach beforeall afterall before after
        beforeclass afterclass springboottest webmvctest datajpatest fixture given freeze_time`,
    ASYNC: `async scheduled eventlistener transactionaleventlistener cron interval timeout onevent process processor task
        shared_task periodic_task actor receiver coroutine`,
    DERIVE: `data builder value getter setter noargsconstructor allargsconstructor requiredargsconstructor
        equalsandhashcode tostring serializable parcelize dataclass define attrs attr.s total_ordering computed_field
        field_serializer model_serializer type expose exclude transform`,
    CFG: 'profile optin requiresoptin',
    LINT: 'suppress suppresswarnings safevarargs',
    MUST_USE: 'checkreturnvalue',
    PERF: 'jit njit memoize_method',
    FFI: 'throws native',
    TRACING: 'observed timed counted slf4j log4j2',
    WEB: `get post put delete patch head options all route path getmapping postmapping putmapping deletemapping
        patchmapping requestmapping restcontroller controller responsebody crossorigin httpcode header redirect sse
        resolver mutation subscription websocketgateway subscribemessage messagepattern eventpattern apitags apioperation
        apiresponse apiproperty api_view require_http_methods require_get require_post`,
    OVERRIDE: 'override functionalinterface property staticmethod classmethod abstractmethod final overload',
    DATABASE: `transactional entity table repository query modifying id column onetomany manytoone onetoone manytomany
        primarycolumn primarygeneratedcolumn createdatecolumn updatedatecolumn deletedatecolumn joincolumn jointable
        index unique viewentity atomic`,
    SECURITY: `preauthorize postauthorize secured rolesallowed permitall denyall withmockuser useguards roles
        login_required permission_required user_passes_test staff_member_required jwt_required csrf_exempt csrf_protect
        permission_classes authentication_classes`,
    DI: `service component bean configuration autowired inject singleton qualifier provides module injectable ngmodule
        global`,
    CACHE: 'cacheable cacheevict cacheput enablecaching lru_cache cache cached_property cached cache_page',
    UI: `composable preview input output directive pipe hostlistener hostbinding viewchild viewchildren contentchild
        contentchildren customelement`,
    VALIDATION: `valid validated notnull nullable nonnull notblank notempty size min max pattern length minlength maxlength
        matches validatenested usepipes validator field_validator root_validator model_validator validates
        validates_schema validate_call`,
    RESOURCE: 'contextmanager asynccontextmanager',
});
