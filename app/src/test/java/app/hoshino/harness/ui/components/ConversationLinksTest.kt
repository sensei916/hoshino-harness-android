package app.hoshino.harness.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationLinksTest {
    @Test fun bareUrlAmongChineseWordsRetainsDestinationAndHidesTracking() {
        val address = "https://github.com/user/repo/blob/main/%E6%89%8B%E5%86%8C.md?utm_source=a&fbclid=b&signature=private"
        val text = "阅读${address}然后继续。"
        val range = conversationLinks(text).single()
        assertEquals("阅读", text.substring(0, range.start))
        assertEquals("然后继续。", text.substring(range.end))
        assertEquals(address, range.link.url)
        assertEquals("github.com/…/手册.md", range.link.label)
        assertEquals("github.com · …/手册.md", range.link.summary)
        assertEquals(LinkKind.Repository, range.link.kind)
    }

    @Test fun nestedMarkdownBalancedUrlAndCode() {
        val address = "https://example.org/guide_(overview).pdf?utm_campaign=a"
        val text = "**[查看 [入门] 指南]($address \"打开 PDF\")**，`https://example.org/sample`"
        val range = conversationLinks(text).single()
        assertEquals("查看 [入门] 指南", range.link.label)
        assertEquals(address, range.link.url)
        assertEquals(LinkKind.Document, range.link.kind)
        assertEquals("**，`https://example.org/sample`", text.substring(range.end))
    }

    @Test fun excessivePathsAndLabelsKeepImportantParts() {
        val address = "https://example.org/${"a".repeat(510)}/${"一".repeat(90)}README.md"
        val explicit = conversationLinks("<$address>").single().link
        assertEquals(address, explicit.url)
        assertTrue(explicit.summary.startsWith("example.org"))
        assertTrue(explicit.summary.endsWith("README.md"))
        assertTrue(explicit.label.length <= 36)
        val hidden = conversationLinks("[${"x".repeat(500)}]($address)").single().link
        assertTrue(hidden.label.length <= 36)
        assertFalse(hidden.label.contains('?'))
        assertEquals("https://example.com/file?a=(b)", conversationLinks("(https://example.com/file?a=(b)).").single().link.url)
    }

    @Test fun removesBidiControlsFromDisplayAndRejectsUnsupportedDestinations() {
        assertEquals("xn--bcher-kva.example/a+b.mp4", conversationLink("https://xn--bcher-kva.example/a+b%E2%80%AE.mp4")?.label)
        assertNull(conversationLink("file:///etc/hosts"))
        assertNull(conversationLink("https://example.com@evil.test/x"))
        assertTrue(conversationLinks("https://").isEmpty())
        assertEquals("YouTube 视频", conversationLink("https://www.youtube.com/watch?v=abc&utm_source=ignored")?.label)
    }
}
