package app.hoshino.harness.phone

import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.AttachmentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.26 悬浮卡附件：上限、去重、删除、发出成功才清、chip 文本、只有附件时的文字。 */
class CapsuleAttachmentsTest {
    private fun img(i: Int) = Attachment("00000000-0000-0000-0000-00000000000$i", "IMG_$i.jpg", AttachmentKind.Image, "12 KB")
    private fun file(i: Int) = Attachment("10000000-0000-0000-0000-00000000000$i", "报告$i.pdf", AttachmentKind.File, "300 KB")

    @Test fun addRemoveAndDedupe() {
        val a = CapsuleAttachments()
        assertTrue(a.isEmpty)
        assertEquals(2, a.add(listOf(img(1), file(1))))
        assertEquals(0, a.add(listOf(img(1))))
        assertTrue(a.hasImages)
        assertTrue(a.remove(img(1).id))
        assertFalse(a.hasImages)
        assertEquals(listOf(file(1)), a.list)
    }

    @Test fun capAtNine() {
        val a = CapsuleAttachments()
        val many = (0 until 12).map { Attachment("id-$it", "f$it.txt", AttachmentKind.File) }
        assertEquals(CapsuleAttachments.MAX, a.add(many))
        assertEquals(CapsuleAttachments.MAX, a.list.size)
    }

    @Test fun sentClearsOnlyWhatWasSent() {
        val a = CapsuleAttachments()
        a.add(listOf(img(1), img(2)))
        val sending = a.list
        a.add(listOf(file(3))) // 发送途中新加的
        a.sent(sending)
        assertEquals(listOf(file(3)), a.list)
    }

    @Test fun chipLabelKeepsExtension() {
        assertEquals("IMG_1.jpg", CapsuleAttachments.chipLabel("IMG_1.jpg"))
        val long = CapsuleAttachments.chipLabel("2026年第四季度经营分析报告最终版.pdf")
        assertTrue(long.endsWith("….pdf"))
        assertTrue(long.length <= 14)
    }

    @Test fun textForAttachmentsOnly() {
        assertEquals("看看这个", CapsuleAttachments.textFor(" 看看这个 ", listOf(img(1))))
        assertEquals("（见附件）", CapsuleAttachments.textFor("", listOf(img(1))))
        assertEquals("（见 2 个附件）", CapsuleAttachments.textFor("  ", listOf(img(1), file(2))))
        assertEquals("", CapsuleAttachments.textFor("", emptyList()))
    }
}
