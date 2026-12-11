package me.rerere.ai.ui

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.merge
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.util.json
import kotlin.time.Clock

/**
 * 将 Provider 产生的通用流事件合并为一条 [UIMessage]。
 *
 * 文本、推理和图片可能交错到达，因此不能只更新最后一个 part。本类会在收到对应的 `Start`
 * 事件时，记录事件 id 在 [UIMessage.parts] 中的位置；后续 `Delta`、`Snapshot` 和 `End`
 * 事件再通过同一 id 定位并更新该 part。工具调用则直接使用
 * [UIMessagePart.Tool.toolCallId] 定位。
 *
 * 内部使用可变 [StringBuilder] 累积高频流式分片（文本、思考、工具参数、Base64 图片），避免逐 token
 * 进行 `O(n²)` 字符串重分配与列表拷贝：
 * - 调用 [handle] 时默认立即刷入返回消息（保持单步语义完全不变）；
 * - 调用 [ingest]`(messages, chunk, flush = false)` 时仅追加到内部缓冲区，待节流窗口到达或流边界时再通过 [flush] 一次性生成快照。
 */
class StreamChunkHandler(private val model: Model? = null) {
    // Map 的值是对应 part 在当前助手消息 parts 列表中的下标。
    private val textPartIndexes = mutableMapOf<String, Int>()
    private val textBuffers = mutableMapOf<String, StringBuilder>()
    private val pendingTextMetadata = mutableMapOf<String, JsonObject?>()
    private val dirtyTextIds = linkedSetOf<String>()

    private val reasoningPartIndexes = mutableMapOf<String, Int>()
    private val reasoningBuffers = mutableMapOf<String, StringBuilder>()
    private val pendingReasoningMetadata = mutableMapOf<String, JsonObject?>()
    private val pendingReasoningTypes = mutableMapOf<String, ReasoningType>()
    private val dirtyReasoningIds = linkedSetOf<String>()

    private val toolNameBuffers = mutableMapOf<String, StringBuilder>()
    private val toolInputBuffers = mutableMapOf<String, StringBuilder>()
    private val pendingToolMetadata = mutableMapOf<String, JsonObject?>()
    private val dirtyToolIds = linkedSetOf<String>()

    private val imagePartIndexes = mutableMapOf<String, Int>()
    private val imageBuffers = mutableMapOf<String, StringBuilder>()
    private val pendingImageMetadata = mutableMapOf<String, JsonObject?>()
    private val dirtyImageIds = linkedSetOf<String>()

    private val serverToolInputBuffers = mutableMapOf<String, StringBuilder>()

    /**
     * 将一个 [chunk] 合并进消息列表末尾的助手消息，并返回新的消息列表。
     *
     * @throws IllegalArgumentException 当 [messages] 为空时抛出
     */
    fun handle(messages: List<UIMessage>, chunk: StreamChunk): List<UIMessage> =
        ingest(messages, chunk, flush = true)

    /**
     * 合入一个 [chunk]。当 [flush] 为 false 时，纯增量事件（TextDelta / ReasoningDelta / ToolCallDelta / ImageDelta）
     * 仅写入内部 [StringBuilder] 缓冲，不触发整串拷贝与 [UIMessage.copy]；由调用方在 UI 刷新点调用 [flush]。
     */
    fun ingest(
        messages: List<UIMessage>,
        chunk: StreamChunk,
        flush: Boolean = true,
    ): List<UIMessage> {
        require(messages.isNotEmpty()) { "messages must not be empty" }

        val targetMessages = if (messages.last().role != MessageRole.ASSISTANT) {
            messages + UIMessage(modelId = model?.id, role = MessageRole.ASSISTANT, parts = emptyList())
        } else {
            messages
        }
        var updatedMessage = append(targetMessages.last(), chunk)
        if (flush && hasDirtyBuffers()) {
            updatedMessage = flushMessage(updatedMessage)
        }
        if (updatedMessage === targetMessages.last() && targetMessages === messages) {
            return messages
        }
        return replaceLast(targetMessages, updatedMessage)
    }

    /** 将内部缓冲区中尚未落入 [UIMessage] 的增量一次性物化到列表末尾的助手消息中。 */
    fun flush(messages: List<UIMessage>): List<UIMessage> {
        if (messages.isEmpty() || !hasDirtyBuffers()) return messages
        val last = messages.last()
        if (last.role != MessageRole.ASSISTANT) return messages
        val flushed = flushMessage(last)
        return if (flushed === last) messages else replaceLast(messages, flushed)
    }

    /** 估算当前末尾助手消息（含尚未 flush 的缓冲区）的流式字符数，供自适应帧率节流使用。 */
    fun estimateStreamingChars(messages: List<UIMessage>): Int {
        val last = messages.lastOrNull() ?: return 0
        if (last.role != MessageRole.ASSISTANT) return 0
        var total = 0
        last.parts.forEachIndexed { idx, part ->
            total += when (part) {
                is UIMessagePart.Text -> {
                    val buffered = textPartIndexes.entries.firstOrNull { it.value == idx }
                        ?.key?.let(textBuffers::get)
                    buffered?.length ?: part.text.length
                }
                is UIMessagePart.Reasoning -> {
                    val buffered = reasoningPartIndexes.entries.firstOrNull { it.value == idx }
                        ?.key?.let(reasoningBuffers::get)
                    buffered?.length ?: part.reasoning.length
                }
                is UIMessagePart.Tool -> {
                    toolInputBuffers[part.toolCallId]?.length ?: part.input.length
                }
                else -> 0
            }
        }
        return total
    }

    private fun hasDirtyBuffers(): Boolean =
        dirtyTextIds.isNotEmpty() ||
            dirtyReasoningIds.isNotEmpty() ||
            dirtyToolIds.isNotEmpty() ||
            dirtyImageIds.isNotEmpty()

    private fun flushMessage(message: UIMessage): UIMessage {
        if (!hasDirtyBuffers()) return message
        val newParts = ArrayList<UIMessagePart>(message.parts)
        var changed = false

        if (dirtyTextIds.isNotEmpty()) {
            for (id in dirtyTextIds) {
                val index = textPartIndexes[id] ?: continue
                val existing = newParts.getOrNull(index) as? UIMessagePart.Text ?: continue
                val buf = textBuffers[id]
                val nextText = buf?.toString() ?: existing.text
                val nextMeta = pendingTextMetadata.remove(id) ?: existing.metadata
                if (nextText != existing.text || nextMeta != existing.metadata) {
                    newParts[index] = existing.copy(text = nextText, metadata = nextMeta)
                    changed = true
                }
            }
            dirtyTextIds.clear()
        }

        if (dirtyReasoningIds.isNotEmpty()) {
            for (id in dirtyReasoningIds) {
                val index = reasoningPartIndexes[id] ?: continue
                val existing = newParts.getOrNull(index) as? UIMessagePart.Reasoning ?: continue
                val buf = reasoningBuffers[id]
                val nextReasoning = buf?.toString() ?: existing.reasoning
                val nextMeta = pendingReasoningMetadata.remove(id) ?: existing.metadata
                val nextType = pendingReasoningTypes.remove(id) ?: existing.reasoningType
                if (nextReasoning != existing.reasoning ||
                    nextMeta != existing.metadata ||
                    nextType != existing.reasoningType
                ) {
                    newParts[index] = existing.copy(
                        reasoning = nextReasoning,
                        metadata = nextMeta,
                        reasoningType = nextType,
                    )
                    changed = true
                }
            }
            dirtyReasoningIds.clear()
        }

        if (dirtyToolIds.isNotEmpty()) {
            for (i in newParts.indices) {
                val part = newParts[i] as? UIMessagePart.Tool ?: continue
                val id = part.toolCallId
                if (id !in dirtyToolIds) continue
                val nextName = toolNameBuffers[id]?.toString() ?: part.toolName
                val nextInput = toolInputBuffers[id]?.toString() ?: part.input
                val pendingMeta = pendingToolMetadata.remove(id)
                val nextMeta = if (pendingMeta != null) mergeMetadata(part.metadata, pendingMeta) else part.metadata
                if (nextName != part.toolName || nextInput != part.input || nextMeta != part.metadata) {
                    newParts[i] = part.copy(
                        toolName = nextName,
                        input = nextInput,
                        metadata = nextMeta,
                    )
                    changed = true
                }
            }
            dirtyToolIds.clear()
        }

        if (dirtyImageIds.isNotEmpty()) {
            for (id in dirtyImageIds) {
                val index = imagePartIndexes[id] ?: continue
                val existing = newParts.getOrNull(index) as? UIMessagePart.Image ?: continue
                val buf = imageBuffers[id]
                val nextUrl = buf?.toString() ?: existing.url
                val nextMeta = pendingImageMetadata.remove(id) ?: existing.metadata
                if (nextUrl != existing.url || nextMeta != existing.metadata) {
                    newParts[index] = existing.copy(url = nextUrl, metadata = nextMeta)
                    changed = true
                }
            }
            dirtyImageIds.clear()
        }

        return if (changed) message.copy(parts = newParts) else message
    }

    private fun append(message: UIMessage, chunk: StreamChunk): UIMessage = with(message) {
        when (chunk) {
            is StreamChunk.TextStart -> {
                if (chunk.id in textPartIndexes) this
                else {
                    textBuffers[chunk.id] = StringBuilder()
                    copy(parts = parts + UIMessagePart.Text("", chunk.metadata)).also {
                        textPartIndexes[chunk.id] = parts.size
                    }
                }
            }
            is StreamChunk.TextDelta -> {
                val index = textPartIndexes[chunk.id]
                // 容忍 Provider 未发送 Start：首次收到 Delta 时直接创建对应 part。
                if (index == null || parts.getOrNull(index) !is UIMessagePart.Text) {
                    val buf = StringBuilder(chunk.text.length.coerceAtLeast(64)).append(chunk.text)
                    textBuffers[chunk.id] = buf
                    copy(parts = parts + UIMessagePart.Text(chunk.text, chunk.metadata)).also {
                        textPartIndexes[chunk.id] = parts.size
                    }
                } else {
                    val existing = parts[index] as UIMessagePart.Text
                    val buf = textBuffers.getOrPut(chunk.id) {
                        StringBuilder((existing.text.length + chunk.text.length).coerceAtLeast(64))
                            .append(existing.text)
                    }
                    buf.append(chunk.text)
                    if (chunk.metadata != null) {
                        pendingTextMetadata[chunk.id] = chunk.metadata
                    }
                    dirtyTextIds.add(chunk.id)
                    this
                }
            }

            is StreamChunk.TextEnd -> flushMessage(this).also {
                textPartIndexes.remove(chunk.id)
                textBuffers.remove(chunk.id)
                pendingTextMetadata.remove(chunk.id)
                dirtyTextIds.remove(chunk.id)
            }

            is StreamChunk.ReasoningStart -> {
                if (chunk.id in reasoningPartIndexes) this
                else {
                    reasoningBuffers[chunk.id] = StringBuilder()
                    copy(parts = parts + UIMessagePart.Reasoning(
                        reasoning = "",
                        createdAt = Clock.System.now(),
                        finishedAt = null,
                        metadata = chunk.metadata,
                        reasoningType = chunk.reasoningType,
                    )).also { reasoningPartIndexes[chunk.id] = parts.size }
                }
            }

            is StreamChunk.ReasoningDelta -> {
                val index = reasoningPartIndexes[chunk.id]
                if (index == null || parts.getOrNull(index) !is UIMessagePart.Reasoning) {
                    val buf = StringBuilder(chunk.text.length.coerceAtLeast(64)).append(chunk.text)
                    reasoningBuffers[chunk.id] = buf
                    copy(parts = parts + UIMessagePart.Reasoning(
                        reasoning = chunk.text,
                        createdAt = Clock.System.now(),
                        finishedAt = null,
                        metadata = chunk.metadata,
                        reasoningType = chunk.reasoningType,
                    )).also { reasoningPartIndexes[chunk.id] = parts.size }
                } else {
                    val existing = parts[index] as UIMessagePart.Reasoning
                    val buf = reasoningBuffers.getOrPut(chunk.id) {
                        StringBuilder((existing.reasoning.length + chunk.text.length).coerceAtLeast(64))
                            .append(existing.reasoning)
                    }
                    buf.append(chunk.text)
                    if (chunk.metadata != null) {
                        pendingReasoningMetadata[chunk.id] = chunk.metadata
                    }
                    pendingReasoningTypes[chunk.id] = chunk.reasoningType
                    dirtyReasoningIds.add(chunk.id)
                    this
                }
            }

            is StreamChunk.ReasoningEnd -> {
                val flushed = flushMessage(this)
                val index = reasoningPartIndexes.remove(chunk.id)
                reasoningBuffers.remove(chunk.id)
                pendingReasoningMetadata.remove(chunk.id)
                pendingReasoningTypes.remove(chunk.id)
                dirtyReasoningIds.remove(chunk.id)
                if (index == null || flushed.parts.getOrNull(index) !is UIMessagePart.Reasoning) flushed
                else flushed.copy(parts = flushed.parts.toMutableList().apply {
                    val reasoning = get(index) as UIMessagePart.Reasoning
                    set(index, reasoning.copy(
                        finishedAt = Clock.System.now(),
                        metadata = chunk.metadata ?: reasoning.metadata,
                    ))
                })
            }

            is StreamChunk.ToolCallStart -> {
                if (parts.any { it is UIMessagePart.Tool && it.toolCallId == chunk.id }) this
                else {
                    toolNameBuffers[chunk.id] = StringBuilder(chunk.toolName)
                    toolInputBuffers[chunk.id] = StringBuilder()
                    copy(parts = parts + UIMessagePart.Tool(
                        toolCallId = chunk.id,
                        toolName = chunk.toolName,
                        input = "",
                        metadata = chunk.metadata,
                    ))
                }
            }

            is StreamChunk.ToolCallDelta -> {
                val existing = parts.firstOrNull {
                    it is UIMessagePart.Tool && it.toolCallId == chunk.id
                } as? UIMessagePart.Tool
                if (existing == null) {
                    this
                } else {
                    if (chunk.toolNameDelta.isNotEmpty()) {
                        val nameBuf = toolNameBuffers.getOrPut(chunk.id) { StringBuilder(existing.toolName) }
                        nameBuf.append(chunk.toolNameDelta)
                    }
                    if (chunk.inputDelta.isNotEmpty()) {
                        val inBuf = toolInputBuffers.getOrPut(chunk.id) {
                            StringBuilder((existing.input.length + chunk.inputDelta.length).coerceAtLeast(64))
                                .append(existing.input)
                        }
                        inBuf.append(chunk.inputDelta)
                    }
                    if (chunk.metadata != null) {
                        pendingToolMetadata[chunk.id] = mergeMetadata(pendingToolMetadata[chunk.id], chunk.metadata)
                    }
                    dirtyToolIds.add(chunk.id)
                    this
                }
            }

            is StreamChunk.ToolCallEnd -> flushMessage(this).also {
                toolNameBuffers.remove(chunk.id)
                toolInputBuffers.remove(chunk.id)
                pendingToolMetadata.remove(chunk.id)
                dirtyToolIds.remove(chunk.id)
            }

            is StreamChunk.ServerToolStart -> {
                val flushed = flushMessage(this)
                val index = flushed.parts.indexOfFirst {
                    it is UIMessagePart.ServerTool && it.toolCallId == chunk.id
                }
                if (index < 0) {
                    flushed.copy(parts = flushed.parts + UIMessagePart.ServerTool(
                        toolCallId = chunk.id,
                        toolName = chunk.toolName,
                        input = chunk.input,
                        status = ServerToolStatus.IN_PROGRESS,
                        metadata = chunk.metadata,
                    ))
                } else {
                    flushed.copy(parts = flushed.parts.toMutableList().apply {
                        val tool = get(index) as UIMessagePart.ServerTool
                        set(index, tool.copy(
                            toolName = chunk.toolName.ifBlank { tool.toolName },
                            input = chunk.input ?: tool.input,
                            metadata = mergeMetadata(tool.metadata, chunk.metadata),
                        ))
                    })
                }
            }

            is StreamChunk.ServerToolInputDelta -> {
                val buffer = serverToolInputBuffers.getOrPut(chunk.id) { StringBuilder() }
                buffer.append(chunk.inputDelta)
                if (chunk.metadata == null) {
                    this
                } else {
                    flushMessage(this).updateServerTool(chunk.id) { tool ->
                        tool.copy(metadata = mergeMetadata(tool.metadata, chunk.metadata))
                    }
                }
            }

            is StreamChunk.ServerToolInputEnd -> {
                val flushed = flushMessage(this)
                val input = serverToolInputBuffers.remove(chunk.id)?.toString()?.takeIf { it.isNotBlank() }
                    ?.let(::parseServerToolJson)
                if (input == null) flushed else flushed.updateServerTool(chunk.id) { it.copy(input = input) }
            }

            is StreamChunk.ServerToolEnd -> {
                val flushed = flushMessage(this)
                val bufferedInput = serverToolInputBuffers.remove(chunk.id)?.toString()?.takeIf { it.isNotBlank() }
                    ?.let(::parseServerToolJson)
                val index = flushed.parts.indexOfFirst {
                    it is UIMessagePart.ServerTool && it.toolCallId == chunk.id
                }
                if (index < 0) {
                    flushed.copy(parts = flushed.parts + UIMessagePart.ServerTool(
                        toolCallId = chunk.id,
                        toolName = "",
                        input = chunk.input ?: bufferedInput,
                        output = chunk.output,
                        status = chunk.status,
                        metadata = chunk.metadata,
                    ))
                } else {
                    flushed.updateServerTool(chunk.id) { tool ->
                        tool.copy(
                            input = chunk.input ?: bufferedInput ?: tool.input,
                            output = chunk.output ?: tool.output,
                            status = chunk.status,
                            metadata = mergeMetadata(tool.metadata, chunk.metadata),
                        )
                    }
                }
            }
            is StreamChunk.ImageStart -> {
                if (chunk.id in imagePartIndexes) this
                else {
                    val prefix = "data:${chunk.mimeType};base64,"
                    imageBuffers[chunk.id] = StringBuilder(prefix)
                    copy(parts = parts + UIMessagePart.Image(
                        url = prefix,
                        metadata = chunk.metadata,
                    )).also { imagePartIndexes[chunk.id] = parts.size }
                }
            }

            is StreamChunk.ImageDelta -> {
                val index = imagePartIndexes[chunk.id]
                if (index == null || parts.getOrNull(index) !is UIMessagePart.Image) {
                    imageBuffers[chunk.id] = StringBuilder(chunk.data.length.coerceAtLeast(256)).append(chunk.data)
                    copy(parts = parts + UIMessagePart.Image(chunk.data, chunk.metadata)).also {
                        imagePartIndexes[chunk.id] = parts.size
                    }
                } else {
                    val existing = parts[index] as UIMessagePart.Image
                    val buf = imageBuffers.getOrPut(chunk.id) {
                        StringBuilder(existing.url.length + chunk.data.length).append(existing.url)
                    }
                    buf.append(chunk.data)
                    if (chunk.metadata != null) {
                        pendingImageMetadata[chunk.id] = chunk.metadata
                    }
                    dirtyImageIds.add(chunk.id)
                    this
                }
            }

            is StreamChunk.ImageSnapshot -> {
                val flushed = flushMessage(this)
                val index = imagePartIndexes[chunk.id]
                if (index == null || flushed.parts.getOrNull(index) !is UIMessagePart.Image) {
                    val fullUrl = "data:image/png;base64,${chunk.data}"
                    imageBuffers[chunk.id] = StringBuilder(fullUrl)
                    flushed.copy(
                        parts = flushed.parts + UIMessagePart.Image(
                            url = fullUrl,
                            metadata = chunk.metadata,
                        )
                    ).also { imagePartIndexes[chunk.id] = flushed.parts.size }
                } else {
                    flushed.copy(parts = flushed.parts.toMutableList().apply {
                        val image = get(index) as UIMessagePart.Image
                        // Snapshot 是一张完整的可渲染图片，只替换 data URL 的数据部分；
                        // 与 ImageDelta 不同，它不会把数据追加到上一帧之后。
                        val dataUrlPrefix = image.url.substringBefore(",").takeIf { it.startsWith("data:") }
                            ?: "data:image/png;base64"
                        val fullUrl = "$dataUrlPrefix,${chunk.data}"
                        imageBuffers[chunk.id] = StringBuilder(fullUrl)
                        set(index, image.copy(
                            url = fullUrl,
                            metadata = chunk.metadata ?: image.metadata,
                        ))
                    })
                }
            }

            is StreamChunk.ImageEnd -> flushMessage(this).also {
                imagePartIndexes.remove(chunk.id)
                imageBuffers.remove(chunk.id)
                pendingImageMetadata.remove(chunk.id)
                dirtyImageIds.remove(chunk.id)
            }

            is StreamChunk.Annotations -> {
                val flushed = flushMessage(this)
                flushed.copy(annotations = (flushed.annotations + chunk.annotations).distinct())
            }
            is StreamChunk.Usage -> {
                val flushed = flushMessage(this)
                flushed.copy(usage = flushed.usage.merge(chunk.usage))
            }
            is StreamChunk.Finish -> flushMessage(this).copy(
                finishedAt = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
            ).finishReasoning().also {
                // Finish 同时结束尚未显式结束的 reasoning，并释放本次响应流的索引状态。
                clearAllState()
            }
        }
    }

    private fun clearAllState() {
        textPartIndexes.clear()
        textBuffers.clear()
        pendingTextMetadata.clear()
        dirtyTextIds.clear()
        reasoningPartIndexes.clear()
        reasoningBuffers.clear()
        pendingReasoningMetadata.clear()
        pendingReasoningTypes.clear()
        dirtyReasoningIds.clear()
        toolNameBuffers.clear()
        toolInputBuffers.clear()
        pendingToolMetadata.clear()
        dirtyToolIds.clear()
        imagePartIndexes.clear()
        imageBuffers.clear()
        pendingImageMetadata.clear()
        dirtyImageIds.clear()
        serverToolInputBuffers.clear()
    }

    private fun replaceLast(messages: List<UIMessage>, lastMessage: UIMessage): List<UIMessage> {
        val out = ArrayList<UIMessage>(messages.size)
        for (i in 0 until messages.lastIndex) {
            out.add(messages[i])
        }
        out.add(lastMessage)
        return out
    }

    private fun UIMessage.updateServerTool(
        id: String,
        transform: (UIMessagePart.ServerTool) -> UIMessagePart.ServerTool,
    ): UIMessage = copy(parts = parts.map { part ->
        if (part is UIMessagePart.ServerTool && part.toolCallId == id) transform(part) else part
    })
}

private fun parseServerToolJson(value: String) = runCatching {
    json.parseToJsonElement(value)
}.getOrElse { JsonPrimitive(value) }

private fun mergeMetadata(old: JsonObject?, new: JsonObject?): JsonObject? = when {
    old == null -> new
    new == null -> old
    else -> JsonObject(old + new)
}

fun List<UIMessage>.handleTextGenerationResult(
    result: TextGenerationResult,
    model: Model? = null,
): List<UIMessage> {
    require(isNotEmpty()) { "messages must not be empty" }
    val incoming = result.message.copy(
        modelId = model?.id,
        usage = result.usage,
        finishedAt = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()),
    ).finishReasoning()
    return if (last().role != incoming.role) {
        this + incoming
    } else {
        dropLast(1) + last().appendMessage(incoming).copy(
            modelId = model?.id ?: last().modelId,
            usage = last().usage.merge(result.usage ?: TokenUsage()),
            finishedAt = incoming.finishedAt,
        ).finishReasoning()
    }
}

private fun UIMessage.appendMessage(delta: UIMessage): UIMessage {
    var newParts = delta.parts.fold(parts) { acc, deltaPart ->
        when (deltaPart) {
            is UIMessagePart.Text -> {
                if (deltaPart.text.isEmpty()) {
                    acc
                } else {
                    val lastPart = acc.lastOrNull()
                    if (lastPart is UIMessagePart.Text) {
                        acc.dropLast(1) + lastPart.copy(text = lastPart.text + deltaPart.text)
                    } else {
                        acc + deltaPart
                    }
                }
            }

            // 非流式解析已经产出完整可渲染的 URL(data URI 或 http)，
            // 这里每张图片都是独立的完整图片，不能拼接 URL 或补 data 前缀。
            is UIMessagePart.Image -> acc + deltaPart

            is UIMessagePart.Reasoning -> {
                if (deltaPart.reasoning.isEmpty() && deltaPart.metadata == null) {
                    acc
                } else {
                    val lastPart = acc.lastOrNull()
                    if (lastPart is UIMessagePart.Reasoning &&
                        lastPart.reasoningType == deltaPart.reasoningType
                    ) {
                        acc.dropLast(1) + UIMessagePart.Reasoning(
                            reasoning = lastPart.reasoning + deltaPart.reasoning,
                            createdAt = lastPart.createdAt,
                            finishedAt = null,
                            metadata = deltaPart.metadata ?: lastPart.metadata,
                            reasoningType = lastPart.reasoningType,
                        )
                    } else {
                        acc + deltaPart
                    }
                }
            }

            is UIMessagePart.Tool -> {
                if (deltaPart.toolCallId.isBlank()) {
                    val lastTool = acc.lastOrNull { it is UIMessagePart.Tool } as? UIMessagePart.Tool
                    if (lastTool != null) {
                        acc.map { part -> if (part === lastTool) part.merge(deltaPart) else part }
                    } else {
                        acc + deltaPart.copy()
                    }
                } else {
                    val existingPart = acc.find {
                        it is UIMessagePart.Tool && it.toolCallId == deltaPart.toolCallId
                    } as? UIMessagePart.Tool
                    if (existingPart == null) {
                        acc + deltaPart.copy()
                    } else {
                        acc.map { part ->
                            if (part is UIMessagePart.Tool && part.toolCallId == deltaPart.toolCallId) {
                                part.merge(deltaPart)
                            } else {
                                part
                            }
                        }
                    }
                }
            }

            is UIMessagePart.ServerTool -> {
                val existingPart = acc.find {
                    it is UIMessagePart.ServerTool && it.toolCallId == deltaPart.toolCallId
                } as? UIMessagePart.ServerTool
                if (existingPart == null) {
                    acc + deltaPart
                } else {
                    acc.map { part ->
                        if (part is UIMessagePart.ServerTool && part.toolCallId == deltaPart.toolCallId) {
                            part.copy(
                                toolName = deltaPart.toolName.ifBlank { part.toolName },
                                input = deltaPart.input ?: part.input,
                                output = deltaPart.output ?: part.output,
                                status = deltaPart.status,
                                metadata = mergeMetadata(part.metadata, deltaPart.metadata),
                            )
                        } else part
                    }
                }
            }

            else -> acc
        }
    }

    if (parts.filterIsInstance<UIMessagePart.Reasoning>().isNotEmpty() &&
        delta.parts.filterIsInstance<UIMessagePart.Reasoning>().isEmpty()
    ) {
        newParts = newParts.map { part ->
            if (part is UIMessagePart.Reasoning && part.finishedAt == null) {
                part.copy(finishedAt = Clock.System.now())
            } else {
                part
            }
        }
    }

    return copy(
        parts = newParts,
        annotations = delta.annotations.ifEmpty { annotations },
    )
}
