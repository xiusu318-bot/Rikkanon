package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.replaceText

/** ATX 标题：`#` 开头（最多 3 个前导空格），`#` 后必须有空白；结尾的 ` ##` 闭合序列不计入标题文本。 */
private val ATX_HEADING = Regex("""^ {0,3}(#{1,6})[ \t]+(.*?)(?:[ \t]+#+)?[ \t]*$""")

/** 代码围栏：``` 或 ~~~（至少 3 个），后面可以跟语言标记。 */
private val CODE_FENCE = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")

/** 跟踪代码围栏的开关状态：围栏里的行不参与标题识别。 */
private class FenceTracker {
    private var marker: Char? = null
    private var length = 0

    /** 当前是否在围栏里面（围栏里的行不是标题）。 */
    val inside: Boolean get() = marker != null

    /** 这一行是围栏的开 / 闭行时返回 true（围栏里的内容行返回 false）。 */
    fun consume(line: String): Boolean {
        val match = CODE_FENCE.matchEntire(line) ?: return false
        val fence = match.groupValues[1]
        val current = marker
        if (current == null) {
            marker = fence[0]
            length = fence.length
        } else if (fence[0] == current && fence.length >= length && match.groupValues[2].isBlank()) {
            marker = null
        }
        return true
    }
}

/** 全文出现的最浅标题层级；一个标题都没有时返回 null。 */
private fun shallowestHeadingLevel(lines: List<String>): Int? {
    var level: Int? = null
    val fence = FenceTracker()
    lines.forEach { line ->
        if (fence.consume(line) || fence.inside) return@forEach
        val heading = ATX_HEADING.matchEntire(line) ?: return@forEach
        if (heading.groupValues[2].isBlank()) return@forEach
        val depth = heading.groupValues[1].length
        val current = level
        if (current == null || depth < current) level = depth
    }
    return level
}

/**
 * 把一份摘要按 Markdown 标题拆成若干段，每段就是原文里的一节，一字不改。
 *
 * - 以全文出现的最浅标题层级为边界，这一级的每个标题开始新的一段；更深的标题留在段内。
 * - 代码围栏里的 `#` 行不是标题。
 * - 第一个标题之前的正文自成一段；一个标题都没有就整段当一段。
 *
 * 摘要只是一条消息：拆不出来、拆歪了都无所谓，下一轮再拆一次，拆不出来就当一份大文档。
 */
internal fun parseSummaryDocuments(text: String): List<String> {
    val lines = text.lines()
    val splitLevel = shallowestHeadingLevel(lines)
    if (splitLevel == null) {
        val whole = text.trim()
        return if (whole.isEmpty()) emptyList() else listOf(whole)
    }

    val sections = mutableListOf<String>()
    val current = StringBuilder()
    val fence = FenceTracker()

    fun flush() {
        val section = current.toString().trim()
        current.setLength(0)
        if (section.isNotEmpty()) sections += section
    }

    lines.forEach { line ->
        if (fence.consume(line)) {
            current.append(line).append('\n')
            return@forEach
        }
        val heading = if (fence.inside) null else ATX_HEADING.matchEntire(line)
        if (heading != null &&
            heading.groupValues[1].length == splitLevel &&
            heading.groupValues[2].isNotBlank()
        ) {
            flush()
        }
        current.append(line).append('\n')
    }
    flush()
    return sections
}

/**
 * 文档式压缩的「写文档」工具 + 已写文档的收集器。
 *
 * - 数量（最少 / 最多）只是强建议：超了也保存，但工具返回会告诉模型；没写够会催它继续写。
 *   超过最多后只再允许一次工具调用，之后就不再接受。
 * - 字数（token 上下限）是硬约束：超出范围直接报错、不写入，让模型重写这一份。
 * - 工具调用次数有上限，超过就用已经保存的文档。
 * - 传了 [existing]（上一份摘要拆出来的各段）时进入编辑模式：多给「编辑 / 删除」工具，
 *   没被改动的段落原样保留，数量 / 字数约束由调用方留空（0），落盘就是各段文本按空行拼接。
 */
internal class CompressionDocCollector(
    private val minCount: Int,
    private val maxCount: Int,
    private val minTokens: Int,
    private val maxTokens: Int,
    val maxToolCalls: Int,
    existing: List<String> = emptyList(),
) {
    /** 一段文本。[title] 只在非编辑模式落盘时用（编辑模式下标题就在 [text] 里）。 */
    private class Entry(val id: String, var text: String, val title: String = "")

    // 同一轮里的多个工具调用是并发执行的，收集器的状态必须上锁
    private val mutex = Mutex()
    private val entries = mutableListOf<Entry>()
    private var nextId = 1
    private var toolCalls = 0
    private var changes = 0
    private var overLimitNotified = false
    private var hardStop = false

    /** 上一份摘要有可改的段落：多给编辑 / 删除工具，落盘按 Markdown 标题拼接。 */
    val editMode: Boolean = existing.isNotEmpty()

    val documentCount: Int get() = entries.size

    val toolCallCount: Int get() = toolCalls

    /** 成功写入 / 编辑 / 删除的次数；0 表示模型什么都没改。 */
    val changeCount: Int get() = changes

    init {
        existing.forEach { section -> entries += Entry(newId(), section) }
    }

    fun tools(): List<Tool> = buildList {
        add(writeTool())
        if (editMode) {
            add(editTool())
            add(deleteTool())
        }
    }

    /** 给模型看的现有摘要：每段包一层带编号的标签，编号只在这一轮里有效，不落盘。 */
    fun renderForModel(): String = buildString {
        append("<existing_summary>\n")
        entries.forEach { entry ->
            append("<doc id=\"").append(entry.id).append("\">\n")
            append(entry.text).append('\n')
            append("</doc>\n")
        }
        append("</existing_summary>")
    }

    fun render(): String = if (editMode) {
        entries.map { it.text }.filter { it.isNotBlank() }.joinToString("\n\n")
    } else {
        entries.mapIndexed { index, entry ->
            "[压缩文档 ${index + 1}/${entries.size}] ${entry.title}\n${entry.text}"
        }.joinToString("\n\n")
    }

    private fun newId(): String = "D${nextId++}"

    private fun findEntry(id: String): Entry? = entries.find { it.id.equals(id, ignoreCase = true) }

    private fun existingIds(): String = entries.joinToString("、") { it.id }

    private fun writeTool(): Tool = Tool(
        name = "write_compression_document",
        description = if (editMode) {
            "Create a NEW summary document, only for a topic the existing summary doesn't cover. " +
                "To change an existing document use edit_compression_document instead."
        } else {
            "Write one summary document. Call it once per document; " +
                "the content must stay within the token range given in the summary declaration."
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("name", buildJsonObject {
                        put("type", "string")
                        put("description", "Short topic name of this document, e.g. '目标与约束'.")
                    })
                    put("content", buildJsonObject {
                        put("type", "string")
                        put("description", "The document body.")
                    })
                },
                required = listOf("name", "content"),
            )
        },
        needsApproval = { false },
        execute = { args ->
            mutex.withLock {
                val obj = runCatching { args.jsonObject }.getOrNull()
                val name = obj?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val content = obj?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
                toolCalls++
                if (hardStop) error("已到文档数量上限，不能再写文档，请直接结束本轮。")
                if (toolCalls > maxToolCalls) error("已达到压缩工具调用次数上限（$maxToolCalls），不能再写文档。")
                if (name.isBlank()) error("name 不能为空。")
                if (content.isBlank()) error("content 不能为空。")
                val tokens = estimateTokens(content)
                if (minTokens > 0 && tokens < minTokens) {
                    error("这份文档只有约 $tokens token，少于下限 $minTokens token，请补充后重写这一份。")
                }
                if (maxTokens > 0 && tokens > maxTokens) {
                    error("这份文档约 $tokens token，超过上限 $maxTokens token，请精简后重写这一份。")
                }
                entries += Entry(newId(), if (editMode) "# $name\n$content" else content, title = name)
                changes++
                val count = entries.size
                val message = when {
                    maxCount > 0 && count > maxCount && !overLimitNotified -> {
                        overLimitNotified = true
                        "已保存第 $count 份。最多只允许 $maxCount 份，你只能再写一次，请把剩下的内容合并进来。"
                    }

                    maxCount > 0 && count > maxCount -> {
                        hardStop = true
                        "已保存第 $count 份。已达上限，不能再写文档，请直接结束本轮。"
                    }

                    minCount > 0 && count < minCount -> "已保存第 $count 份。还没写够（至少 $minCount 份），请继续写。"
                    else -> "已保存第 $count 份。"
                }
                listOf(
                    UIMessagePart.Text(
                        buildJsonObject {
                            put("saved", count)
                            put("tokens", tokens)
                            put("message", message)
                        }.toString()
                    )
                )
            }
        },
    )

    private fun editTool(): Tool = Tool(
        name = "edit_compression_document",
        description = "Edit one document of the existing summary in place. " +
            "The existing summary is the first message of this conversation, wrapped in <existing_summary> tags; " +
            "each <doc id=\"Dn\"> is one document. " +
            "Anything you don't touch is kept verbatim, so never rewrite a whole document just to change a line: " +
            "replace only the outdated text, or omit old_text to append new facts to the end. " +
            "old_text must be copied exactly from the document's current content; " +
            "the tool result always shows the updated document.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("id", buildJsonObject {
                        put("type", "string")
                        put("description", "Document id from the existing summary, e.g. 'D2'.")
                    })
                    put("old_text", buildJsonObject {
                        put("type", "string")
                        put("description", "Exact text to replace. Omit to append new_text to the end of the document.")
                    })
                    put("new_text", buildJsonObject {
                        put("type", "string")
                        put(
                            "description",
                            "Replacement text, or the text to append when old_text is omitted. " +
                                "Use an empty string to delete old_text.",
                        )
                    })
                    put("replace_all", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Whether to replace every occurrence. Defaults to false.")
                    })
                },
                required = listOf("id", "new_text"),
            )
        },
        needsApproval = { false },
        execute = { args ->
            mutex.withLock {
                val obj = runCatching { args.jsonObject }.getOrNull()
                val id = obj?.get("id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val oldText = obj?.get("old_text")?.jsonPrimitive?.contentOrNull
                val newText = obj?.get("new_text")?.jsonPrimitive?.contentOrNull.orEmpty()
                val replaceAll = obj?.get("replace_all")?.jsonPrimitive?.booleanOrNull == true
                toolCalls++
                if (toolCalls > maxToolCalls) error("已达到压缩工具调用次数上限（$maxToolCalls），不能再编辑文档。")
                val entry = findEntry(id) ?: error("没有文档 $id，现有文档：${existingIds()}。")
                val before = entry.text
                val appending = oldText.isNullOrBlank()
                var replacements = 0
                var strategy: String? = null
                val updated = if (appending) {
                    val appended = newText.trim()
                    if (appended.isEmpty()) error("new_text 不能为空。")
                    if (before.isBlank()) appended else before.trimEnd() + "\n" + appended
                } else {
                    val result = try {
                        replaceText(before, oldText, newText, replaceAll)
                    } catch (e: IllegalArgumentException) {
                        error("${e.message}\n文档 ${entry.id} 当前内容（请从这里逐字复制 old_text）：\n$before")
                    }
                    replacements = result.replacements
                    strategy = result.strategy
                    result.updated
                }
                entry.text = updated
                changes++
                listOf(
                    UIMessagePart.Text(
                        buildJsonObject {
                            put("id", entry.id)
                            put("mode", if (appending) "append" else "replace")
                            put("replacements", replacements)
                            strategy?.let { put("matchStrategy", it) }
                            put("tokens", estimateTokens(updated))
                            put("document", updated)
                        }.toString()
                    )
                )
            }
        },
    )

    private fun deleteTool(): Tool = Tool(
        name = "delete_compression_document",
        description = "Delete one document from the existing summary when it is no longer needed, " +
            "e.g. after merging its content into another document.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("id", buildJsonObject {
                        put("type", "string")
                        put("description", "Document id from the existing summary, e.g. 'D2'.")
                    })
                },
                required = listOf("id"),
            )
        },
        needsApproval = { false },
        execute = { args ->
            mutex.withLock {
                val obj = runCatching { args.jsonObject }.getOrNull()
                val id = obj?.get("id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                toolCalls++
                if (toolCalls > maxToolCalls) error("已达到压缩工具调用次数上限（$maxToolCalls），不能再删除文档。")
                val entry = findEntry(id) ?: error("没有文档 $id，现有文档：${existingIds()}。")
                entries.remove(entry)
                changes++
                listOf(
                    UIMessagePart.Text(
                        buildJsonObject {
                            put("deleted", entry.id)
                            put("remaining", entries.size)
                        }.toString()
                    )
                )
            }
        },
    )
}
