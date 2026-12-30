package me.rerere.rikkahub.data.db.fts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FtsMatchQueryTest {
    private fun build(keyword: String) = buildFtsMatchQuery(keyword) { "<$it>" }

    @Test
    fun `a chinese run becomes one phrase that must appear in order`() {
        assertEquals("\"你\" + \"好\" + \"世\" + \"界\"", build("你好世界"))
        assertEquals("\"好\"", build("好"))
    }

    @Test
    fun `sends ascii runs to simple_query and joins segments with AND`() {
        assertEquals("<GPT4> AND \"模\" + \"型\"", build("GPT4模型"))
        assertEquals("\"周\" + \"杰\" + \"伦\" AND <jay>", build("周杰伦 jay"))
    }

    @Test
    fun `punctuation and symbols split the query instead of breaking it`() {
        assertEquals("\"你\" + \"好\" AND \"世\" + \"界\"", build("你好，世界"))
        // 全角空格
        assertEquals("\"这\" + \"是\" AND \"一\" + \"个\"", build("这是　一个"))
        assertEquals("<GPT> AND <4>", build("GPT-4"))
        assertEquals("\"引\"", build("引\""))
        assertEquals("\"好\"", build("😀好"))
        // 代理对整体当一个字
        assertEquals("\"𠮷\" + \"好\"", build("𠮷好"))
    }

    @Test
    fun `returns null for blank keywords`() {
        assertNull(build("   "))
        assertNull(build("，。！"))
        assertNull(buildFtsMatchQuery("abc") { "" })
    }
}
