package com.semanticunderstanding.core.ui

import com.intellij.openapi.util.IconLoader
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeCategory
import java.util.EnumMap
import javax.swing.Icon

/**
 * Loads and caches custom 14x14 SVG icons for each [BadgeCategory].
 */
object AnnotationBadgeIcons {

    private val cache: Map<BadgeCategory, Icon> = EnumMap<BadgeCategory, Icon>(BadgeCategory::class.java).apply {
        for (category in BadgeCategory.entries) {
            put(category, IconLoader.getIcon(category.iconPath, AnnotationBadgeIcons::class.java))
        }
    }

    /**
     * Returns the custom SVG [Icon] for [category].
     */
    fun forCategory(category: BadgeCategory): Icon =
        cache[category] ?: IconLoader.getIcon(BadgeCategory.GENERIC.iconPath, AnnotationBadgeIcons::class.java)
}
