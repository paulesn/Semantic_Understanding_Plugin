package com.semanticunderstanding.core.lang

import org.junit.Assert.assertEquals
import org.junit.Test

class AnnotationBadgeHelperTest {

    @Test
    fun extractsAndCompactsRustAttributes() {
        val lines = """
            /// Runs integration checks.
            #[tokio::test]
            #[allow(dead_code)]
            #[deprecated(since = "0.2.0", note = "use v2")]
            async fn test_pipeline() {
                assert!(true);
            }
        """.trimIndent().lines()

        val badges = AnnotationBadgeHelper.extractRustAttributesFromLines(lines, 0, 6)
        assertEquals(listOf("#[tokio::test]", "#[allow(dead_code)]", "#[deprecated]"), badges)
        assertEquals(AnnotationBadgeHelper.BadgeTone.TEST, AnnotationBadgeHelper.classifyTone("#[tokio::test]"))
        assertEquals(AnnotationBadgeHelper.BadgeTone.DEPRECATED, AnnotationBadgeHelper.classifyTone("#[deprecated]"))
    }

    @Test
    fun extractsRustDeriveAndCompactsLongLists() {
        val lines = """
            #[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
            #[serde(rename_all = "camelCase")]
            pub struct Config {
                pub name: String,
            }
        """.trimIndent().lines()

        val badges = AnnotationBadgeHelper.extractRustAttributesFromLines(lines, 0, 4)
        assertEquals(2, badges.size)
        assertEquals("#[derive(Debug, Clone, Part…)]", badges[0])
        assertEquals("#[serde]", badges[1])
    }

    @Test
    fun extractsJavaAndKotlinAtAnnotationsAndSkipsNestedArgs() {
        val lines = """
            /**
             * Persists an order inside a transaction.
             */
            @Transactional(isolation = Isolation.READ_COMMITTED)
            @PreAuthorize("hasRole('ADMIN')")
            @Deprecated("use v2")
            public void saveOrder() {
            }
        """.trimIndent().lines()

        val badges = AnnotationBadgeHelper.extractAtAnnotationsFromLines(lines, 0, 7)
        assertEquals(listOf("@Transactional", "@PreAuthorize", "@Deprecated"), badges)
        assertEquals(AnnotationBadgeHelper.BadgeTone.TRANSACTION, AnnotationBadgeHelper.classifyTone("@Transactional"))
        assertEquals(AnnotationBadgeHelper.BadgeTone.DEPRECATED, AnnotationBadgeHelper.classifyTone("@Deprecated"))
    }

    @Test
    fun extractsMultipleAnnotationsOnSameLine() {
        val lines = """
            @JvmStatic @Composable
            fun Header() {
            }
        """.trimIndent().lines()

        val badges = AnnotationBadgeHelper.extractAtAnnotationsFromLines(lines, 0, 2)
        assertEquals(listOf("@JvmStatic", "@Composable"), badges)
    }

    @Test
    fun classifiesRustAndJvmAttributesIntoIconCategoriesAndResourcesExist() {
        assertEquals(AnnotationBadgeHelper.BadgeCategory.TEST, AnnotationBadgeHelper.classifyCategory("#[tokio::test]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.TEST_IGNORED, AnnotationBadgeHelper.classifyCategory("#[ignore]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.SHOULD_PANIC, AnnotationBadgeHelper.classifyCategory("#[should_panic]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.DEPRECATED, AnnotationBadgeHelper.classifyCategory("#[deprecated]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.ASYNC, AnnotationBadgeHelper.classifyCategory("#[tokio::main]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.DERIVE, AnnotationBadgeHelper.classifyCategory("#[derive(Debug)]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.CFG, AnnotationBadgeHelper.classifyCategory("#[cfg(test)]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.LINT, AnnotationBadgeHelper.classifyCategory("#[allow(dead_code)]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.MUST_USE, AnnotationBadgeHelper.classifyCategory("#[must_use]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.PERF, AnnotationBadgeHelper.classifyCategory("#[inline(always)]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.FFI, AnnotationBadgeHelper.classifyCategory("#[repr(C)]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.TRACING, AnnotationBadgeHelper.classifyCategory("#[tracing::instrument]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.WEB, AnnotationBadgeHelper.classifyCategory("#[get(\"/api\")]"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.OVERRIDE, AnnotationBadgeHelper.classifyCategory("@Override"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.DATABASE, AnnotationBadgeHelper.classifyCategory("@Transactional"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.SECURITY, AnnotationBadgeHelper.classifyCategory("@PreAuthorize"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.DI, AnnotationBadgeHelper.classifyCategory("@Service"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.CACHE, AnnotationBadgeHelper.classifyCategory("@Cacheable"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.UI, AnnotationBadgeHelper.classifyCategory("@Composable"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.VALIDATION, AnnotationBadgeHelper.classifyCategory("@NotNull"))
        assertEquals(AnnotationBadgeHelper.BadgeCategory.GENERIC, AnnotationBadgeHelper.classifyCategory("@CustomMarker"))

        // Verify every category's custom SVG icon exists in resources
        for (category in AnnotationBadgeHelper.BadgeCategory.entries) {
            val stream = AnnotationBadgeHelper::class.java.getResourceAsStream(category.iconPath)
            org.junit.Assert.assertNotNull("Missing SVG resource: ${category.iconPath}", stream)
            stream?.close()
        }
    }

    @Test
    fun preservesFullRawAnnotationsForIconHoverTooltips() {
        val rustLines = """
            #[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
            #[deprecated(since = "0.2.0", note = "use v2")]
            pub struct Config {}
        """.trimIndent().lines()
        val rustDetailed = AnnotationBadgeHelper.extractRustAnnotationsDetailed(rustLines, 0, 2)
        assertEquals("#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]", rustDetailed[0].full)
        assertEquals("#[deprecated(since = \"0.2.0\", note = \"use v2\")]", rustDetailed[1].full)

        val javaLines = """
            @Transactional(isolation = Isolation.READ_COMMITTED)
            public void save() {}
        """.trimIndent().lines()
        val javaDetailed = AnnotationBadgeHelper.extractAtAnnotationsDetailed(javaLines, 0, 1)
        assertEquals("@Transactional", javaDetailed[0].compact)
        assertEquals("@Transactional(isolation = Isolation.READ_COMMITTED)", javaDetailed[0].full)
    }
}
