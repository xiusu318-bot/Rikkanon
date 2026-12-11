package me.rerere.rikkahub.data.ai

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * 把消息列表转成「任何模型都能读」的 XML：正文、思考、工具调用的入参与结果全部转化。
 *
 * 压缩模型不是当前对话的模型时用它（段落式压缩也用它）；选了「使用对话模型」时不转换，直接顺承对话。
 *
 * **不做任何截断**：压缩输入的体积只由「每段多少条消息」控制；段太大时压缩请求会显式失败，
 * 而不是悄悄把工具调用的入参 / 结果砍掉一截（那样摘要模型看到的是残缺轨迹）。
 */
fun List<UIMessage>.toCompressionXml(): String {
    val messages = this
    return buildString {
        append("<conversation>\n")
        messages.forEach { message ->
            append("  <message role=\"").append(message.role.name.lowercase()).append('"')
            if (message.isContextCheckpoint) append(" checkpoint=\"true\"")
            append(">\n")
            message.parts.forEach { part ->
                when (part) {
                    is UIMessagePart.Text -> appendXmlTag("text", part.text, "    ")

                    is UIMessagePart.Reasoning -> appendXmlTag("reasoning", part.reasoning, "    ")

                    is UIMessagePart.Tool -> {
                        append("    <tool name=\"").append(escapeXml(part.toolName)).append('"')
                        append(" executed=\"").append(part.isExecuted).append("\">\n")
                        appendXmlTag("input", part.input, "      ")
                        if (part.output.isNotEmpty()) {
                            val outputText = part.output.joinToString("\n") { out ->
                                when (out) {
                                    is UIMessagePart.Text -> out.text
                                    is UIMessagePart.Reasoning -> out.reasoning
                                    else -> "[${out::class.simpleName}]"
                                }
                            }
                            appendXmlTag("output", outputText, "      ")
                        }
                        append("    </tool>\n")
                    }

                    else -> append("    <part type=\"").append(part::class.simpleName ?: "unknown").append("\"/>\n")
                }
            }
            append("  </message>\n")
        }
        append("</conversation>")
    }
}

private fun StringBuilder.appendXmlTag(tag: String, content: String, indent: String) {
    append(indent).append('<').append(tag).append('>')
    append(escapeXml(content))
    append("</").append(tag).append(">\n")
}

private fun escapeXml(value: String): String = buildString(value.length) {
    value.forEach { c ->
        when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            else -> append(c)
        }
    }
}
