package com.semanticunderstanding.core.freshness

/**
 * The files and directories renamed since the project was opened. Git takes a renamed file for a new one until it is
 * staged, so its history has to be looked up under its former paths.
 */
internal class FileRenames {

    /** [from] was renamed to [to]. Without [from], files were created or deleted at [to]. */
    private class Change(val from: String?, val to: String)

    /** In the order in which they happened. */
    private val changes = mutableListOf<Change>()

    /** To be called when the file or directory [from] was renamed or moved to [to]. */
    fun rename(from: String, to: String) {
        changes += Change(from, to)
    }

    /** To be called when [path] was created or deleted: what is found there from now on is another file. */
    fun forget(path: String) {
        if (changes.any { isWithin(it.to, path) || isWithin(path, it.to) }) changes += Change(null, path)
    }

    /** Former paths of the file that is now at [path], the latest first. */
    fun formerPaths(path: String): List<String> {
        val paths = linkedSetOf<String>()
        var current = path
        for (change in changes.asReversed()) {
            if (change.from != null && isWithin(current, change.to)) {
                current = change.from + current.substring(change.to.length)
                paths += current
            } else if (isWithin(current, change.from ?: change.to)) {
                // The file that was there before is another one
                break
            }
        }
        return (paths - path).toList()
    }

    companion object {
        /** Whether [path] is [parent] or lies in it. */
        fun isWithin(path: String, parent: String): Boolean =
            path.startsWith(parent) && (path.length == parent.length || path[parent.length] == '/')
    }
}
