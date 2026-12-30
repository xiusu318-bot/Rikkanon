package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ContinueGenerationTest {
    private fun tool(id: String, executed: Boolean = true, pending: Boolean = false) = UIMessagePart.Tool(
        toolCallId = id,
        toolName = "search_web",
        input = """{"query":"weather"}""",
        output = if (executed) listOf(UIMessagePart.Text("""{"weather":"sunny"}""")) else emptyList(),
        approvalState = if (pending) ToolApprovalState.Pending else ToolApprovalState.Auto,
    )

    private fun conversationWith(parts: List<UIMessagePart>, role: MessageRole = MessageRole.ASSISTANT) = Conversation(
        assistantId = Uuid.random(),
        messageNodes = listOf(
            UIMessage.user("搜一下天气").toMessageNode(),
            UIMessage(role = role, parts = parts).toMessageNode(),
        ),
    )

    @Test
    fun `tool tail with real outputs is continuable`() {
        val conv = conversationWith(
            listOf(
                UIMessagePart.Reasoning("need weather"),
                UIMessagePart.Text("先查天气"),
                tool("call-1"),
                tool("call-2"),
            )
        )
        assertTrue(canContinueGenerationFromToolTail(conv))
    }

    @Test
    fun `text appended after tools disables tool tail condition`() {
        val conv = conversationWith(
            listOf(
                tool("call-1"),
                tool("call-2"),
                UIMessagePart.Text("我已经查好了，天气晴朗"),
            )
        )
        assertFalse(canContinueGenerationFromToolTail(conv))
    }

    @Test
    fun `pending approval anywhere in tail message prevents direct continue`() {
        val conv = conversationWith(
            listOf(
                tool("pending-1", executed = false, pending = true),
                tool("done-2", executed = true),
            )
        )
        assertFalse(canContinueGenerationFromToolTail(conv))
    }

    @Test
    fun `unexecuted tail tool is not treated as completed tool tail`() {
        val conv = conversationWith(
            listOf(
                tool("done-1", executed = true),
                tool("unexecuted-2", executed = false),
            )
        )
        assertFalse(canContinueGenerationFromToolTail(conv))
    }

    @Test
    fun `reasoning or text at tail is not a tool tail`() {
        assertFalse(
            canContinueGenerationFromToolTail(
                conversationWith(listOf(tool("done-1"), UIMessagePart.Reasoning("半截思考")))
            )
        )
        assertFalse(
            canContinueGenerationFromToolTail(
                conversationWith(listOf(tool("done-1"), UIMessagePart.Text("半截正文")))
            )
        )
    }

    @Test
    fun `non assistant tail is not continuable from tool button mode`() {
        assertFalse(
            canContinueGenerationFromToolTail(
                conversationWith(listOf(tool("done-1")), role = MessageRole.USER)
            )
        )
    }
}
