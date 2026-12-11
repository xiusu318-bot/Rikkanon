package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.SubConversationPendingToolInfo
import me.rerere.rikkahub.utils.JsonInstantPretty

internal const val JSON_VIEW_DEFAULT_LINES = 150
internal const val JSON_VIEW_MAX_LINES = 400
// 超过这个长度的行折成多个带行号的行，保证任何内容都能靠翻页读到（不截断）
internal const val JSON_VIEW_WRAP_CHARS = 500
internal const val JSON_VIEW_DEFAULT_CONTEXT_LINES = 2
internal const val JSON_VIEW_MAX_CONTEXT_LINES = 10
internal const val JSON_VIEW_DEFAULT_MAX_MATCHES = 20
internal const val JSON_VIEW_MAX_MATCHES = 50
private const val BASE64_FOLD_THRESHOLD = 256
private const val JSON_VIEW_CACHE_SLOTS = 4

private class CachedStorageJsonEntry(
    val logicalId: String,
    val messageNodesRef: List<*>,
    val title: String,
    val workspaceCwd: String?,
    val status: String,
    val processingStatus: String?,
    val assistantName: String?,
    val modelName: String?,
    val pendingApprovalTools: List<SubConversationPendingToolInfo>,
    val json: JsonObject,
)

private val storageJsonCache = ArrayDeque<CachedStorageJsonEntry>(JSON_VIEW_CACHE_SLOTS)

/**
 * 将子代理对话区的底层存储构建为干净的虚拟 JSON 对象：
 * - 仅包含对话区存储与最小运行态元信息，不包含预设、世界书与工具 Schema 定义列表；
 * - 默认剥离供应商不透明签名/加密缓存（`metadata`）与内联 Base64 二进制，并仅导出当前激活分支，
 *   使 `messages[i].position` 与 `conversation_read` 保持 1:1 严格对齐。
 */
internal fun buildSubConversationStorageJson(
    logicalId: String,
    conversation: Conversation,
    status: String,
    processingStatus: String? = null,
    assistantName: String? = null,
    modelName: String? = null,
    pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
): JsonObject {
    synchronized(storageJsonCache) {
        val hit = storageJsonCache.firstOrNull { entry ->
            entry.messageNodesRef === conversation.messageNodes &&
                entry.logicalId == logicalId &&
                entry.title == conversation.title &&
                entry.workspaceCwd == conversation.workspaceCwd &&
                entry.status == status &&
                entry.processingStatus == processingStatus &&
                entry.assistantName == assistantName &&
                entry.modelName == modelName &&
                entry.pendingApprovalTools == pendingApprovalTools
        }
        if (hit != null) return hit.json
    }

    val activeDialogueNodes = conversation.messageNodes.mapNotNull { node ->
        val msg = node.messages.getOrNull(node.selectIndex) ?: return@mapNotNull null
        if (msg.role == MessageRole.USER || msg.role == MessageRole.ASSISTANT) {
            msg to node.messages.size
        } else {
            null
        }
    }

    val built = buildJsonObject {
        put("conversation_id", logicalId)
        put("title", conversation.title.ifBlank { "Untitled" })
        put("status", status)
        if (!processingStatus.isNullOrBlank()) {
            put("processing_status", processingStatus)
        }
        if (!assistantName.isNullOrBlank()) {
            put("assistant_name", assistantName)
        }
        if (!modelName.isNullOrBlank()) {
            put("model", modelName)
        }
        if (!conversation.workspaceCwd.isNullOrBlank()) {
            put("workspace_cwd", conversation.workspaceCwd)
        }
        put("total_messages", activeDialogueNodes.size)
        if (pendingApprovalTools.isNotEmpty()) {
            put("pending_approval_tools", buildJsonArray {
                pendingApprovalTools.forEach { pt ->
                    add(buildJsonObject {
                        put("tool_call_id", pt.toolCallId)
                        put("tool", pt.toolName)
                        put("input", parseJsonOrSanitizedString(pt.input))
                        put("allow_agent_approval", pt.allowAgentApproval)
                        put("allow_user_approval", pt.allowUserApproval)
                    })
                }
            })
        }
        put("messages", buildJsonArray {
            activeDialogueNodes.forEachIndexed { position, (msg, branchCount) ->
                add(serializeMessageForJsonView(position, msg, branchCount))
            }
        })
    }

    synchronized(storageJsonCache) {
        if (storageJsonCache.size >= JSON_VIEW_CACHE_SLOTS) {
            storageJsonCache.removeLast()
        }
        storageJsonCache.addFirst(
            CachedStorageJsonEntry(
                logicalId = logicalId,
                messageNodesRef = conversation.messageNodes,
                title = conversation.title,
                workspaceCwd = conversation.workspaceCwd,
                status = status,
                processingStatus = processingStatus,
                assistantName = assistantName,
                modelName = modelName,
                pendingApprovalTools = pendingApprovalTools,
                json = built,
            )
        )
    }
    return built
}

private fun serializeMessageForJsonView(
    position: Int,
    msg: UIMessage,
    branchCount: Int,
): JsonObject = buildJsonObject {
    put("position", position)
    put("role", msg.role.name)
    put("created_at", msg.createdAt.toString())
    msg.finishedAt?.let { put("finished_at", it.toString()) }
    if (branchCount > 1) {
        put("branch_count", branchCount)
    }
    if (msg.isContextCheckpoint) {
        put("is_context_checkpoint", true)
    }
    msg.usage?.let { u ->
        put("usage", buildJsonObject {
            put("prompt_tokens", u.promptTokens)
            put("completion_tokens", u.completionTokens)
            put("cached_tokens", u.cachedTokens)
            put("total_tokens", u.totalTokens)
        })
    }
    if (msg.annotations.isNotEmpty()) {
        put("annotations", buildJsonArray {
            msg.annotations.forEach { ann ->
                when (ann) {
                    is UIMessageAnnotation.UrlCitation -> add(buildJsonObject {
                        put("type", "url_citation")
                        put("title", ann.title)
                        put("url", ann.url)
                    })
                }
            }
        })
    }
    put("parts", buildJsonArray {
        msg.parts.forEach { part ->
            add(serializePartForJsonView(part))
        }
    })
}

@Suppress("DEPRECATION")
private fun serializePartForJsonView(part: UIMessagePart): JsonObject = when (part) {
    is UIMessagePart.Text -> buildJsonObject {
        put("type", "text")
        put("text", sanitizeBlobString(part.text))
    }

    is UIMessagePart.Reasoning -> buildJsonObject {
        put("type", "reasoning")
        put("text", part.reasoning)
        put("created_at", part.createdAt.toString())
        part.finishedAt?.let { put("finished_at", it.toString()) }
    }

    is UIMessagePart.Tool -> buildJsonObject {
        put("type", "tool")
        put("tool_call_id", part.toolCallId)
        put("tool_name", part.toolName)
        put("approval_state", formatApprovalState(part.approvalState))
        put("executed", part.isExecuted)
        part.startedAt?.let { put("started_at", it.toString()) }
        part.finishedAt?.let { put("finished_at", it.toString()) }
        put("input", parseJsonOrSanitizedString(part.input))
        if (part.output.isNotEmpty()) {
            put("output", buildJsonArray {
                part.output.forEach { outPart ->
                    add(serializePartForJsonView(outPart))
                }
            })
        }
    }

    is UIMessagePart.ServerTool -> buildJsonObject {
        put("type", "server_tool")
        put("tool_call_id", part.toolCallId)
        put("tool_name", part.toolName)
        put("status", part.status.name.lowercase())
        part.input?.let { put("input", sanitizeJsonElement(it)) }
        part.output?.let { put("output", sanitizeJsonElement(it)) }
    }

    is UIMessagePart.Image -> buildJsonObject {
        put("type", "image")
        put("url", sanitizeBlobString(part.url))
    }

    is UIMessagePart.Video -> buildJsonObject {
        put("type", "video")
        put("url", sanitizeBlobString(part.url))
    }

    is UIMessagePart.Audio -> buildJsonObject {
        put("type", "audio")
        put("url", sanitizeBlobString(part.url))
    }

    is UIMessagePart.Document -> buildJsonObject {
        put("type", "document")
        put("file_name", part.fileName)
        put("mime", part.mime)
        put("url", sanitizeBlobString(part.url))
    }

    is UIMessagePart.ToolCall -> buildJsonObject {
        put("type", "tool_call")
        put("tool_call_id", part.toolCallId)
        put("tool_name", part.toolName)
        put("approval_state", formatApprovalState(part.approvalState))
        put("arguments", parseJsonOrSanitizedString(part.arguments))
    }

    is UIMessagePart.ToolResult -> buildJsonObject {
        put("type", "tool_result")
        put("tool_call_id", part.toolCallId)
        put("tool_name", part.toolName)
        put("arguments", sanitizeJsonElement(part.arguments))
        put("content", sanitizeJsonElement(part.content))
    }

    UIMessagePart.Search -> buildJsonObject {
        put("type", "search")
    }
}

internal fun formatApprovalState(state: ToolApprovalState): String = when (state) {
    ToolApprovalState.Auto -> "auto"
    ToolApprovalState.Pending -> "pending"
    ToolApprovalState.Approved -> "approved"
    is ToolApprovalState.Denied -> if (state.reason.isBlank()) "denied" else "denied: ${state.reason}"
    is ToolApprovalState.Answered -> "answered: ${state.answer}"
}

internal fun parseJsonOrSanitizedString(raw: String): JsonElement {
    val trimmed = raw.trim()
    if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
        (trimmed.startsWith("[") && trimmed.endsWith("]"))
    ) {
        val parsed = runCatching { JsonInstantPretty.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed != null) return sanitizeJsonElement(parsed)
    }
    return JsonPrimitive(sanitizeBlobString(raw))
}

internal fun sanitizeBlobString(value: String): String {
    if (value.length > BASE64_FOLD_THRESHOLD && value.startsWith("data:") && ";base64," in value.take(128)) {
        val prefixEnd = value.indexOf(";base64,") + ";base64,".length
        val header = value.substring(0, prefixEnd)
        val payloadLen = (value.length - prefixEnd).coerceAtLeast(0)
        return "$header<omitted base64 ($payloadLen chars)>"
    }
    return value
}

internal fun sanitizeJsonElement(element: JsonElement): JsonElement = when (element) {
    is JsonPrimitive -> if (element.isString) {
        val cleaned = sanitizeBlobString(element.content)
        if (cleaned === element.content) element else JsonPrimitive(cleaned)
    } else {
        element
    }

    is JsonArray -> JsonArray(element.map { sanitizeJsonElement(it) })
    is JsonObject -> JsonObject(element.mapValues { (_, v) -> sanitizeJsonElement(v) })
    JsonNull -> JsonNull
}

private sealed interface PathSegment {
    data class Key(val name: String) : PathSegment
    data class Index(val index: Int) : PathSegment
}

private fun parseJsonPathSegments(rawPath: String): List<PathSegment> {
    var path = rawPath.trim()
    if (path.startsWith("$")) {
        path = path.removePrefix("$")
    }
    if (path.startsWith(".")) {
        path = path.removePrefix(".")
    }
    if (path.isEmpty()) return emptyList()

    val segments = mutableListOf<PathSegment>()
    var i = 0
    val n = path.length
    while (i < n) {
        when (path[i]) {
            '.' -> i++
            '[' -> {
                val close = path.indexOf(']', i + 1)
                require(close > i + 1) { "Invalid json_path near '${path.substring(i)}': missing ']'" }
                val token = path.substring(i + 1, close).trim()
                val idx = token.toIntOrNull()
                if (idx != null) {
                    segments.add(PathSegment.Index(idx))
                } else if ((token.startsWith("\"") && token.endsWith("\"")) ||
                    (token.startsWith("'") && token.endsWith("'"))
                ) {
                    segments.add(PathSegment.Key(token.substring(1, token.length - 1)))
                } else {
                    throw IllegalArgumentException("Invalid array index '$token' in json_path '$rawPath'")
                }
                i = close + 1
            }

            else -> {
                val start = i
                while (i < n && path[i] != '.' && path[i] != '[') {
                    i++
                }
                val key = path.substring(start, i).trim()
                if (key.isNotEmpty()) {
                    segments.add(PathSegment.Key(key))
                }
            }
        }
    }
    return segments
}

/**
 * 解析轻量 JSON 路径（支持点号与数组正/负下标，如 `messages[-1].parts[1].output`）。
 */
internal fun resolveSubConversationJsonPath(root: JsonElement, rawPath: String?): JsonElement {
    if (rawPath.isNullOrBlank()) return root
    val trimmed = rawPath.trim()
    if (trimmed == "$" || trimmed == ".") return root

    var current = root
    val traversed = StringBuilder("$")
    for (seg in parseJsonPathSegments(trimmed)) {
        when (seg) {
            is PathSegment.Key -> {
                val obj = current as? JsonObject
                    ?: throw IllegalArgumentException("Path '$traversed' is not an object; cannot access key '${seg.name}'")
                current = obj[seg.name]
                    ?: throw IllegalArgumentException(
                        "Key '${seg.name}' not found at '$traversed'. Available keys: ${obj.keys.joinToString(", ")}"
                    )
                traversed.append('.').append(seg.name)
            }

            is PathSegment.Index -> {
                val arr = current as? JsonArray
                    ?: throw IllegalArgumentException("Path '$traversed' is not an array; cannot index [${seg.index}]")
                val resolvedIdx = if (seg.index < 0) arr.size + seg.index else seg.index
                if (resolvedIdx !in arr.indices) {
                    throw IllegalArgumentException(
                        "Index [${seg.index}] out of bounds at '$traversed' (size=${arr.size})"
                    )
                }
                current = arr[resolvedIdx]
                traversed.append('[').append(seg.index).append(']')
            }
        }
    }
    return current
}

/** 虚拟文件的一行。[continuation] 为真表示它是上一行折出来的续行。 */
private class VirtualLine(val text: String, val continuation: Boolean)

private class PreparedVirtualLines(
    val rootRef: JsonElement,
    val normalizedPath: String,
    val valueType: String,
    val physicalLines: List<String>,
    val physicalFirstLineNo: IntArray,
    val lines: List<VirtualLine>,
)

private val virtualLinesCache = ArrayDeque<PreparedVirtualLines>(JSON_VIEW_CACHE_SLOTS)

private fun prepareVirtualLines(root: JsonElement, jsonPath: String?): PreparedVirtualLines {
    val normalizedPath = jsonPath?.trim()?.takeIf { it.isNotEmpty() && it != "$" && it != "." } ?: "$"
    synchronized(virtualLinesCache) {
        val hit = virtualLinesCache.firstOrNull { it.rootRef === root && it.normalizedPath == normalizedPath }
        if (hit != null) return hit
    }

    val target = resolveSubConversationJsonPath(root, jsonPath)
    val isStringTarget = target is JsonPrimitive && target.isString
    val physicalLines = if (isStringTarget) {
        target.content.split('\n')
    } else {
        JsonInstantPretty.encodeToString(JsonElement.serializer(), target).split('\n')
    }
    val physicalFirstLineNo = IntArray(physicalLines.size)
    val lines = ArrayList<VirtualLine>(physicalLines.size)
    physicalLines.forEachIndexed { idx, raw ->
        physicalFirstLineNo[idx] = lines.size + 1
        if (raw.length <= JSON_VIEW_WRAP_CHARS) {
            lines.add(VirtualLine(raw, continuation = false))
        } else {
            var offset = 0
            while (offset < raw.length) {
                val end = minOf(offset + JSON_VIEW_WRAP_CHARS, raw.length)
                lines.add(VirtualLine(raw.substring(offset, end), continuation = offset > 0))
                offset = end
            }
        }
    }
    val prepared = PreparedVirtualLines(
        rootRef = root,
        normalizedPath = normalizedPath,
        valueType = if (isStringTarget) "text" else "json",
        physicalLines = physicalLines,
        physicalFirstLineNo = physicalFirstLineNo,
        lines = lines,
    )
    synchronized(virtualLinesCache) {
        if (virtualLinesCache.size >= JSON_VIEW_CACHE_SLOTS) {
            virtualLinesCache.removeLast()
        }
        virtualLinesCache.addFirst(prepared)
    }
    return prepared
}

private fun formatJsonFileLine(lineNo: Int, line: VirtualLine): String =
    if (line.continuation) "$lineNo+ ${line.text}" else "$lineNo: ${line.text}"

/**
 * 将 JSON 对象视作带行号的虚拟文本文件，支持：
 * - `jsonPath` 切出子树再阅读；指到字符串时按其真实换行展开成文本行（而不是一整行带转义的 JSON 字符串）；
 * - `query` 关键字搜索（返回命中行号与上下文）；
 * - `startLine`（支持负数从末尾倒数）+ `lineCount` 行范围分页阅读。
 *
 * 不做任何截断：超过 [JSON_VIEW_WRAP_CHARS] 的行折成多行并各自编号，一次返回多少完全由 `lineCount` 决定。
 */
internal fun readVirtualJsonFile(
    root: JsonElement,
    jsonPath: String? = null,
    startLine: Int = 1,
    lineCount: Int = JSON_VIEW_DEFAULT_LINES,
    query: String? = null,
    contextLines: Int = JSON_VIEW_DEFAULT_CONTEXT_LINES,
    maxMatches: Int = JSON_VIEW_DEFAULT_MAX_MATCHES,
): JsonObject {
    val prepared = prepareVirtualLines(root, jsonPath)
    val physicalLines = prepared.physicalLines
    val physicalFirstLineNo = prepared.physicalFirstLineNo
    val lines = prepared.lines
    val totalLines = lines.size
    val normalizedPath = prepared.normalizedPath
    val valueType = prepared.valueType

    val trimmedQuery = query?.trim().orEmpty()
    if (trimmedQuery.isNotEmpty()) {
        val ctx = contextLines.coerceIn(0, JSON_VIEW_MAX_CONTEXT_LINES)
        val matchCap = maxMatches.coerceIn(1, JSON_VIEW_MAX_MATCHES)
        // 在原始行上匹配再换算到折行后的行号，关键字跨在折行处也能搜到
        val matchedLineNumbers = sortedSetOf<Int>()
        physicalLines.forEachIndexed { idx, raw ->
            var from = raw.indexOf(trimmedQuery, ignoreCase = true)
            while (from >= 0) {
                matchedLineNumbers.add(physicalFirstLineNo[idx] + from / JSON_VIEW_WRAP_CHARS)
                from = raw.indexOf(trimmedQuery, from + 1, ignoreCase = true)
            }
        }
        val selectedMatches = matchedLineNumbers.take(matchCap)
        val mergedRanges = mutableListOf<IntRange>()
        for (lineNo in selectedMatches) {
            val rangeStart = (lineNo - ctx).coerceAtLeast(1)
            val rangeEnd = (lineNo + ctx).coerceAtMost(totalLines)
            val last = mergedRanges.lastOrNull()
            if (last != null && rangeStart <= last.last + 1) {
                mergedRanges[mergedRanges.lastIndex] = last.first..maxOf(last.last, rangeEnd)
            } else {
                mergedRanges.add(rangeStart..rangeEnd)
            }
        }

        val out = StringBuilder()
        for ((rangeIdx, range) in mergedRanges.withIndex()) {
            if (rangeIdx > 0) out.append("---\n")
            for (lineNo in range) {
                out.append(formatJsonFileLine(lineNo, lines[lineNo - 1])).append('\n')
            }
        }

        return buildJsonObject {
            put("mode", "search")
            put("json_path", normalizedPath)
            put("value_type", valueType)
            put("query", trimmedQuery)
            put("total_lines", totalLines)
            put("total_matches", matchedLineNumbers.size)
            put("shown_matches", selectedMatches.size)
            // 仅表示命中数超过了 max_matches，内容本身不截断
            put("truncated", matchedLineNumbers.size > selectedMatches.size)
            put("content", out.toString().trimEnd('\n'))
        }
    }

    val safeLineCount = lineCount.coerceIn(1, JSON_VIEW_MAX_LINES)
    val resolvedStart = if (startLine < 0) {
        (totalLines + startLine + 1).coerceAtLeast(1)
    } else {
        startLine.coerceAtLeast(1)
    }

    if (resolvedStart > totalLines) {
        return buildJsonObject {
            put("mode", "lines")
            put("json_path", normalizedPath)
            put("value_type", valueType)
            put("total_lines", totalLines)
            put("returned_start_line", resolvedStart)
            put("returned_end_line", totalLines)
            put("has_more", false)
            put("content", "")
        }
    }

    val actualEnd = (resolvedStart + safeLineCount - 1).coerceAtMost(totalLines)
    val out = StringBuilder()
    for (lineNo in resolvedStart..actualEnd) {
        out.append(formatJsonFileLine(lineNo, lines[lineNo - 1])).append('\n')
    }

    val hasMore = actualEnd < totalLines
    return buildJsonObject {
        put("mode", "lines")
        put("json_path", normalizedPath)
        put("value_type", valueType)
        put("total_lines", totalLines)
        put("returned_start_line", resolvedStart)
        put("returned_end_line", actualEnd)
        put("has_more", hasMore)
        if (hasMore) {
            put("next_start_line", actualEnd + 1)
        }
        put("content", out.toString().trimEnd('\n'))
    }
}
