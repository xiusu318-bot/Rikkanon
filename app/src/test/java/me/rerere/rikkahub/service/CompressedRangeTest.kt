package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 压缩期间只有「被压缩的那段历史」变了才算冲突：保留区怎么改、后面新增什么都无所谓。
 */
class CompressedRangeTest {
    private fun node(text: String): MessageNode = UIMessage.user(text).toMessageNode()

    private fun fingerprint(nodes: List<MessageNode>) = nodes.map { it.id to it.currentMessage.id }

    @Test
    fun `unchanged range stays intact when later nodes change`() {
        val a = node("a")
        val b = node("b")
        val fingerprint = fingerprint(listOf(a, b))

        // 保留区被换掉、后面又多了两条
        val latest = listOf(a, b, node("c2"), node("d"))

        assertTrue(isCompressedRangeIntact(latest, b.id, fingerprint))
    }

    @Test
    fun `anchor deleted is not intact`() {
        val a = node("a")
        val b = node("b")
        val fingerprint = fingerprint(listOf(a, b))

        assertFalse(isCompressedRangeIntact(listOf(a, node("x")), b.id, fingerprint))
    }

    @Test
    fun `a node removed inside the range is not intact`() {
        val a = node("a")
        val b = node("b")
        val c = node("c")
        val fingerprint = fingerprint(listOf(a, b, c))

        assertFalse(isCompressedRangeIntact(listOf(a, c), c.id, fingerprint))
    }

    @Test
    fun `a node inserted inside the range is not intact`() {
        val a = node("a")
        val b = node("b")
        val fingerprint = fingerprint(listOf(a, b))

        assertFalse(isCompressedRangeIntact(listOf(a, node("x"), b), b.id, fingerprint))
    }

    @Test
    fun `switching the branch inside the range is not intact`() {
        val a = node("a")
        val b = node("b")
        val fingerprint = fingerprint(listOf(a, b))
        val edited = b.copy(messages = b.messages + UIMessage.user("b2"), selectIndex = 1)

        assertFalse(isCompressedRangeIntact(listOf(a, edited), b.id, fingerprint))
    }

    @Test
    fun `a node without a valid current message is not intact`() {
        val a = node("a")
        val b = node("b")
        val fingerprint = fingerprint(listOf(a, b))
        val broken = b.copy(selectIndex = 5)

        assertFalse(isCompressedRangeIntact(listOf(a, broken), b.id, fingerprint))
    }

    @Test
    fun `an unrelated id is not intact`() {
        val a = node("a")
        val b = node("b")
        val fingerprint = fingerprint(listOf(a, b))

        assertFalse(isCompressedRangeIntact(listOf(a, b), Uuid.random(), fingerprint))
    }
}
