package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation

/**
 * 是否满足「直接从工具尾部继续原上下文」的尾部条件。
 *
 * 注意连续工具步骤都合并存储在同一条 UIMessage 里：后续模型已经给出正文答复时，getTools()
 * 仍然非空，因此必须检查最后一个 part 仍是已经产生真实输出的 Tool，同时排除任何待审批工具。
 */
internal fun canContinueGenerationFromToolTail(conversation: Conversation): Boolean {
    val node = conversation.messageNodes.lastOrNull() ?: return false
    val message = node.messages.getOrNull(node.selectIndex) ?: return false
    if (message.role != MessageRole.ASSISTANT) return false

    val lastPart = message.parts.lastOrNull() as? UIMessagePart.Tool ?: return false
    if (!lastPart.isExecuted) return false

    for (part in message.parts) {
        if (part is UIMessagePart.Tool && part.isPending) return false
    }
    return true
}
