package com.semanticunderstanding.core.exits

import com.intellij.openapi.util.IconLoader
import java.util.EnumMap
import javax.swing.Icon

/**
 * Loads and caches the 12x12 SVG gutter icon of each [ExitPointKind].
 */
object ExitPointIcons {

    private val cache: Map<ExitPointKind, Icon> =
        ExitPointKind.entries.associateWithTo(EnumMap(ExitPointKind::class.java)) { kind ->
            IconLoader.getIcon(kind.iconPath, ExitPointIcons::class.java)
        }

    /** Returns the gutter [Icon] for [kind]. */
    fun forKind(kind: ExitPointKind): Icon = cache.getValue(kind)
}
