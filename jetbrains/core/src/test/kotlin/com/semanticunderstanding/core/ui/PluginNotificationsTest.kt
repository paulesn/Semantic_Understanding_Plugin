package com.semanticunderstanding.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PluginNotificationsTest {

    @Test
    fun responsesOfServersAreShownLiterally() {
        assertEquals(
            "HTTP 502: &lt;a href=&quot;http://evil.example&quot;&gt;Sign in&lt;/a&gt; &amp; retry",
            PluginNotifications.toHtml("HTTP 502: <a href=\"http://evil.example\">Sign in</a> & retry"),
        )
        assertEquals("&lt;".repeat(200), PluginNotifications.toHtml("<".repeat(500)))
    }
}
