package com.semanticunderstanding.core.freshness

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Fallback freshness provider that uses `git blame --line-porcelain` when a block does not yet
 * have an entry in [SemanticHashStore].
 *
 * Compares the newest `author-time` among body lines against the newest `author-time` among
 * comment lines (treating uncommitted local edits `00000000...` as newer than any commit).
 */
object GitBlameFreshnessProvider {

    private data class CacheKey(val filePath: String, val modificationStamp: Long)
    private data class CacheEntry(val lineTimestamps: Map<Int, Long>?)

    private val cache = ConcurrentHashMap<CacheKey, CacheEntry>()
    private val inFlight = ConcurrentHashMap.newKeySet<CacheKey>()

    private val headerLineRegex = Regex("""^([0-9a-f]{40})\s+\d+\s+(\d+)(?:\s+\d+)?$""")

    /**
     * Result of a non-blocking git blame lookup.
     *
     * @property isLoaded `true` once the background `git blame` attempt has finished (even if the
     *   file is untracked or outside a git repository, in which case [lineTimestamps] is `null`).
     * @property lineTimestamps 1-based line number to epoch-second commit timestamp map, or `null`.
     */
    data class BlameLookupResult(
        val isLoaded: Boolean,
        val lineTimestamps: Map<Int, Long>?,
    )

    /**
     * Returns cached 1-based line timestamps for [absoluteFilePath] at [modificationStamp], or
     * triggers an asynchronous background `git blame --contents -` on [documentText] and invokes
     * [onReady] on EDT once complete.
     */
    fun getCachedOrLoadAsync(
        project: Project,
        absoluteFilePath: String,
        modificationStamp: Long,
        documentText: String,
        onReady: () -> Unit,
    ): BlameLookupResult {
        val key = CacheKey(absoluteFilePath, modificationStamp)
        cache[key]?.let { return BlameLookupResult(isLoaded = true, lineTimestamps = it.lineTimestamps) }

        if (inFlight.add(key)) {
            val basePath = project.basePath
            ApplicationManager.getApplication().executeOnPooledThread {
                try {
                    val result = if (basePath != null) {
                        runGitBlame(Path.of(basePath), Path.of(absoluteFilePath), documentText)
                    } else {
                        null
                    }
                    cache[key] = CacheEntry(result)
                    if (!project.isDisposed) {
                        ApplicationManager.getApplication().invokeLater {
                            if (!project.isDisposed) onReady()
                        }
                    }
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        return BlameLookupResult(isLoaded = false, lineTimestamps = null)
    }

    /**
     * Evaluates freshness from 1-based [lineTimestamps] for 0-based [commentRange] and [bodyRange].
     *
     * Returns [FreshnessStatus.STALE] when the newest body line timestamp is strictly greater
     * than the newest comment line timestamp; otherwise [FreshnessStatus.FRESH].
     */
    fun evaluateFreshness(
        lineTimestamps: Map<Int, Long>,
        commentRange: IntRange,
        bodyRange: IntRange,
    ): FreshnessStatus {
        if (commentRange.isEmpty() || bodyRange.isEmpty()) return FreshnessStatus.FRESH
        val maxCommentTime = commentRange.mapNotNull { lineTimestamps[it + 1] }.maxOrNull()
            ?: return FreshnessStatus.FRESH
        val maxBodyTime = bodyRange.mapNotNull { lineTimestamps[it + 1] }.maxOrNull()
            ?: return FreshnessStatus.FRESH

        return if (maxBodyTime > maxCommentTime) FreshnessStatus.STALE else FreshnessStatus.FRESH
    }

    /**
     * Parses `git blame --line-porcelain` output into a map of `1-based line number -> epoch seconds`.
     * Uncommitted lines (`0000000000000000000000000000000000000000`) are assigned [Long.MAX_VALUE].
     */
    fun parsePorcelainTimestamps(porcelainOutput: String): Map<Int, Long> {
        val result = HashMap<Int, Long>()
        var currentLine: Int? = null
        var currentUncommitted = false

        for (rawLine in porcelainOutput.split('\n')) {
            val line = rawLine.trimEnd('\r')
            val headerMatch = headerLineRegex.matchEntire(line)
            if (headerMatch != null) {
                val sha = headerMatch.groupValues[1]
                val finalLineNum = headerMatch.groupValues[2].toIntOrNull()
                currentLine = finalLineNum
                currentUncommitted = sha.all { it == '0' }
                if (currentUncommitted && finalLineNum != null) {
                    result[finalLineNum] = Long.MAX_VALUE
                }
                continue
            }
            if (line.startsWith("author-time ") && currentLine != null && !currentUncommitted) {
                val ts = line.removePrefix("author-time ").trim().toLongOrNull()
                if (ts != null) {
                    result[currentLine] = ts
                }
            }
        }
        return result
    }

    private fun runGitBlame(repoDir: Path, filePath: Path, documentText: String): Map<Int, Long>? {
        return runCatching {
            val targetPath = runCatching {
                repoDir.relativize(filePath).toString().replace('\\', '/')
            }.getOrDefault(filePath.toString())

            val process = ProcessBuilder(
                "git",
                "blame",
                "--line-porcelain",
                "--contents",
                "-",
                "--",
                targetPath,
            )
                .directory(repoDir.toFile())
                .redirectErrorStream(false)
                .start()

            process.outputStream.use { out ->
                out.write(documentText.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }

            val stdout = process.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            val finished = process.waitFor(8, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return@runCatching null
            }
            if (process.exitValue() != 0 || stdout.isBlank()) return@runCatching null
            parsePorcelainTimestamps(stdout)
        }.getOrNull()
    }
}
