package me.rerere.ai.ui

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UIMessagePartTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `server tool round trip preserves provider payload`() {
        val part: UIMessagePart = UIMessagePart.ServerTool(
            toolCallId = "srvtoolu_123",
            toolName = "web_search",
            input = buildJsonObject { put("query", "Kotlin serialization") },
            output = buildJsonArray {
                add(buildJsonObject {
                    put("url", "https://example.com")
                    put("encrypted_content", "encrypted")
                })
            },
            status = ServerToolStatus.COMPLETED,
            metadata = buildJsonObject { put("provider", "claude") },
        )

        val encoded = json.encodeToString(part)
        val encodedObject = json.parseToJsonElement(encoded).jsonObject
        val restored = json.decodeFromString<UIMessagePart>(encoded) as UIMessagePart.ServerTool

        assertEquals("server_tool", encodedObject["type"]?.jsonPrimitive?.content)
        assertEquals("completed", encodedObject["status"]?.jsonPrimitive?.content)
        assertEquals(part, restored)
        assertTrue(restored.isFinished)
    }

    @Test
    fun `server tool tracks in progress state`() {
        val part = UIMessagePart.ServerTool(
            toolCallId = "ws_123",
            toolName = "web_search",
            status = ServerToolStatus.IN_PROGRESS,
        )

        assertEquals(ServerToolStatus.IN_PROGRESS, part.status)
        assertFalse(part.isFinished)
    }

    @Test
    fun `tool memoizes parsed json without polluting serialized payload`() {
        val incomplete = UIMessagePart.Tool(
            toolCallId = "c1",
            toolName = "workspace_write_file",
            input = "{\"path\":\"/workspace/a.txt\",\"text\":\"unclosed",
        )
        val incompleteJson = incomplete.inputAsJson()
        assertTrue(incompleteJson.jsonObject.isEmpty())
        assertTrue(incompleteJson === incomplete.inputAsJson())
        assertEquals(null, incomplete.outputAsJsonOrNull())

        val executed = UIMessagePart.Tool(
            toolCallId = "c2",
            toolName = "workspace_shell",
            input = "{\"command\":\"echo hi\"}",
            output = listOf(UIMessagePart.Text("{\"exitCode\":0,\"stdout\":\"hi\"}")),
        )
        val in1 = executed.inputAsJson()
        val in2 = executed.inputAsJson()
        assertTrue(in1 === in2)
        assertEquals("echo hi", in1.jsonObject["command"]?.jsonPrimitive?.content)

        val out1 = executed.outputAsJsonOrNull()
        val out2 = executed.outputAsJsonOrNull()
        assertTrue(out1 != null && out1 === out2)
        assertEquals("0", out1?.jsonObject?.get("exitCode")?.jsonPrimitive?.content)

        val encoded = json.encodeToString<UIMessagePart>(executed)
        val encodedObj = json.parseToJsonElement(encoded).jsonObject
        assertFalse("cachedInputJson" in encodedObj)
        assertFalse("cachedOutputJson" in encodedObj)
    }

    @Test
    fun `message transient tool and prefix helpers match ground truth`() {
        val pendingTool = UIMessagePart.Tool(
            toolCallId = "p1",
            toolName = "workspace_shell",
            input = "{}",
            approvalState = ToolApprovalState.Pending,
        )
        val doneTool = UIMessagePart.Tool(
            toolCallId = "d1",
            toolName = "workspace_read_file",
            input = "{}",
            output = listOf(UIMessagePart.Text("ok")),
        )
        val doneServer = UIMessagePart.ServerTool(
            toolCallId = "s1",
            toolName = "web_search",
            status = ServerToolStatus.COMPLETED,
        )
        val msg = UIMessage(
            role = me.rerere.ai.core.MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Reasoning("thinking"),
                UIMessagePart.Text("⚠️ 子代理执行失败: timeout"),
                pendingTool,
                doneTool,
                doneServer,
            ),
        )

        assertEquals(2, msg.finishedToolCountCached())
        assertEquals(2, msg.finishedToolCountCached())
        assertEquals(listOf(pendingTool), msg.pendingToolsCached())
        assertTrue(msg.pendingToolsCached() === msg.pendingToolsCached())
        assertTrue(msg.startsWithTextPrefix("⚠️ 子代理执行失败:"))
        assertFalse(msg.startsWithTextPrefix("⚠️ 其他前缀"))

        val msgJson = json.encodeToString(msg)
        val obj = json.parseToJsonElement(msgJson).jsonObject
        assertFalse("cachedFinishedToolCount" in obj)
        assertFalse("cachedPendingTools" in obj)
    }
}
