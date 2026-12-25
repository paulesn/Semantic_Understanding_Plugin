package com.semanticunderstanding.core.lang

import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeCategory
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationBadgeHelperTest {

    @Test
    fun compactsRustAttributes() {
        fun compact(source: String) = AnnotationBadgeHelper.rustAttribute(source)?.compact
        assertEquals("#[tokio::test]", compact("#[tokio::test]"))
        assertEquals("#[allow(dead_code)]", compact("#[allow(dead_code)]"))
        assertEquals("#[derive(Debug, Clone, Part…)]", compact("#[derive(Debug, Clone, PartialEq, Eq, Serialize)]"))
        assertEquals("#[doc]", compact("#[doc(hidden)]"))
        assertNull(compact("#[doc = \"Prose\"]"))

        val deprecated = "#[deprecated(since = \"0.2.0\", note = \"use v2\")]"
        assertEquals(ExtractedAnnotation("#[deprecated]", deprecated), AnnotationBadgeHelper.rustAttribute(deprecated))
    }

    @Test
    fun tellsAnnotationLinesFromAnnotatedDeclarations() {
        val annotations = listOf(
            "@Override", "  @JvmStatic @Composable", "@get:JvmName(\"size\")", "@app.route('/a)', x = [1]) // note",
            "@Table(name = \")\") @org.junit.Test",
        )
        for (line in annotations) assertTrue(line, AnnotationBadgeHelper.isAnnotationsOnly(line))
        val others = listOf(
            "", "@Deprecated MINUS(\"-\") {", "@Override public void set(@NotNull String x) {", "@interface Marker {",
            "@Request(", "run();",
        )
        for (line in others) assertFalse(line, AnnotationBadgeHelper.isAnnotationsOnly(line))
    }

    @Test
    fun classifiesRustAndJvmAttributesIntoIconCategoriesAndResourcesExist() {
        assertEquals(BadgeCategory.TEST, AnnotationBadgeHelper.classifyCategory("#[tokio::test]"))
        assertEquals(BadgeCategory.TEST_IGNORED, AnnotationBadgeHelper.classifyCategory("#[ignore]"))
        assertEquals(BadgeCategory.SHOULD_PANIC, AnnotationBadgeHelper.classifyCategory("#[should_panic]"))
        assertEquals(BadgeCategory.DEPRECATED, AnnotationBadgeHelper.classifyCategory("#[deprecated]"))
        assertEquals(BadgeCategory.ASYNC, AnnotationBadgeHelper.classifyCategory("#[tokio::main]"))
        assertEquals(BadgeCategory.DERIVE, AnnotationBadgeHelper.classifyCategory("#[derive(Debug)]"))
        assertEquals(BadgeCategory.CFG, AnnotationBadgeHelper.classifyCategory("#[cfg(test)]"))
        assertEquals(BadgeCategory.LINT, AnnotationBadgeHelper.classifyCategory("#[allow(dead_code)]"))
        assertEquals(BadgeCategory.MUST_USE, AnnotationBadgeHelper.classifyCategory("#[must_use]"))
        assertEquals(BadgeCategory.PERF, AnnotationBadgeHelper.classifyCategory("#[inline(always)]"))
        assertEquals(BadgeCategory.FFI, AnnotationBadgeHelper.classifyCategory("#[repr(C)]"))
        assertEquals(BadgeCategory.TRACING, AnnotationBadgeHelper.classifyCategory("#[tracing::instrument]"))
        assertEquals(BadgeCategory.WEB, AnnotationBadgeHelper.classifyCategory("#[get(\"/api\")]"))
        assertEquals(BadgeCategory.OVERRIDE, AnnotationBadgeHelper.classifyCategory("@Override"))
        assertEquals(BadgeCategory.DATABASE, AnnotationBadgeHelper.classifyCategory("@Transactional"))
        assertEquals(BadgeCategory.SECURITY, AnnotationBadgeHelper.classifyCategory("@PreAuthorize"))
        assertEquals(BadgeCategory.DI, AnnotationBadgeHelper.classifyCategory("@Service"))
        assertEquals(BadgeCategory.CACHE, AnnotationBadgeHelper.classifyCategory("@Cacheable"))
        assertEquals(BadgeCategory.UI, AnnotationBadgeHelper.classifyCategory("@Composable"))
        assertEquals(BadgeCategory.VALIDATION, AnnotationBadgeHelper.classifyCategory("@NotNull"))
        assertEquals(BadgeCategory.GENERIC, AnnotationBadgeHelper.classifyCategory("@CustomMarker"))

        // Verify every category's custom SVG icon exists in resources
        for (category in BadgeCategory.entries) {
            val stream = AnnotationBadgeHelper::class.java.getResourceAsStream(category.iconPath)
            assertNotNull("Missing SVG resource: ${category.iconPath}", stream)
            stream?.close()
        }
    }

    @Test
    fun classifiesDecoratorsAttributesAndConventionBadges() {
        val expected = mapOf(
            BadgeCategory.DERIVE to listOf("@dataclass", "@dataclasses.dataclass", "@attrs.define", "@attr.s", "@Expose"),
            BadgeCategory.OVERRIDE to listOf(
                "@property", "@staticmethod", "@classmethod", "@abstractmethod", "@abc.abstractmethod", "@override",
                "@typing.override", "@name.setter",
            ),
            BadgeCategory.CACHE to listOf("@lru_cache", "@functools.cache", "@cached_property"),
            BadgeCategory.WEB to listOf(
                "@app.route", "@app.get", "@router.post", "@bp.route", "@router.websocket", "@api_view",
                "@Controller", "@Get", "@Post", "@Patch", "@PATCH", "#[patch(\"/x\")]", "#[route(\"/\", method = \"GET\")]",
            ),
            BadgeCategory.TEST to listOf(
                "@pytest.fixture", "@pytest.mark.parametrize", "@pytest.mark.asyncio", "@mock.patch", "@patch",
                "@patch.object", "@unittest.mock.patch", "@given",
            ),
            BadgeCategory.TEST_IGNORED to listOf("@pytest.mark.skip", "@pytest.mark.xfail", "@unittest.skipIf"),
            BadgeCategory.RESOURCE to listOf("@contextmanager", "@contextlib.asynccontextmanager"),
            BadgeCategory.ASYNC to listOf(
                "@task", "@shared_task", "@app.task", "@celery.task", "@Cron", "Dispatchers.IO", "viewModelScope", "CoroutineScope",
            ),
            BadgeCategory.SECURITY to listOf("@login_required", "@permission_required", "@UseGuards"),
            BadgeCategory.VALIDATION to listOf("@validator", "@field_validator", "@pydantic.field_validator", "@IsEmail", "@field:NotNull"),
            BadgeCategory.UI to listOf("@Input", "@Output", "@Directive", "@Component({ selector: 'x' })", "#[component]"),
            BadgeCategory.DI to listOf("@Component", "@Component(\"name\")", "@Injectable", "@NgModule", "@Inject", "@ApplicationScope"),
            BadgeCategory.DATABASE to listOf("@Entity", "@Column", "@PrimaryGeneratedColumn", "@transaction.atomic"),
            BadgeCategory.DEPRECATED to listOf("@warnings.deprecated", "[[deprecated]]", "[[deprecated(\"use v2\")]]"),
            BadgeCategory.MUST_USE to listOf("[[nodiscard]]", "[[nodiscard(\"check it\")]]", "#[must_use = \"reason\"]"),
            BadgeCategory.PERF to listOf("[[likely]]", "[[unlikely]]", "[[gnu::always_inline]]"),
            BadgeCategory.LINT to listOf("[[maybe_unused]]", "[[fallthrough]]"),
            BadgeCategory.SHOULD_PANIC to listOf("[[noreturn]]"),
            BadgeCategory.DEPS to listOf("deps[]", "deps[a, b]", "deps[latestTest]"),
            BadgeCategory.GENERIC to listOf("@wraps", "#[path = \"imp.rs\"]", "[[vendor::thing]]"),
        )
        for ((category, badges) in expected) {
            for (badge in badges) assertEquals(badge, category, AnnotationBadgeHelper.classifyCategory(badge))
        }
    }

    @Test
    fun classifiesAmbiguousAnnotationsByTheirArguments() {
        fun classify(compact: String, full: String) = AnnotationBadgeHelper.classifyCategory(ExtractedAnnotation(compact, full))
        assertEquals(BadgeCategory.UI, classify("@Component", "@Component({selector: 'x'})"))
        assertEquals(BadgeCategory.DI, classify("@Component", "@Component"))
        assertEquals(BadgeCategory.DEPS, classify("deps[a]", "deps: [a]"))
        assertEquals(BadgeCategory.ASYNC, classify("Dispatchers.IO", "withContext(Dispatchers.IO)"))
    }

    @Test
    fun tonesFollowTheCategory() {
        assertEquals(BadgeTone.TEST, AnnotationBadgeHelper.classifyTone("#[cfg(test)]"))
        assertEquals(BadgeTone.DEFAULT, AnnotationBadgeHelper.classifyTone("@Latest"))
        assertEquals(BadgeTone.ASYNC, AnnotationBadgeHelper.classifyTone("deps[latest]"))
        assertEquals(BadgeTone.TRANSACTION, AnnotationBadgeHelper.classifyTone("@transaction.atomic"))
        assertEquals(BadgeTone.DEFAULT, AnnotationBadgeHelper.classifyTone("@Column"))
    }
}
