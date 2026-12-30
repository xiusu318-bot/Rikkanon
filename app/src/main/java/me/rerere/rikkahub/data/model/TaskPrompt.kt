package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_COMPRESS_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_OCR_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_SUGGESTION_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TITLE_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TRANSLATION_PROMPT
import me.rerere.rikkahub.data.ai.transformers.createRawJsonMessage
import kotlin.uuid.Uuid

/** 任务提示词预设里「任务内容」标记块的固定 identifier。
 *
 * 这个块不能删、不能改名，但可以上下移动——**它的位置就是任务内容插入的位置**
 * （和高级提示词预设里「📌 Chat History」决定历史放在哪是一回事）。
 */
const val TASK_CONTENT_IDENTIFIER = "taskContent"

/**
 * 任务提示词预设：名字 + 描述 + 若干块。
 *
 * 块直接复用 [PromptBlock]，只用到 `name / enabled / role / blankRole / jsonMode / rawJson / content / identifier`；
 * 其余字段（position / depth / reasoning / markerType …）任务预设不暴露也不读取。
 */
@Serializable
data class TaskPromptPreset(
    val id: Uuid = Uuid.random(),
    val name: String = "默认",
    val description: String = "",
    val blocks: List<PromptBlock> = emptyList(),
) {
    /**
     * 补上「任务内容」标记块。
     * 已经用内容占位符内联了内容的预设不动（标记块在那种情况下本来就不生效）。
     */
    fun ensureContentMarker(contentPlaceholder: String?): TaskPromptPreset {
        if (blocks.any { it.identifier == TASK_CONTENT_IDENTIFIER }) return this
        val inlines = contentPlaceholder != null &&
            blocks.any { !it.jsonMode && it.content.contains(contentPlaceholder) }
        if (inlines) return this
        return copy(blocks = blocks + contentMarkerBlock())
    }
}

/** 一种任务的所有预设 + 当前选中哪一条。 */
@Serializable
data class TaskPromptSet(
    val task: String,
    val selectedId: Uuid = Uuid.random(),
    val presets: List<TaskPromptPreset> = emptyList(),
) {
    val selected: TaskPromptPreset?
        get() = presets.firstOrNull { it.id == selectedId } ?: presets.firstOrNull()
}

/** 有独立提示词的任务。 */
enum class TaskPromptKind(val id: String, val contentPlaceholder: String?) {
    TITLE("title", "{content}"),
    SUGGESTION("suggestion", "{content}"),
    TRANSLATE("translate", "{source_text}"),
    OCR("ocr", null),
    COMPRESS_LEGACY("compress_legacy", "{content}"),
    COMPRESS_SEGMENT("compress_segment", "{content}"),
    COMPRESS_DOCUMENT("compress_document", null);

    companion object {
        fun fromId(id: String): TaskPromptKind? = entries.firstOrNull { it.id == id }
    }
}

/** 任务内容：要么是一段文本（作为一条 user 消息），要么是一组已经成形的消息（真实历史）。 */
sealed interface TaskContent {
    data class Text(val text: String) : TaskContent
    data class Messages(val messages: List<UIMessage>) : TaskContent
}

fun contentMarkerBlock(name: String = "任务内容"): PromptBlock = PromptBlock(
    identifier = TASK_CONTENT_IDENTIFIER,
    name = name,
    enabled = true,
    role = MessageRole.USER,
)

/**
 * 把预设组装成发给模型的消息。
 *
 * 规则（按块顺序）：
 * - `identifier == taskContent` → 在这里插入任务内容；
 * - 某块正文里写了内容占位符（默认 `{content}`）→ 内容就地替换进那一块，标记块不再插入（避免重复）；
 * - `jsonMode` → 不当文本，按 rawJson 直通并入 API 请求数组；
 * - `blankRole` → 合并进上一条消息的正文；
 * - 其它 → 按 `role` 生成一条消息；
 * - 既没有占位符也没有标记块 → 内容追加在最后。
 * 最前面连续的 SYSTEM 消息会合并成一条。
 */
fun TaskPromptPreset.assemble(
    content: TaskContent,
    contentPlaceholder: String? = "{content}",
    placeholders: Map<String, String> = emptyMap(),
): List<UIMessage> {
    val enabled = blocks.filter { it.enabled }
    val inlinesContent = contentPlaceholder != null &&
        enabled.any { !it.jsonMode && it.content.contains(contentPlaceholder) }
    val out = mutableListOf<UIMessage>()
    var contentInserted = false

    fun expand(text: String): String {
        var result = text
        placeholders.forEach { (key, value) -> result = result.replace("{$key}", value) }
        if (inlinesContent && contentPlaceholder != null) {
            result = result.replace(contentPlaceholder, content.asPlainText())
        }
        return result
    }

    enabled.forEach { block ->
        when {
            block.identifier == TASK_CONTENT_IDENTIFIER -> {
                if (!inlinesContent && !contentInserted) {
                    out += content.toMessages()
                    contentInserted = true
                }
            }

            block.jsonMode -> createRawJsonMessage(block.rawJson)?.let { out += it }

            else -> {
                val text = expand(block.content).trim()
                if (text.isEmpty()) return@forEach
                if (block.blankRole) {
                    if (out.isNotEmpty()) {
                        val last = out.last()
                        out[out.lastIndex] = last.copy(parts = last.parts + UIMessagePart.Text(text))
                    } else {
                        out += roleMessage(MessageRole.SYSTEM, text)
                    }
                } else {
                    out += roleMessage(block.role, text)
                }
            }
        }
    }

    if (!inlinesContent && !contentInserted) out += content.toMessages()
    return mergeLeadingSystemMessages(out)
}

private fun TaskContent.toMessages(): List<UIMessage> = when (this) {
    is TaskContent.Text -> listOf(roleMessage(MessageRole.USER, text))
    is TaskContent.Messages -> messages
}

private fun TaskContent.asPlainText(): String = when (this) {
    is TaskContent.Text -> text
    is TaskContent.Messages -> messages.joinToString("\n\n") { it.toText() }
}

private fun roleMessage(role: MessageRole, content: String): UIMessage = when (role) {
    MessageRole.ASSISTANT -> UIMessage.assistant(content)
    MessageRole.SYSTEM -> UIMessage.system(content)
    else -> UIMessage.user(content)
}.copy(isSynthetic = true)

/** 最前面连续的 SYSTEM 消息合并成一条顶层 SYSTEM（用 "\n\n" 连接）。 */
private fun mergeLeadingSystemMessages(messages: List<UIMessage>): List<UIMessage> {
    val leading = messages.takeWhile { it.role == MessageRole.SYSTEM }
    if (leading.size <= 1) return messages
    val merged = UIMessage.system(leading.joinToString("\n\n") { it.toText() }).copy(isSynthetic = true)
    return listOf(merged) + messages.drop(leading.size)
}

// ---------------- 各任务的默认预设 ----------------

/** 段落式压缩的默认指令（比旧压缩多一句：工具轨迹也要保留）。 */
internal val DEFAULT_SEGMENT_INSTRUCTION = """
    You are a conversation compression assistant. Compress the following conversation segment into a concise summary.

    Requirements:
    1. Preserve key facts, decisions, and important context that would be needed to continue the conversation
    2. Also preserve what was actually done: which tools were called, which files were created or changed, and the key results
    3. Keep the summary in the same language as the original conversation
    4. Target approximately {target_tokens} tokens
    5. Output the summary directly without any explanations or meta-commentary
    6. Format the summary as context information that can be used to continue the conversation
    7. Use {locale} language
    8. Start the output with a clear indicator that this is a summary (e.g., "[Summary of previous conversation]" or equivalent in the target language)

    {additional_context}
""".trimIndent()

/** 文档式压缩的默认声明模板（占位符在运行时替换）。 */
internal val DEFAULT_DOCUMENT_DECLARATION = """
    [总结声明] 请把上面这段对话总结为若干份文档，供之后继续工作时使用。

    要求：
    - 用 write_compression_document 工具写文档，每份一个主题（例如：目标与约束 / 已改文件与现状 / 关键决定与理由 / 踩过的坑 / 待办与下一步），主题由你判断。
    - 文档数量：{doc_count_rule}
    - 每份篇幅：{doc_tokens_rule}
    - 工具调用最多 {max_tool_calls} 次。
    - 写完就结束本轮：不要再调用其它工具，也不要输出多余的说明文字。
    - 只写这段对话里真实出现过的内容，不要编造。

    {additional_context}
""".trimIndent()

object TaskPromptDefaults {

    /** 该任务的默认预设；[legacy] 是迁移前那个单字符串提示词（有就原样搬进来，行为不变）。 */
    fun defaultPreset(kind: TaskPromptKind, legacy: String? = null): TaskPromptPreset = when (kind) {
        TaskPromptKind.TITLE -> singleBlockPreset(legacy ?: DEFAULT_TITLE_PROMPT)
        TaskPromptKind.SUGGESTION -> singleBlockPreset(legacy ?: DEFAULT_SUGGESTION_PROMPT)
        TaskPromptKind.TRANSLATE -> singleBlockPreset(legacy ?: DEFAULT_TRANSLATION_PROMPT)
        TaskPromptKind.OCR -> singleBlockPreset(legacy ?: DEFAULT_OCR_PROMPT, MessageRole.SYSTEM)
        TaskPromptKind.COMPRESS_LEGACY -> singleBlockPreset(legacy ?: DEFAULT_COMPRESS_PROMPT)

        TaskPromptKind.COMPRESS_SEGMENT -> TaskPromptPreset(
            name = "默认",
            blocks = listOf(
                PromptBlock(
                    identifier = "instruction",
                    name = "段落摘要指令",
                    role = MessageRole.SYSTEM,
                    content = DEFAULT_SEGMENT_INSTRUCTION,
                ),
                contentMarkerBlock("本段内容"),
            ),
        )

        TaskPromptKind.COMPRESS_DOCUMENT -> TaskPromptPreset(
            name = "默认",
            blocks = listOf(
                contentMarkerBlock("待总结的对话"),
                PromptBlock(
                    identifier = "declaration",
                    name = "总结声明",
                    role = MessageRole.USER,
                    content = DEFAULT_DOCUMENT_DECLARATION,
                ),
            ),
        )
    }

    fun defaultSet(kind: TaskPromptKind, legacy: String? = null): TaskPromptSet {
        // 默认预设也要补一遍「任务内容」标记块：否则第一次规整（任务预设为空、直接建默认预设）和后续规整
        // （已有预设、逐个补标记块）的结果不一致，第一次改设置时会把整份设置重建一遍
        val preset = defaultPreset(kind, legacy).ensureContentMarker(kind.contentPlaceholder)
        return TaskPromptSet(task = kind.id, selectedId = preset.id, presets = listOf(preset))
    }

    /** 迁移前那个单字符串提示词原样作为一条块，行为完全不变。 */
    private fun singleBlockPreset(prompt: String, role: MessageRole = MessageRole.USER) = TaskPromptPreset(
        name = "默认",
        blocks = listOf(
            PromptBlock(
                identifier = "main",
                name = "默认提示词",
                role = role,
                content = prompt,
            )
        ),
    )
}
