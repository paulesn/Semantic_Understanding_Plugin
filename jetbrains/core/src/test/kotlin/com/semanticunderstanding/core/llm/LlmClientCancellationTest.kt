package com.semanticunderstanding.core.llm

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.settings.LlmProviderType
import com.semanticunderstanding.core.testing.StallingServer
import java.util.concurrent.TimeUnit

/** Tests that requests end together with the progress they run under. */
class LlmClientCancellationTest : BasePlatformTestCase() {

    fun testCancellingClosesTheConnectionAtOnce() {
        val requests = listOf<Pair<String, (LlmConfig) -> Any>>(
            "generate" to { LlmClient.generate(it, PromptMessages("System rule", "Summarize this")) },
            "fetchModels" to { LlmClient.fetchModels(it) },
        )
        for ((name, request) in requests) {
            for (partialAnswer in listOf("", StallingServer.PARTIAL_BODY)) {
                assertCancellable("$name after '$partialAnswer'", StallingServer(partialAnswer), request)
            }
        }
    }

    private fun assertCancellable(name: String, server: StallingServer, request: (LlmConfig) -> Any) = server.use {
        val config = LlmConfig(LlmProviderType.OPENAI_COMPATIBLE, "${server.url}/v1", "m", "secret")
        val indicator = EmptyProgressIndicator()
        val running = ApplicationManager.getApplication().executeOnPooledThread<Throwable?> {
            runCatching { ProgressManager.getInstance().runProcess({ request(config) }, indicator) }.exceptionOrNull()
        }
        assertTrue(name, server.awaitRequest())
        // Long enough for the headers to have been read
        Thread.sleep(200)
        assertFalse(name, running.isDone)

        indicator.cancel()
        val failure = running.get(1, TimeUnit.SECONDS)
        assertTrue("$name: $failure", failure is ProcessCanceledException)
        assertTrue("$name: still connected", server.awaitDisconnection(millis = 1000))
    }
}
