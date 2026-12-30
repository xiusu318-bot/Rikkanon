package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CompressionDocumentsTest {

    // ---- 拆分 ----

    @Test
    fun `text without headings becomes one document`() {
        assertEquals(listOf("just some text\nmore text"), parseSummaryDocuments("  just some text\nmore text  "))
    }

    @Test
    fun `blank text yields no documents`() {
        assertEquals(emptyList<String>(), parseSummaryDocuments("   \n\n "))
    }

    @Test
    fun `top level headings split sections verbatim and deeper headings stay inside`() {
        val sections = parseSummaryDocuments(
            """
            # 目标与约束
            - 目标：X
            ## 细节
            - Y

            # 已改文件
            - a.kt
            """.trimIndent()
        )

        assertEquals(
            listOf("# 目标与约束\n- 目标：X\n## 细节\n- Y", "# 已改文件\n- a.kt"),
            sections,
        )
    }

    @Test
    fun `summary with only level two headings splits at level two and keeps them as they are`() {
        assertEquals(listOf("## 背景\nb", "## 现状\nc"), parseSummaryDocuments("## 背景\nb\n\n## 现状\nc"))
    }

    @Test
    fun `text before the first heading is its own section`() {
        assertEquals(listOf("前言", "# A\na"), parseSummaryDocuments("前言\n# A\na"))
    }

    @Test
    fun `hash lines inside code fences are not headings`() {
        val sections = parseSummaryDocuments("# A\n```sh\n# not a heading\n```\n# B\nb")

        assertEquals(listOf("# A\n```sh\n# not a heading\n```", "# B\nb"), sections)
    }

    @Test
    fun `hash inside a code fence does not change the split level`() {
        val sections = parseSummaryDocuments("## 背景\n```sh\n# comment\n```\n\n## 现状\nc")

        assertEquals(listOf("## 背景\n```sh\n# comment\n```", "## 现状\nc"), sections)
    }

    @Test
    fun `legacy bracket format is not recognized as documents`() {
        val text = "[压缩文档 1/2] 目标\nbody\n\n[压缩文档 2/2] 现状\nbody2"

        assertEquals(listOf(text), parseSummaryDocuments(text))
    }

    @Test
    fun `parse and join round trip`() {
        val sections = parseSummaryDocuments("前言\n# A\na\n## a1\nx\n\n# B\nb")

        assertEquals(sections, parseSummaryDocuments(sections.joinToString("\n\n")))
    }

    // ---- 收集器：写入模式（没有上一份摘要） ----

    @Test
    fun `write mode only offers the write tool and keeps the legacy render format`() = runBlocking {
        val collector = CompressionDocCollector(0, 0, 0, 0, maxToolCalls = 12)

        assertFalse(collector.editMode)
        assertEquals(listOf("write_compression_document"), collector.tools().map { it.name })

        val result = call(collector.tool("write_compression_document")) {
            put("name", "目标")
            put("content", "内容")
        }

        assertEquals(1, result.getValue("saved").jsonPrimitive.content.toInt())
        assertEquals(1, collector.documentCount)
        assertEquals(1, collector.changeCount)
        assertEquals("[压缩文档 1/1] 目标\n内容", collector.render())
    }

    @Test
    fun `token limit rejects an oversized document without saving it`() {
        val collector = CompressionDocCollector(0, 0, minTokens = 0, maxTokens = 1, maxToolCalls = 12)

        val message = assertToolFails(collector.tool("write_compression_document")) {
            put("name", "目标")
            put("content", "这段内容明显超过一个 token")
        }

        assertTrue(message.contains("超过上限"))
        assertEquals(0, collector.documentCount)
        assertEquals(0, collector.changeCount)
        assertEquals(1, collector.toolCallCount)
    }

    // ---- 收集器：编辑模式（有上一份摘要） ----

    private fun editCollector(text: String, maxToolCalls: Int = 12) = CompressionDocCollector(
        minCount = 0,
        maxCount = 0,
        minTokens = 0,
        maxTokens = 0,
        maxToolCalls = maxToolCalls,
        existing = parseSummaryDocuments(text),
    )

    @Test
    fun `edit mode offers edit and delete tools and renders the sections joined`() {
        val collector = editCollector("# A\na\n\n# B\nb")

        assertTrue(collector.editMode)
        assertEquals(
            listOf("write_compression_document", "edit_compression_document", "delete_compression_document"),
            collector.tools().map { it.name },
        )
        assertEquals("# A\na\n\n# B\nb", collector.render())
        assertTrue(collector.renderForModel().contains("<doc id=\"D2\">\n# B\nb\n</doc>"))
    }

    @Test
    fun `replace keeps the untouched text verbatim`() = runBlocking {
        val collector = editCollector("# A\nline1\nline2\n\n# B\nb")

        val result = call(collector.tool("edit_compression_document")) {
            put("id", "D1")
            put("old_text", "line2")
            put("new_text", "line2 changed")
        }

        assertEquals("# A\nline1\nline2 changed", result.getValue("document").jsonPrimitive.content)
        assertEquals("# A\nline1\nline2 changed\n\n# B\nb", collector.render())
        assertEquals(1, collector.changeCount)
    }

    @Test
    fun `replace tolerates indentation differences`() = runBlocking {
        val collector = editCollector("# A\n- item one\n- item two")

        val result = call(collector.tool("edit_compression_document")) {
            put("id", "d1")
            put("old_text", "  - item two")
            put("new_text", "- item two (done)")
        }

        assertEquals("line_trimmed", result.getValue("matchStrategy").jsonPrimitive.content)
        assertEquals("# A\n- item one\n- item two (done)", collector.render())
    }

    @Test
    fun `omitting old_text appends to the end of the document`() = runBlocking {
        val collector = editCollector("# A\na\n\n# B\nb")

        val result = call(collector.tool("edit_compression_document")) {
            put("id", "D2")
            put("new_text", "b2")
        }

        assertEquals("append", result.getValue("mode").jsonPrimitive.content)
        assertEquals("# A\na\n\n# B\nb\nb2", collector.render())
    }

    @Test
    fun `edits are not checked for structure`() = runBlocking {
        val collector = editCollector("# A\nline1\n\n# B\nb")
        val tool = collector.tool("edit_compression_document")

        // 正文里写进一级标题、删掉标题都照存：摘要只是一条消息，下一轮拆不出来就当一份大文档
        call(tool) {
            put("id", "D1")
            put("old_text", "line1")
            put("new_text", "line1\n# C")
        }
        assertEquals("# A\nline1\n# C\n\n# B\nb", collector.render())

        call(tool) {
            put("id", "D2")
            put("old_text", "# B")
            put("new_text", "")
        }
        assertEquals("# A\nline1\n# C\n\n\nb", collector.render())
    }

    @Test
    fun `unknown document id is rejected`() {
        val collector = editCollector("# A\na")

        val message = assertToolFails(collector.tool("edit_compression_document")) {
            put("id", "D9")
            put("new_text", "x")
        }

        assertTrue(message.contains("没有文档 D9"))
    }

    @Test
    fun `missing old_text reports the current document content`() {
        val collector = editCollector("# A\na")

        val message = assertToolFails(collector.tool("edit_compression_document")) {
            put("id", "D1")
            put("old_text", "not here")
            put("new_text", "x")
        }

        assertTrue(message.contains("old_text was not found"))
        assertTrue(message.contains("# A\na"))
    }

    @Test
    fun `delete removes the document and keeps the ids of the others`() = runBlocking {
        val collector = editCollector("# A\na\n\n# B\nb\n\n# C\nc")

        val result = call(collector.tool("delete_compression_document")) { put("id", "D2") }

        assertEquals(2, result.getValue("remaining").jsonPrimitive.content.toInt())
        assertEquals("# A\na\n\n# C\nc", collector.render())
        val forModel = collector.renderForModel()
        assertTrue(forModel.contains("id=\"D1\""))
        assertTrue(forModel.contains("id=\"D3\""))
        assertFalse(forModel.contains("id=\"D2\""))
        // 编号在一轮里保持稳定：D3 被删后仍然叫 D3
        assertToolFails(collector.tool("edit_compression_document")) {
            put("id", "D2")
            put("new_text", "x")
        }
        Unit
    }

    @Test
    fun `deleting the last document leaves an empty summary`() = runBlocking {
        val collector = editCollector("# A\na")

        call(collector.tool("delete_compression_document")) { put("id", "D1") }

        assertEquals("", collector.render())
        assertEquals(0, collector.documentCount)
    }

    @Test
    fun `write appends a new markdown document after the existing ones`() = runBlocking {
        val collector = editCollector("此前摘要")

        call(collector.tool("write_compression_document")) {
            put("name", "新主题")
            put("content", "x")
        }

        assertEquals("此前摘要\n\n# 新主题\nx", collector.render())
        assertTrue(collector.renderForModel().contains("id=\"D2\""))
    }

    @Test
    fun `tool call limit applies to edit tools`() {
        val collector = editCollector("# A\na", maxToolCalls = 1)
        val tool = collector.tool("edit_compression_document")

        runBlocking { call(tool) { put("id", "D1"); put("new_text", "a2") } }
        val message = assertToolFails(tool) { put("id", "D1"); put("new_text", "a3") }

        assertTrue(message.contains("工具调用次数上限"))
        assertEquals("# A\na\na2", collector.render())
        assertEquals(2, collector.toolCallCount)
    }

    // ---- 辅助 ----

    private fun CompressionDocCollector.tool(name: String): Tool = tools().first { it.name == name }

    private suspend fun call(tool: Tool, args: JsonObjectBuilder.() -> Unit): JsonObject {
        val output = tool.execute(buildJsonObject(args))
        return Json.parseToJsonElement((output.single() as UIMessagePart.Text).text).jsonObject
    }

    private fun assertToolFails(tool: Tool, args: JsonObjectBuilder.() -> Unit): String {
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { tool.execute(buildJsonObject(args)) }
        }
        return error.message.orEmpty()
    }
}
