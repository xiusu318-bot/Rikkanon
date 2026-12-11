package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
import me.rerere.rikkahub.service.CompletedSubAgentReport
import me.rerere.rikkahub.service.SUB_AGENT_DIGEST_MAX_FILES
import me.rerere.rikkahub.service.SUB_AGENT_NOTIFICATION_HEADER
import me.rerere.rikkahub.service.SUB_AGENT_REPORT_TOOL_NAME
import me.rerere.rikkahub.service.SubConversationNote
import me.rerere.rikkahub.service.SubConversationStep
import me.rerere.rikkahub.service.currentTurnSubConversationNotes
import me.rerere.rikkahub.service.SUB_AGENT_INTERRUPT_NOTIFICATION_HEADER
import me.rerere.rikkahub.service.SubConversationPendingToolInfo
import me.rerere.rikkahub.service.buildSubConversationSteps
import me.rerere.rikkahub.service.buildSubConversationTurnDigest
import me.rerere.rikkahub.service.countSubConversationStepsInMessage
import me.rerere.rikkahub.service.formatSubAgentNotification
import me.rerere.rikkahub.service.countFinishedToolCalls
import me.rerere.rikkahub.service.lastSubConversationStep
import me.rerere.rikkahub.service.subConversationWaitReturnReason
import me.rerere.rikkahub.service.sliceSubConversationMessages
import me.rerere.rikkahub.service.sliceSubConversationSteps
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

    @Test
    fun `sliceSubConversationMessages never truncates text, reasoning, tool input or tool output`() {
        val longText = "T".repeat(50_000) + "TEXT_END"
        val longReasoning = "R".repeat(50_000) + "REASONING_END"
        val longInput = """{"content":"${"I".repeat(50_000)}INPUT_END"}"""
        val longOutput = "O".repeat(50_000) + "OUTPUT_END"
        val dialogue = listOf(
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Reasoning(reasoning = longReasoning),
                    UIMessagePart.Tool(
                        toolCallId = "call_big",
                        toolName = "workspace_write_file",
                        input = longInput,
                        output = listOf(UIMessagePart.Text(longOutput)),
                        approvalState = ToolApprovalState.Auto,
                    ),
                    UIMessagePart.Text(longText),
                ),
            ),
        )

        val full = sliceSubConversationMessages(
            dialogue = dialogue,
            include = setOf("text", "reasoning", "tool_input", "tool_output"),
        ).snapshots.single()
        assertTrue(full.text.endsWith("TEXT_END"))
        assertTrue(full.reasoning!!.endsWith("REASONING_END"))
        assertEquals(longInput, full.toolSteps.single().fullInput)
        assertEquals(longOutput, full.toolSteps.single().outputText)

        val detail = sliceSubConversationMessages(
            dialogue = dialogue,
            toolCallIds = setOf("call_big"),
        ).toolDetails.single()
        assertEquals(longInput, detail.input)
        assertEquals(longOutput, detail.output)
    }

    @Test
    fun `virtual JSON file expands string targets into text lines and wraps long lines without losing content`() {
        // 第 2 行超长：关键字 NEEDLE 正好跨在第一个折行边界上，行尾还有 LINE_TAIL
        val beforeNeedle = "x".repeat(JSON_VIEW_WRAP_CHARS - 3)
        val longLine = beforeNeedle + "NEEDLE" + "y".repeat(JSON_VIEW_WRAP_CHARS * 2) + "LINE_TAIL"
        val output = "first line\n" + longLine + "\nlast line"
        val conv = Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            title = "Sub Long",
            messageNodes = listOf(
                MessageNode(
                    messages = listOf(
                        UIMessage(
                            role = MessageRole.ASSISTANT,
                            parts = listOf(
                                UIMessagePart.Tool(
                                    toolCallId = "call_long",
                                    toolName = "workspace_shell",
                                    input = """{"cmd":"cat big.txt"}""",
                                    output = listOf(UIMessagePart.Text(output)),
                                    approvalState = ToolApprovalState.Auto,
                                ),
                            ),
                        ),
                    ),
                    selectIndex = 0,
                ),
            ),
        )
        val root = buildSubConversationStorageJson(logicalId = "sub_1", conversation = conv, status = "completed")
        val path = "messages[0].parts[0].output[0].text"

        val read = readVirtualJsonFile(root = root, jsonPath = path, lineCount = 400)
        assertEquals("text", read["value_type"]!!.jsonPrimitive.content)
        val wrappedCount = (longLine.length + JSON_VIEW_WRAP_CHARS - 1) / JSON_VIEW_WRAP_CHARS
        assertEquals(2 + wrappedCount, read["total_lines"]!!.jsonPrimitive.int)
        val contentLines = read["content"]!!.jsonPrimitive.content.split('\n')
        assertEquals("1: first line", contentLines.first())
        assertEquals("${2 + wrappedCount}: last line", contentLines.last())
        assertTrue(contentLines[1].startsWith("2: "))
        assertTrue(contentLines[2].startsWith("3+ "))
        // 把折出来的各段拼回去必须与原始行完全一致
        val rebuilt = contentLines.subList(1, 1 + wrappedCount).joinToString("") { it.substringAfter(' ') }
        assertEquals(longLine, rebuilt)

        // 翻页：一次只读 1 行也能读到超长行的最后一段
        val lastSegment = readVirtualJsonFile(root = root, jsonPath = path, startLine = 1 + wrappedCount, lineCount = 1)
        assertTrue(lastSegment["content"]!!.jsonPrimitive.content.endsWith("LINE_TAIL"))
        assertTrue(lastSegment["has_more"]!!.jsonPrimitive.content.toBoolean())

        // 关键字跨在折行边界上也能搜到，命中行号是它开始的那一段
        val search = readVirtualJsonFile(root = root, jsonPath = path, query = "needle", contextLines = 0)
        assertEquals(1, search["total_matches"]!!.jsonPrimitive.int)
        assertTrue(search["content"]!!.jsonPrimitive.content.startsWith("2: "))

        // 不带 json_path 读整个文件：长字符串那一行同样折行，行尾内容不丢
        val whole = readVirtualJsonFile(root = root, lineCount = 400)
        assertEquals("json", whole["value_type"]!!.jsonPrimitive.content)
        assertTrue(whole["content"]!!.jsonPrimitive.content.contains("LINE_TAIL"))
    }

    private fun stepTimelineDialogue(): List<UIMessage> = listOf(
        UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task"))),
        UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Reasoning(reasoning = "r1"),
                UIMessagePart.Text("plan"),
                UIMessagePart.Tool(
                    toolCallId = "call_1",
                    toolName = "workspace_shell",
                    input = """{"command":"ls"}""",
                    output = listOf(UIMessagePart.Text("a.kt\nb.kt")),
                ),
                UIMessagePart.Tool(
                    toolCallId = "call_2",
                    toolName = "workspace_read_file",
                    input = """{"path":"a.kt"}""",
                    output = listOf(UIMessagePart.Text("fun main() {}")),
                ),
                UIMessagePart.Reasoning(reasoning = "r2"),
                UIMessagePart.Text("middle"),
                UIMessagePart.Tool(
                    toolCallId = "call_3",
                    toolName = "workspace_shell",
                    input = """{"command":"./gradlew test"}""",
                    output = listOf(UIMessagePart.Text("BUILD SUCCESSFUL")),
                ),
                UIMessagePart.Text("done"),
            ),
            usage = TokenUsage(promptTokens = 100, completionTokens = 20, cachedTokens = 50, totalTokens = 120),
        ),
    )

    @Test
    fun `sliceSubConversationSteps returns the latest 5 steps with full tool calls and ready-made paging offsets`() {
        val dialogue = stepTimelineDialogue()

        // 一整轮是同一条助手消息，但摊开后是 7 步：用户消息、正文、工具调用各占一步
        val all = buildSubConversationSteps(dialogue)
        assertEquals(listOf("user", "text", "tool", "tool", "text", "tool", "text"), all.map { it.type })
        assertEquals((1..7).toList(), all.map { it.step })
        assertEquals(listOf(0, 1, 1, 1, 1, 1, 1), all.map { it.messagePosition })

        // 默认取最后 5 步，工具步骤带完整入参与返回，思考默认不带
        val latest = sliceSubConversationSteps(dialogue = dialogue)
        assertEquals(7, latest.totalSteps)
        assertEquals(listOf(3, 4, 5, 6, 7), latest.steps.map { it.step })
        assertEquals("""{"command":"ls"}""", latest.steps[0].toolInput)
        assertEquals("a.kt\nb.kt", latest.steps[0].toolOutput)
        assertEquals("middle", latest.steps[2].text)
        assertTrue(latest.steps.all { it.reasoning == null && it.usage == null })
        assertNull(latest.nextOffset)

        // prev_offset 照抄即可翻到上一页，不漏不重
        val earlier = sliceSubConversationSteps(dialogue = dialogue, offset = latest.prevOffset)
        assertEquals(1, latest.prevOffset)
        assertEquals(listOf(1, 2, 3, 4, 5), earlier.steps.map { it.step })
        assertNull(earlier.prevOffset)
        assertEquals(6, earlier.nextOffset)

        val lastTwo = sliceSubConversationSteps(dialogue = dialogue, limit = 2)
        assertEquals(listOf(6, 7), lastTwo.steps.map { it.step })
        val beforeLastTwo = sliceSubConversationSteps(dialogue = dialogue, offset = lastTwo.prevOffset, limit = 2)
        assertEquals(listOf(4, 5), beforeLastTwo.steps.map { it.step })
        assertEquals(2, beforeLastTwo.prevOffset)
        assertEquals(6, beforeLastTwo.nextOffset)

        // 负数 offset 从末尾数
        val fromEnd = sliceSubConversationSteps(dialogue = dialogue, offset = -3, limit = 2)
        assertEquals(listOf(5, 6), fromEnd.steps.map { it.step })
        assertEquals(7, fromEnd.nextOffset)
    }

    @Test
    fun `sliceSubConversationSteps keeps step numbers fixed across growth, include and role filters`() {
        val dialogue = stepTimelineDialogue()

        // include 只增加附加内容，不改变编号；思考挂在它后面那一步上，用量挂在该消息最后一步上
        val withExtras = sliceSubConversationSteps(
            dialogue = dialogue,
            offset = 1,
            limit = 100,
            include = setOf("reasoning", "usage"),
        )
        assertEquals((1..7).toList(), withExtras.steps.map { it.step })
        assertEquals("r1", withExtras.steps[1].reasoning)
        assertEquals("r2", withExtras.steps[4].reasoning)
        assertEquals(120, withExtras.steps[6].usage?.totalTokens)
        assertTrue(withExtras.steps.subList(0, 6).all { it.usage == null })

        // roles 筛选后编号保持原样，只是跳过被滤掉的步骤
        val assistantOnly = sliceSubConversationSteps(
            dialogue = dialogue,
            offset = 1,
            limit = 100,
            roles = setOf(MessageRole.ASSISTANT),
        )
        assertEquals((2..7).toList(), assistantOnly.steps.map { it.step })

        // 正在思考：末尾的思考暂时自成一步；之后正文到来，沿用同一个编号
        val thinking = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Tool(
                        toolCallId = "call_1",
                        toolName = "workspace_shell",
                        input = """{"command":"ls"}""",
                        output = listOf(UIMessagePart.Text("a.kt")),
                    ),
                    UIMessagePart.Reasoning(reasoning = "deciding"),
                ),
            ),
        )
        val whileThinking = buildSubConversationSteps(thinking)
        assertEquals(listOf("user", "tool", "reasoning"), whileThinking.map { it.type })
        assertEquals("deciding", whileThinking.last().reasoning)

        val afterAnswer = buildSubConversationSteps(
            listOf(
                thinking[0],
                thinking[1].copy(parts = thinking[1].parts + UIMessagePart.Text("answer")),
            )
        )
        assertEquals(listOf("user", "tool", "text"), afterAnswer.map { it.type })
        assertEquals(listOf(1, 2, 3), afterAnswer.map { it.step })
        assertEquals("answer", afterAnswer.last().text)
        assertEquals("deciding", afterAnswer.last().reasoning)
    }

    @Test
    fun `sliceSubConversationSteps returns exactly the requested tool calls regardless of limit`() {
        val picked = sliceSubConversationSteps(
            dialogue = stepTimelineDialogue(),
            limit = 1,
            toolCallIds = setOf("call_1", "call_3"),
        )
        assertEquals(listOf(3, 6), picked.steps.map { it.step })
        assertEquals(listOf("call_1", "call_3"), picked.steps.map { it.toolCallId })
        assertEquals("BUILD SUCCESSFUL", picked.steps[1].toolOutput)
        assertEquals(7, picked.totalSteps)
        assertNull(picked.prevOffset)
        assertNull(picked.nextOffset)
    }

    @Test
    fun `lastSubConversationStep reports what the sub-agent is doing now and never leaks the previous turn`() {
        val user = UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task")))
        val runningTool = UIMessagePart.Tool(
            toolCallId = "call_2",
            toolName = "workspace_shell",
            input = """{"command":"./gradlew test"}""",
            output = emptyList(),
        )
        val running = listOf(
            user,
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Reasoning(reasoning = "thinking"),
                    UIMessagePart.Text("let me look"),
                    UIMessagePart.Tool(
                        toolCallId = "call_1",
                        toolName = "workspace_shell",
                        input = """{"command":"ls"}""",
                        output = listOf(UIMessagePart.Text("a.kt")),
                    ),
                    runningTool,
                ),
            ),
        )

        // 正在跑：最后一步是那次还没返回的工具调用，编号与 conversation_read 一致，不带思考
        val now = lastSubConversationStep(buildSubConversationSteps(running), allowToolDetails = true)!!
        assertEquals(4, now.step)
        assertEquals("tool", now.type)
        assertEquals("call_2", now.toolCallId)
        assertEquals(false, now.isExecuted)
        assertNull(now.reasoning)

        // 没有免审批的查看权限：只给最后一段正文，不暴露工具调用
        val textOnly = lastSubConversationStep(buildSubConversationSteps(running), allowToolDetails = false)!!
        assertEquals("text", textOnly.type)
        assertEquals("let me look", textOnly.text)

        // 跑完了：最后一步是结论
        val finished = listOf(
            user,
            running[1].copy(
                parts = running[1].parts.dropLast(1) +
                    runningTool.copy(output = listOf(UIMessagePart.Text("BUILD SUCCESSFUL"))) +
                    UIMessagePart.Text("all tests pass"),
            ),
        )
        assertEquals("all tests pass", lastSubConversationStep(buildSubConversationSteps(finished), true)!!.text)

        // 刚追问、子代理还没产出任何东西：不把上一轮的结论或主代理自己的消息当成最后一步
        val followUp = finished + UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("now fix it")))
        assertNull(lastSubConversationStep(buildSubConversationSteps(followUp), allowToolDetails = true))

        // 步数按已有结果的工具调用算
        assertEquals(1, countFinishedToolCalls(running))
        assertEquals(2, countFinishedToolCalls(finished))
    }

    @Test
    fun `subConversationWaitReturnReason applies the same rules to one sub-agent and to a batch`() {
        fun reason(
            statuses: List<String>,
            newToolCalls: List<Int> = statuses.map { 0 },
            steps: Int? = null,
            timedOut: Boolean = false,
        ) = subConversationWaitReturnReason(statuses, newToolCalls, steps, timedOut)

        // 还在跑、没到任何条件：继续等
        assertNull(reason(listOf("running")))
        assertNull(reason(listOf("running", "completed")))
        assertNull(reason(listOf("running", "running"), newToolCalls = listOf(2, 4), steps = 5))

        // 全部不在跑了才算结束（等用户审批的不算在跑）
        assertEquals("all_settled", reason(listOf("completed")))
        assertEquals("all_settled", reason(listOf("completed", "waiting_user_approval", "failed")))

        // 有一个需要主代理处理：不等其他的
        assertEquals("needs_attention", reason(listOf("running", "waiting_approval")))
        assertEquals("needs_attention", reason(listOf("running", "failed")))
        assertEquals("needs_attention", reason(listOf("interrupted_by_user", "running")))
        assertNull(reason(listOf("running", "waiting_user_approval")))

        // 任意一个达到步数就返回；不设步数时步数不起作用
        assertEquals("steps_reached", reason(listOf("running", "running"), newToolCalls = listOf(1, 5), steps = 5))
        assertEquals("steps_reached", reason(listOf("running"), newToolCalls = listOf(7), steps = 5))
        assertNull(reason(listOf("running"), newToolCalls = listOf(99)))

        // 到时间；timeout_sec=0 就是第一次检查即到时间
        assertEquals("timeout", reason(listOf("running"), timedOut = true))
        assertEquals("all_settled", reason(listOf("completed"), timedOut = true))
        assertEquals("steps_reached", reason(listOf("running"), newToolCalls = listOf(5), steps = 5, timedOut = true))
    }

    @Test
    fun `subConversationWaitReturnReason with returnOnAny returns when a sub-agent that was running stops`() {
        fun reason(
            statuses: List<String>,
            wasRunning: List<Boolean>,
            returnOnAny: Boolean = true,
            timedOut: Boolean = false,
        ) = subConversationWaitReturnReason(
            statuses = statuses,
            newToolCalls = statuses.map { 0 },
            steps = null,
            timedOut = timedOut,
            returnOnAny = returnOnAny,
            wasRunningAtStart = wasRunning,
        )

        // 都还在跑：继续等
        assertNull(reason(listOf("running", "running"), wasRunning = listOf(true, true)))

        // 开始等待时在跑的其中一个停下了（跑完 / 等用户审批）：不等其他的
        assertEquals("any_settled", reason(listOf("completed", "running"), wasRunning = listOf(true, true)))
        assertEquals("any_settled", reason(listOf("running", "waiting_user_approval"), wasRunning = listOf(true, true)))

        // 不开这个选项时行为不变：继续等到全部停下
        assertNull(reason(listOf("completed", "running"), wasRunning = listOf(true, true), returnOnAny = false))

        // 开始等待时就已经停下的不算，否则带着它反复调用会每次都立即返回
        assertNull(reason(listOf("completed", "running"), wasRunning = listOf(false, true)))
        assertEquals("timeout", reason(listOf("completed", "running"), wasRunning = listOf(false, true), timedOut = true))

        // 全部停下、需要处理这两条仍然优先
        assertEquals("all_settled", reason(listOf("completed", "completed"), wasRunning = listOf(true, true)))
        assertEquals("needs_attention", reason(listOf("failed", "running"), wasRunning = listOf(true, true)))
    }

    private fun fileTool(id: String, name: String, path: String, output: String) = UIMessagePart.Tool(
        toolCallId = id,
        toolName = name,
        input = """{"path":"$path"}""",
        output = listOf(UIMessagePart.Text(output)),
    )

    private fun shellTool(id: String) = UIMessagePart.Tool(
        toolCallId = id,
        toolName = "workspace_shell",
        input = """{"command":"ls"}""",
        output = listOf(UIMessagePart.Text("""{"exitCode":0,"stdout":"","stderr":""}""")),
    )

    @Test
    fun `buildSubConversationTurnDigest keeps the last three text segments of the current turn only`() {
        val previousTurn = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("old task"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Text("old answer"),
                    fileTool("old_1", "workspace_write_file", "/workspace/old.txt", """{"path":"/workspace/old.txt"}"""),
                ),
            ),
        )
        val currentTurn = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("new task"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Text("let me look"),
                    shellTool("c1"),
                    UIMessagePart.Reasoning(reasoning = "thinking"),
                    UIMessagePart.Text("now editing"),
                    shellTool("c2"),
                    UIMessagePart.Text("running tests"),
                    shellTool("c3"),
                    UIMessagePart.Text("almost "),
                    UIMessagePart.Text("done"),
                    shellTool("c4"),
                    UIMessagePart.Text("final answer"),
                ),
            ),
        )

        val digest = buildSubConversationTurnDigest(previousTurn + currentTurn)
        // 被工具调用隔开的正文各算一段，相邻的正文部件并成一段；只取最后三段，上一轮的不带
        assertEquals(listOf("running tests", "almost \ndone", "final answer"), digest.textSegments)
        assertEquals(5, digest.totalTextSegments)
        assertEquals("running tests\n\nalmost \ndone\n\nfinal answer", digest.text)
        // 工具调用只数本轮的
        assertEquals(4, digest.toolCallCount)
        assertTrue(digest.changedFiles.isEmpty())

        // 不足三段时有几段取几段；没有正文时为空
        val short = buildSubConversationTurnDigest(
            listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task"))),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(shellTool("c1"), UIMessagePart.Text("only one"))),
            )
        )
        assertEquals(listOf("only one"), short.textSegments)
        assertEquals(1, short.totalTextSegments)

        val noText = buildSubConversationTurnDigest(
            listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task"))),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(shellTool("c1"))),
            )
        )
        assertNull(noText.text)
        assertEquals(0, noText.totalTextSegments)
        assertEquals(1, noText.toolCallCount)

        // 子代理还没回复：本轮什么都没有，不会把上一轮的内容算进来
        val notStarted = buildSubConversationTurnDigest(
            previousTurn + UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("follow up")))
        )
        assertNull(notStarted.text)
        assertEquals(0, notStarted.toolCallCount)
        assertTrue(notStarted.changedFiles.isEmpty())
    }

    @Test
    fun `buildSubConversationTurnDigest lists files written or edited through the file tools once each`() {
        val digest = buildSubConversationTurnDigest(
            listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task"))),
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        fileTool(
                            "c1", "workspace_write_file", "/workspace/a.kt",
                            """{"path":"/workspace/a.kt","name":"a.kt","isDirectory":false,"sizeBytes":3,"updatedAt":1}""",
                        ),
                        fileTool(
                            "c2", "workspace_edit_file", "/workspace/b.kt",
                            """{"path":"/workspace/b.kt","replacements":1,"sizeBytes":9,"updatedAt":2}""",
                        ),
                        // 同一个文件再改一次：只列一次
                        fileTool(
                            "c3", "workspace_edit_file", "/workspace/a.kt",
                            """{"path":"/workspace/a.kt","replacements":2,"sizeBytes":5,"updatedAt":3}""",
                        ),
                        // 报错的调用没有改到文件
                        fileTool("c4", "workspace_edit_file", "/workspace/c.kt", """{"error":"old_text not found"}"""),
                        // 还没执行（等审批）的调用
                        UIMessagePart.Tool(
                            toolCallId = "c5",
                            toolName = "workspace_write_file",
                            input = """{"path":"/workspace/d.kt","text":"x"}""",
                        ),
                        // 读文件、命令行不算
                        fileTool("c6", "workspace_read_file", "/workspace/e.kt", """{"path":"/workspace/e.kt","text":"x"}"""),
                        shellTool("c7"),
                        UIMessagePart.Text("done"),
                    ),
                ),
            )
        )
        assertEquals(listOf("/workspace/a.kt", "/workspace/b.kt"), digest.changedFiles)
        assertEquals(7, digest.toolCallCount)
    }

    private fun report(
        status: String = "completed",
        allowInspect: Boolean = true,
        changedFiles: List<String> = emptyList(),
        pending: List<SubConversationPendingToolInfo> = emptyList(),
        total: Int = 1,
        included: Int = 1,
        reply: String = "final answer",
        notes: List<SubConversationNote> = emptyList(),
        lastToolCall: SubConversationStep? = null,
        allowToolDetails: Boolean = allowInspect,
    ) = CompletedSubAgentReport(
        childId = Uuid.random(),
        logicalId = "sub_2",
        title = "Fix login",
        assistantName = "Coder",
        modelName = "some-model",
        status = status,
        reply = reply,
        notes = notes,
        lastToolCall = lastToolCall,
        allowToolDetails = allowToolDetails,
        totalTextSegments = total,
        includedTextSegments = included,
        toolCallCount = 48,
        changedFiles = changedFiles,
        pendingApprovalTools = pending,
        allowInspect = allowInspect,
    )

    @Test
    fun `formatSubAgentNotification reports a tool call total instead of listing every call`() {
        val text = formatSubAgentNotification(
            listOf(report(changedFiles = listOf("/workspace/a.kt", "/workspace/b.kt"), total = 8, included = 3))
        )
        assertEquals(
            """
            $SUB_AGENT_NOTIFICATION_HEADER
            The following background sub-agent task(s) spawned by this conversation have finished execution:

            ### Sub-Agent `sub_2`: Fix login (Assistant: Coder, Model: some-model)
            - Status: completed · 48 tool calls
            - Output / Message (last 3 of 8 text segments from this turn):
            final answer

            - Files written/edited via file tools (2):
              - `/workspace/a.kt`
              - `/workspace/b.kt`
            """.trimIndent(),
            text,
        )
        assertFalse(text.contains("Tool Steps"))
        assertFalse(text.contains("workspace_shell"))

        // 没有省略、没有改文件时不出现对应内容
        val plain = formatSubAgentNotification(listOf(report()))
        assertTrue(plain.contains("- Output / Message:\nfinal answer"))
        assertFalse(plain.contains("Files written"))
    }

    @Test
    fun `formatSubAgentNotification keeps what the notification banner and the main agent rely on`() {
        // 界面靠开头的固定标题、"### Sub-Agent `编号`" 与 "- Status: 状态" 识别
        val waiting = formatSubAgentNotification(
            listOf(
                report(
                    status = "waiting_approval",
                    pending = listOf(
                        SubConversationPendingToolInfo(
                            toolCallId = "call_9",
                            toolName = "workspace_shell",
                            input = """{"command":"rm -rf build"}""",
                            allowUserApproval = true,
                            allowAgentApproval = true,
                        )
                    ),
                )
            )
        )
        assertTrue(waiting.startsWith(SUB_AGENT_INTERRUPT_NOTIFICATION_HEADER))
        assertTrue(waiting.contains("### Sub-Agent `sub_2`"))
        assertTrue(waiting.contains("- Status: waiting_approval"))
        // 待审批工具仍然完整列出，主代理审批要用
        assertTrue(waiting.contains("tool_call_id: `call_9` | tool: `workspace_shell`"))
        assertTrue(waiting.contains("conversation_approve"))

        // 没有「查看状态」权限：不带模型名、工具调用数与文件
        val restricted = formatSubAgentNotification(
            listOf(report(allowInspect = false, changedFiles = listOf("/workspace/a.kt")))
        )
        assertTrue(restricted.contains("### Sub-Agent `sub_2`: Fix login (Assistant: Coder)"))
        assertTrue(restricted.contains("- Status: completed\n"))
        assertFalse(restricted.contains("tool call"))
        assertFalse(restricted.contains("/workspace/a.kt"))

        // 文件很多时只列前面一部分，其余给出数量
        val many = formatSubAgentNotification(
            listOf(report(changedFiles = (1..SUB_AGENT_DIGEST_MAX_FILES + 5).map { "/workspace/f$it.kt" }))
        )
        assertTrue(many.contains("- Files written/edited via file tools (${SUB_AGENT_DIGEST_MAX_FILES + 5}):"))
        assertTrue(many.contains("`/workspace/f$SUB_AGENT_DIGEST_MAX_FILES.kt`"))
        assertFalse(many.contains("`/workspace/f${SUB_AGENT_DIGEST_MAX_FILES + 1}.kt`"))
        assertTrue(many.contains("... and 5 more"))
    }

    private fun reportTool(id: String, message: String, output: String = """{"recorded":true}""") = UIMessagePart.Tool(
        toolCallId = id,
        toolName = SUB_AGENT_REPORT_TOOL_NAME,
        input = buildJsonObject { put("message", message) }.toString(),
        output = listOf(UIMessagePart.Text(output)),
    )

    @Test
    fun `conversation_report tool records a note and rejects an empty one`() = runBlocking {
        val tool = createSubAgentReportTool()
        assertEquals(SUB_AGENT_REPORT_TOOL_NAME, tool.name)
        // 名字以 conversation_ 开头：入参里的密钥代名词不会被展开成真值写进对话
        assertTrue(tool.name.startsWith("conversation_"))
        assertFalse(tool.needsApproval(buildJsonObject { put("message", "x") }))

        val out = tool.execute(buildJsonObject { put("message", "the API doc is wrong") })
        assertEquals("""{"recorded":true}""", (out.single() as UIMessagePart.Text).text)

        val failure = runCatching { tool.execute(buildJsonObject { put("message", "  ") }) }
        assertTrue(failure.isFailure)
    }

    @Test
    fun `buildSubConversationTurnDigest collects the notes left for the main agent in full`() {
        val longNote = "line one\n" + "x".repeat(20_000)
        val messages = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("old task"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(reportTool("old", "note from the previous turn"), UIMessagePart.Text("old answer")),
            ),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("new task"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Text("looking"),
                    shellTool("c1"),
                    reportTool("n1", "the API doc is wrong, followed the real behaviour"),
                    shellTool("c2"),
                    // 没记上的不算：内容为空被工具拒绝、还没执行
                    reportTool("n2", "  ", output = """{"error":"message is required"}"""),
                    UIMessagePart.Tool(
                        toolCallId = "n3",
                        toolName = SUB_AGENT_REPORT_TOOL_NAME,
                        input = """{"message":"not executed yet"}""",
                    ),
                    reportTool("n4", longNote),
                    UIMessagePart.Text("done"),
                ),
            ),
        )

        val digest = buildSubConversationTurnDigest(messages)
        // 只有本轮的；步骤编号与 conversation_read 一致；内容原样、不截断
        assertEquals(
            listOf(
                SubConversationNote(step = 7, text = "the API doc is wrong, followed the real behaviour"),
                SubConversationNote(step = 11, text = longNote),
            ),
            digest.notes,
        )
        val steps = buildSubConversationSteps(messages)
        assertEquals(SUB_AGENT_REPORT_TOOL_NAME, steps.first { it.step == 7 }.toolName)
        assertEquals(digest.notes, currentTurnSubConversationNotes(messages))

        // 留言不算进工具调用总数，也不会被当成「最后一次工具调用」
        assertEquals(2, digest.toolCallCount)
        assertEquals("c2", digest.lastToolCall?.toolCallId)
        assertEquals(listOf("looking", "done"), digest.textSegments)
    }

    @Test
    fun `buildSubConversationTurnDigest keeps the last tool call with its full input and output`() {
        val bigOutput = "y".repeat(50_000)
        val digest = buildSubConversationTurnDigest(
            listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task"))),
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        shellTool("c1"),
                        UIMessagePart.Reasoning(reasoning = "thinking"),
                        UIMessagePart.Tool(
                            toolCallId = "c2",
                            toolName = "workspace_shell",
                            input = """{"command":"cat big.log"}""",
                            output = listOf(UIMessagePart.Text(bigOutput)),
                        ),
                    ),
                ),
            )
        )
        assertNull(digest.text)
        val last = digest.lastToolCall!!
        assertEquals(3, last.step)
        assertEquals("""{"command":"cat big.log"}""", last.toolInput)
        assertEquals(bigOutput, last.toolOutput)
        assertNull(last.reasoning)

        // 本轮没有工具调用时为空
        val textOnly = buildSubConversationTurnDigest(
            listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("task"))),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("answer"))),
            )
        )
        assertNull(textOnly.lastToolCall)
        assertTrue(textOnly.notes.isEmpty())
    }

    private fun lastToolStep(output: String? = """{"exitCode":1,"stdout":"","stderr":"boom"}""") = SubConversationStep(
        step = 12,
        messagePosition = 1,
        role = "ASSISTANT",
        type = "tool",
        toolCallId = "c9",
        toolName = "workspace_shell",
        toolInput = """{"command":"./gradlew test"}""",
        toolOutput = output,
        isExecuted = output != null,
    )

    @Test
    fun `formatSubAgentNotification adds the notes after the reply`() {
        val notes = listOf(
            SubConversationNote(step = 5, text = "the API doc is wrong"),
            SubConversationNote(step = 9, text = "two lines\nsecond line"),
        )
        val text = formatSubAgentNotification(listOf(report(notes = notes, changedFiles = listOf("/workspace/a.kt"))))
        assertTrue(
            text.contains(
                """
                - Output / Message:
                final answer

                - Important notes marked during this turn (2):
                [step 5] the API doc is wrong
                [step 9] two lines
                second line

                - Files written/edited via file tools (1):
                """.trimIndent()
            )
        )
        // 有正文时不带最后一次工具调用
        assertFalse(formatSubAgentNotification(listOf(report(lastToolCall = lastToolStep()))).contains("Last tool call"))

        // 留言是子代理主动写给主代理的：没有「查看状态」权限时也照常带上
        val restricted = formatSubAgentNotification(listOf(report(allowInspect = false, notes = notes)))
        assertTrue(restricted.contains("[step 5] the API doc is wrong"))
    }

    @Test
    fun `formatSubAgentNotification falls back to the last tool call when the turn has no text`() {
        val text = formatSubAgentNotification(
            listOf(report(reply = "(无文本回复)", total = 0, included = 0, lastToolCall = lastToolStep()))
        )
        assertTrue(
            text.contains(
                """
                - Output / Message:
                (无文本回复)

                - Last tool call (the sub-agent wrote no text this turn; step 12): `workspace_shell`
                Input:
                ```
                {"command":"./gradlew test"}
                ```
                Output:
                ```
                {"exitCode":1,"stdout":"","stderr":"boom"}
                ```
                """.trimIndent()
            )
        )

        // 入参与返回都不截断；内容里带代码块时围栏自动加长，不会提前闭合
        val big = "z".repeat(40_000) + "\n```kotlin\nval a = 1\n```"
        val full = formatSubAgentNotification(
            listOf(report(reply = "(无文本回复)", total = 0, included = 0, lastToolCall = lastToolStep(output = big)))
        )
        assertTrue(full.contains("Output:\n````\n$big\n````"))

        // 被打断、还没有返回的调用
        val unfinished = formatSubAgentNotification(
            listOf(
                report(
                    status = "interrupted_by_user",
                    reply = "⚠️ 子代理运行已被人类用户手动中断停止。",
                    total = 0,
                    included = 0,
                    lastToolCall = lastToolStep(output = null),
                )
            )
        )
        assertTrue(unfinished.contains("Output: (none, the call did not finish)"))

        // 等主代理审批时待审批的调用已经列出，不重复；没有免审批的「查看状态」权限时不带工具细节
        val waiting = formatSubAgentNotification(
            listOf(report(status = "waiting_approval", total = 0, included = 0, lastToolCall = lastToolStep()))
        )
        assertFalse(waiting.contains("Last tool call"))
        val noDetails = formatSubAgentNotification(
            listOf(report(total = 0, included = 0, lastToolCall = lastToolStep(), allowToolDetails = false))
        )
        assertFalse(noDetails.contains("Last tool call"))
        assertFalse(noDetails.contains("gradlew"))
    }

    @Test
    fun `step counting and sliced step reads match full step build across edge cases`() {
        val dialogue = listOf(
            UIMessage.user("   "),
            UIMessage(
                role = MessageRole.USER,
                parts = listOf(UIMessagePart.Image("file:///tmp/a.png")),
            ),
            UIMessage.user("first task"),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Reasoning("plan 1"),
                    UIMessagePart.Text("   "),
                    UIMessagePart.Tool(
                        toolCallId = "tc-1",
                        toolName = "workspace_shell",
                        input = "{\"command\":\"pwd\"}",
                        output = listOf(UIMessagePart.Text("/workspace")),
                    ),
                    UIMessagePart.Reasoning("plan 2"),
                    UIMessagePart.Text("done part 1"),
                    UIMessagePart.Text("done part 2"),
                    UIMessagePart.Reasoning("trailing thought"),
                ),
                usage = TokenUsage(promptTokens = 10, completionTokens = 20, totalTokens = 30),
            ),
            UIMessage.user("second task"),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Tool(
                        toolCallId = "tc-2",
                        toolName = "workspace_read_file",
                        input = "{\"path\":\"/workspace/a\"}",
                        output = listOf(UIMessagePart.Text("alpha")),
                    ),
                    UIMessagePart.Text("final summary"),
                ),
            ),
        )

        dialogue.forEach { msg ->
            assertEquals(
                buildSubConversationSteps(listOf(msg)).size,
                countSubConversationStepsInMessage(msg),
            )
        }

        val fullSteps = buildSubConversationSteps(dialogue)
        val tailSlice = me.rerere.rikkahub.service.sliceSubConversationSteps(
            dialogue = dialogue,
            offset = null,
            limit = 3,
            include = setOf("reasoning", "attachments", "usage"),
        )
        assertEquals(fullSteps.size, tailSlice.totalSteps)
        assertEquals(fullSteps.takeLast(3), tailSlice.steps)

        val assistantOnlySlice = me.rerere.rikkahub.service.sliceSubConversationSteps(
            dialogue = dialogue,
            offset = 2,
            limit = 2,
            roles = setOf(MessageRole.ASSISTANT),
            include = setOf("reasoning", "usage"),
        )
        val manualFiltered = fullSteps.filter { it.role == MessageRole.ASSISTANT.name }
        val expectedStart = manualFiltered.indexOfFirst { it.step >= 2 }
        assertEquals(
            manualFiltered.subList(expectedStart, expectedStart + 2).map { it.copy(attachments = emptyList()) },
            assistantOnlySlice.steps,
        )

        // Verify SubConversationJsonView cache reuse & invalidation
        val conv1 = Conversation(
            assistantId = kotlin.uuid.Uuid.random(),
            title = "Sub",
            messageNodes = dialogue.map { MessageNode.of(it) },
        )
        val json1 = buildSubConversationStorageJson("sub_1", conv1, "completed")
        val json2 = buildSubConversationStorageJson("sub_1", conv1, "completed")
        assertTrue(json1 === json2)

        val page1 = readVirtualJsonFile(json1, startLine = 1, lineCount = 10)
        val page2 = readVirtualJsonFile(json2, startLine = 11, lineCount = 10)
        assertEquals(page1["total_lines"], page2["total_lines"])

        val conv2 = conv1.updateCurrentMessages(dialogue + UIMessage.user("third"))
        val json3 = buildSubConversationStorageJson("sub_1", conv2, "running")
        assertFalse(json1 === json3)
    }
}
