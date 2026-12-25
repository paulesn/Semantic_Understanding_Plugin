import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import {
    annotationCategory,
    BADGE_CATEGORIES,
    type BadgeCategory,
    badgeCategory,
    badgeIconPath,
    badgeTone,
    isAnnotationsOnly,
    rustAttribute,
} from '../../../src/core/lang/annotationBadges.ts';

const EXTENSION_ROOT = join(import.meta.dirname, '..', '..', '..');

test('annotationBadges: compacts Rust attributes', () => {
    const compact = (source: string): string | undefined => rustAttribute(source)?.compact;
    assert.equal(compact('#[tokio::test]'), '#[tokio::test]');
    assert.equal(compact('#[allow(dead_code)]'), '#[allow(dead_code)]');
    assert.equal(compact('#[allow(clippy::too_many_arguments)]'), '#[allow(...)]');
    assert.equal(compact('#[derive(Debug, Clone, PartialEq, Eq, Serialize)]'), '#[derive(Debug, Clone, Part…)]');
    assert.equal(compact('#[doc(hidden)]'), '#[doc]');
    assert.equal(compact('#[doc = "Prose"]'), undefined);

    const deprecated = '#[deprecated(since = "0.2.0", note = "use v2")]';
    assert.deepEqual(rustAttribute(deprecated), { compact: '#[deprecated]', full: deprecated });
});

test('annotationBadges: tells annotation lines from annotated declarations', () => {
    const annotations = [
        ...['@Override', '  @JvmStatic @Composable', '@get:JvmName("size")', "@app.route('/a)', x = [1]) // note"],
        '@Table(name = ")") @org.junit.Test',
    ];
    for (const line of annotations) {
        assert.equal(isAnnotationsOnly(line), true, line);
    }
    const others = [
        ...['', '@Deprecated MINUS("-") {', '@Override public void set(@NotNull String x) {', '@interface Marker {'],
        ...['@Request(', 'run();'],
    ];
    for (const line of others) {
        assert.equal(isAnnotationsOnly(line), false, line);
    }
});

test('annotationBadges: every category has an icon', () => {
    for (const category of BADGE_CATEGORIES) {
        assert.ok(existsSync(join(EXTENSION_ROOT, badgeIconPath(category))), badgeIconPath(category));
    }
});

test('annotationBadges: classifies annotations of all ecosystems', () => {
    const expected: Readonly<Record<BadgeCategory, readonly string[]>> = {
        DERIVE: ['#[derive(Debug)]', '@dataclass', '@dataclasses.dataclass', '@attrs.define', '@attr.s', '@Expose'],
        OVERRIDE: [
            ...['@Override', '@property', '@staticmethod', '@classmethod', '@abstractmethod', '@abc.abstractmethod'],
            ...['@override', '@typing.override', '@name.setter'],
        ],
        CACHE: ['@Cacheable', '@lru_cache', '@functools.cache', '@cached_property'],
        WEB: [
            ...['#[get("/api")]', '@app.route', '@app.get', '@router.post', '@bp.route', '@router.websocket', '@api_view'],
            ...['@Controller', '@Get', '@Post', '@Patch', '@PATCH', '#[patch("/x")]', '#[route("/", method = "GET")]'],
        ],
        TEST: [
            ...['#[tokio::test]', '@pytest.fixture', '@pytest.mark.parametrize', '@pytest.mark.asyncio', '@mock.patch'],
            ...['@patch', '@patch.object', '@unittest.mock.patch', '@given'],
        ],
        TEST_IGNORED: ['#[ignore]', '@pytest.mark.skip', '@pytest.mark.xfail', '@unittest.skipIf'],
        RESOURCE: ['@contextmanager', '@contextlib.asynccontextmanager'],
        ASYNC: [
            ...['#[tokio::main]', '@task', '@shared_task', '@app.task', '@celery.task', '@Cron'],
            ...['Dispatchers.IO', 'viewModelScope', 'CoroutineScope'],
        ],
        SECURITY: ['@PreAuthorize', '@login_required', '@permission_required', '@UseGuards'],
        VALIDATION: ['@NotNull', '@validator', '@field_validator', '@pydantic.field_validator', '@IsEmail', '@field:NotNull'],
        UI: ['@Composable', '@Input', '@Output', '@Directive', "@Component({ selector: 'x' })", '#[component]'],
        DI: ['@Service', '@Component', '@Component("name")', '@Injectable', '@NgModule', '@Inject', '@ApplicationScope'],
        DATABASE: ['@Transactional', '@Entity', '@Column', '@PrimaryGeneratedColumn', '@transaction.atomic'],
        DEPRECATED: ['#[deprecated]', '@warnings.deprecated', '[[deprecated]]', '[[deprecated("use v2")]]'],
        MUST_USE: ['#[must_use]', '[[nodiscard]]', '[[nodiscard("check it")]]', '#[must_use = "reason"]'],
        PERF: ['#[inline(always)]', '[[likely]]', '[[unlikely]]', '[[gnu::always_inline]]'],
        LINT: ['#[allow(dead_code)]', '[[maybe_unused]]', '[[fallthrough]]'],
        SHOULD_PANIC: ['#[should_panic]', '[[noreturn]]'],
        CFG: ['#[cfg(test)]', '@ConditionalOnProperty'],
        FFI: ['#[repr(C)]', '@JvmStatic'],
        TRACING: ['#[tracing::instrument]', '@Timed'],
        DEPS: ['deps[]', 'deps[a, b]', 'deps[latestTest]'],
        GENERIC: ['@CustomMarker', '@wraps', '#[path = "imp.rs"]', '[[vendor::thing]]'],
    };
    for (const category of BADGE_CATEGORIES) {
        for (const badge of expected[category]) {
            assert.equal(badgeCategory(badge), category, badge);
        }
    }
});

test('annotationBadges: classifies ambiguous annotations by their arguments', () => {
    assert.equal(annotationCategory({ compact: '@Component', full: "@Component({selector: 'x'})" }), 'UI');
    assert.equal(annotationCategory({ compact: '@Component', full: '@Component' }), 'DI');
    assert.equal(annotationCategory({ compact: 'deps[a]', full: 'deps: [a]' }), 'DEPS');
    assert.equal(annotationCategory({ compact: 'Dispatchers.IO', full: 'withContext(Dispatchers.IO)' }), 'ASYNC');
});

test('annotationBadges: tones follow the category', () => {
    assert.equal(badgeTone('#[cfg(test)]'), 'TEST');
    assert.equal(badgeTone('@Latest'), 'DEFAULT');
    assert.equal(badgeTone('deps[latest]'), 'ASYNC');
    assert.equal(badgeTone('@transaction.atomic'), 'TRANSACTION');
    assert.equal(badgeTone('@Column'), 'DEFAULT');
});
