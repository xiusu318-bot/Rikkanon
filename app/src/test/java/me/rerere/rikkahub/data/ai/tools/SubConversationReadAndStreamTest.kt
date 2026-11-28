package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.streamingUiEmitIntervalNanos
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.service.sliceSubConversationMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class SubConversationReadAndStreamTest {

    @Test
    fun `streamingUiEmitIntervalNanos disables artificial throttle for normal lengths and scales for huge outputs`() {
        assertEquals(0L, streamingUiEmitIntervalNanos(0))
        assertEquals(0L, streamingUiEmitIntervalNanos(3_500))
        assertEquals(0L, streamingUiEmitIntervalNanos(7_999))
        assertEquals(16_000_000L, streamingUiEmitIntervalNanos(8_000))
        assertEquals(16_000_000L, streamingUiEmitIntervalNanos(23_999))
        assertEquals(32_000_000L, streamingUiEmitIntervalNanos(24_000))
        assertEquals(32_000_000L, streamingUiEmitIntervalNanos(120_000))
    }

    @Test
    fun `sliceSubConversationMessages defaults to latest 5 messages in chronological order`() {
        val dialogue = (0 until 10).map { i ->
            UIMessage(
                role = if (i % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
                parts = listOf(UIMessagePart.Text("msg-$i")),
            )
        }

        val defaultOutcome = sliceSubConversationMessages(dialogue = dialogue)
        assertEquals(listOf(5, 6, 7, 8, 9), defaultOutcome.snapshots.map { it.position })
        assertEquals(listOf("msg-5", "msg-6", "msg-7", "msg-8", "msg-9"), defaultOutcome.snapshots.map { it.text })
        assertEquals(5, defaultOutcome.omittedEarlierMessages)
        assertFalse(defaultOutcome.hasMoreAfter)

        val pagedOutcome = sliceSubConversationMessages(dialogue = dialogue, offset = 0, limit = 3)
        assertEquals(listOf(0, 1, 2), pagedOutcome.snapshots.map { it.position })
        assertEquals(0, pagedOutcome.omittedEarlierMessages)
        assertTrue(pagedOutcome.hasMoreAfter)
    }

    @Test
    fun `sliceSubConversationMessages supports roles filter, selective include, and tool_call_ids drill-down`() {
        val dialogue = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task 1"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Reasoning(reasoning = "thinking step 1"),
                    UIMessagePart.Tool(
                        toolCallId = "call_1",
                        toolName = "workspace_shell",
                        input = """{"command":"echo hi"}""",
                        output = listOf(UIMessagePart.Text("hi\n")),
                    ),
                    UIMessagePart.Text("done 1"),
                ),
                usage = TokenUsage(promptTokens = 100, completionTokens = 20, cachedTokens = 50, totalTokens = 120),
            ),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task 2"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Tool(
                        toolCallId = "call_2",
                        toolName = "workspace_read_file",
                        input = """{"path":"/workspace/a.kt"}""",
                        output = listOf(UIMessagePart.Text("fun main() {}")),
                    ),
                    UIMessagePart.Text("done 2"),
                ),
            ),
        )

        // Filter ASSISTANT only + text only (exclude tool_summary and reasoning)
        val assistantOnly = sliceSubConversationMessages(
            dialogue = dialogue,
            roles = setOf(MessageRole.ASSISTANT),
            include = setOf("text"),
            limit = 5,
        )
        assertEquals(listOf(1, 3), assistantOnly.snapshots.map { it.position })
        assertTrue(assistantOnly.snapshots.all { it.hasText && it.toolSteps.isEmpty() && it.reasoning == null })

        // Include reasoning + tool_input + tool_output + usage, explicitly excluding text
        val deepInspect = sliceSubConversationMessages(
            dialogue = dialogue,
            offset = 1,
            limit = 1,
            include = setOf("reasoning", "tool_input", "tool_output", "usage"),
        )
        assertEquals(1, deepInspect.snapshots.size)
        val snap = deepInspect.snapshots.single()
        assertFalse(snap.hasText)
        assertEquals("thinking step 1", snap.reasoning)
        assertEquals(1, snap.toolSteps.size)
        assertEquals("""{"command":"echo hi"}""", snap.toolSteps[0].fullInput)
        assertEquals("hi\n", snap.toolSteps[0].outputText)
        assertEquals(120, snap.usage?.totalTokens)

        // Direct tool_call_ids drill-down returns only requested tool without dumping messages
        val drillDown = sliceSubConversationMessages(
            dialogue = dialogue,
            toolCallIds = setOf("call_2"),
        )
        assertTrue(drillDown.snapshots.isEmpty())
        assertEquals(1, drillDown.toolDetails.size)
        assertEquals("call_2", drillDown.toolDetails[0].toolCallId)
        assertEquals(3, drillDown.toolDetails[0].messagePosition)
        assertEquals("fun main() {}", drillDown.toolDetails[0].output)
    }

    @Test
    fun `virtual JSON file strips opaque metadata and base64 blobs, expands tool input, and supports path, negative start_line, and grep`() {
        val hugeBase64 = "data:image/png;base64," + "A".repeat(600)
        val activeAssistantMsg = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Reasoning(
                    reasoning = "Investigating error",
                    metadata = JsonObject(mapOf("signature" to JsonPrimitive("SECRET_OPAQUE_SIGNATURE_XYZ"))),
                ),
                UIMessagePart.Tool(
                    toolCallId = "call_err",
                    toolName = "workspace_shell",
                    input = """{"cmd":"./gradlew test"}""",
                    output = listOf(
                        UIMessagePart.Text("BUILD FAILED: MissingSymbolError"),
                        UIMessagePart.Image(url = hugeBase64),
                    ),
                    approvalState = ToolApprovalState.Approved,
                ),
                UIMessagePart.Text("Found the root cause."),
            ),
        )
        val unselectedDraftMsg = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("DISCARDED_DRAFT_BRANCH")),
        )
        val conv = Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            title = "Sub Debug",
            workspaceCwd = "/workspace/hub",
            messageNodes = listOf(
                MessageNode(
                    messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Run tests")))),
                    selectIndex = 0,
                ),
                MessageNode(
                    messages = listOf(unselectedDraftMsg, activeAssistantMsg),
                    selectIndex = 1,
                ),
            ),
        )

        val root = buildSubConversationStorageJson(
            logicalId = "sub_1",
            conversation = conv,
            status = "completed",
            assistantName = "Coder",
            modelName = "claude-sonnet",
        )

        // Entire virtual file strips opaque signature & discarded draft, folds base64
        val fullRead = readVirtualJsonFile(root = root, startLine = 1, lineCount = 400)
        val fullContent = fullRead["content"]!!.jsonPrimitive.content
        assertFalse(fullContent.contains("SECRET_OPAQUE_SIGNATURE_XYZ"))
        assertFalse(fullContent.contains("DISCARDED_DRAFT_BRANCH"))
        assertTrue(fullContent.contains("<omitted base64 (600 chars)>"))
        assertTrue(fullContent.contains("\"branch_count\": 2"))
        assertTrue(fullContent.contains("\"cmd\": \"./gradlew test\""))

        // json_path with negative index drills directly into last message's tool part
        val toolNode = resolveSubConversationJsonPath(root, "messages[-1].parts[1].input.cmd")
        assertEquals("./gradlew test", toolNode.jsonPrimitive.content)

        // Negative start_line reads from the tail of the virtual file
        val totalLines = fullRead["total_lines"]!!.jsonPrimitive.int
        val tailRead = readVirtualJsonFile(root = root, startLine = -5, lineCount = 10)
        assertEquals((totalLines - 4).coerceAtLeast(1), tailRead["returned_start_line"]!!.jsonPrimitive.int)
        assertEquals(totalLines, tailRead["returned_end_line"]!!.jsonPrimitive.int)
        assertFalse(tailRead["has_more"]!!.jsonPrimitive.content.toBoolean())

        // Query search locates keyword with line numbers
        val searchRead = readVirtualJsonFile(root = root, query = "MissingSymbolError", contextLines = 1)
        assertEquals("search", searchRead["mode"]!!.jsonPrimitive.content)
        assertEquals(1, searchRead["total_matches"]!!.jsonPrimitive.int)
        assertTrue(searchRead["content"]!!.jsonPrimitive.content.contains("MissingSymbolError"))

        // Subtree json_path also works cleanly inside readVirtualJsonFile
        val subTree = readVirtualJsonFile(root = root, jsonPath = "$.messages[-1].parts[0]")
        assertEquals("messages[-1].parts[0]", subTree["json_path"]!!.jsonPrimitive.content.removePrefix("$."))
        assertTrue(subTree["content"]!!.jsonPrimitive.content.contains("Investigating error"))
        assertNull(subTree["truncated_by_char_limit"])
    }
}
