package com.semanticunderstanding.core.git

import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class GitTextTest : BasePlatformTestCase() {

    fun testFormerVersionsAreReadLikeTheFile() {
        val file = LightVirtualFile("a.txt").apply { charset = Charsets.ISO_8859_1 }
        assertEquals("größer\n\nEnde\n", GitText.decode("größer\r\n\rEnde\n".toByteArray(Charsets.ISO_8859_1), file))
        for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            file.charset = charset
            assertEquals("größer", GitText.decode("\uFEFFgrößer".toByteArray(charset), file))
            assertEquals("without a byte order mark", "größer", GitText.decode("größer".toByteArray(charset), file))
        }
    }

    fun testTextIsStoredLikeTheFile() {
        val file = LightVirtualFile("a.txt").apply {
            charset = Charsets.UTF_16LE
            bom = byteArrayOf(-1, -2)
            detectedLineSeparator = "\r\n"
        }
        val content = GitText.encode("größer\nEnde", file)
        assertEquals("\uFEFFgrößer\r\nEnde".toByteArray(Charsets.UTF_16LE).toList(), content.toList())
        assertEquals("größer\nEnde", GitText.decode(content, file))
    }
}
