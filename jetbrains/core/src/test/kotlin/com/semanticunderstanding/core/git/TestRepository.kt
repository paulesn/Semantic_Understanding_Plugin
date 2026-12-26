package com.semanticunderstanding.core.git

import org.junit.Assert.assertTrue
import java.nio.file.Path

/** Prepares a repository in [directory] by running git with [arguments], which has to succeed. Returns its output. */
internal fun runGit(directory: Path, vararg arguments: String): String {
    val identity = listOf("-c", "user.name=Test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false")
    // Whatever the developer has configured for all repositories
    val defaults = listOf("core.autocrlf=false", "core.safecrlf=false", "core.excludesFile=", "core.hooksPath=")
    val result = GitProcess().run(directory, identity + defaults.flatMap { listOf("-c", it) } + arguments) as GitResult.Finished
    assertTrue(result.errors, result.isSuccessful)
    return result.output.decodeToString()
}
