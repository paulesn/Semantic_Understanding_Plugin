package com.semanticunderstanding.core.git

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.Callable

/**
 * Runs [ask], which asks git, on another thread and waits for the answer. If the user cancels the task that this is called from, git
 * is ended as well.
 */
internal fun <T> GitProcess.awaitCancellable(ask: () -> T): T {
    val answer = AppExecutorUtil.getAppExecutorService().submit(Callable(ask))
    try {
        return ProgressIndicatorUtils.awaitWithCheckCanceled(answer)
    } catch (e: ProcessCanceledException) {
        abort()
        throw e
    }
}
