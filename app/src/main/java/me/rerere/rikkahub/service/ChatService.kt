package me.rerere.rikkahub.service

import android.app.Application
import android.util.Log
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.put
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.plugin.http.PluginRequestContext
import me.rerere.plugin.http.PluginRequestContexts
import me.rerere.rikkahub.data.plugin.PluginCtx
import me.rerere.rikkahub.data.plugin.TaskBeforeResult
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.canResumeToolExecution
import me.rerere.ai.ui.displayText
import me.rerere.ai.ui.finalizeInterruptedParts
import me.rerere.ai.ui.finishPendingTools
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.common.android.Logging
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.CompressionDocCollector
import me.rerere.rikkahub.data.ai.GenerationChunk
import me.rerere.rikkahub.data.ai.GenerationLoop
import me.rerere.rikkahub.data.ai.approximateCharCountForTokens
import me.rerere.rikkahub.data.ai.estimateTokens
import me.rerere.rikkahub.data.ai.parseSummaryDocuments
import me.rerere.rikkahub.data.ai.toCompressionXml
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.TranslationHandler
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.tools.ChatToolFactory
import me.rerere.rikkahub.data.ai.tools.InvalidMcpServerNamesException
import me.rerere.rikkahub.data.ai.tools.shouldUseExternalWebSearch
import me.rerere.rikkahub.data.datastore.redactSecretKeyValues
import me.rerere.rikkahub.data.ai.transformers.Base64ImageToLocalFileTransformer
import me.rerere.rikkahub.data.ai.transformers.DocumentAsPromptTransformer
import me.rerere.rikkahub.data.ai.transformers.OcrTransformer
import me.rerere.rikkahub.data.ai.transformers.PlaceholderTransformer
import me.rerere.rikkahub.data.ai.transformers.PromptInjectionTransformer
import me.rerere.rikkahub.data.ai.transformers.RegexInputTransformer
import me.rerere.rikkahub.data.ai.transformers.RegexOutputTransformer
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.ai.transformers.ThinkTagTransformer
import me.rerere.rikkahub.data.ai.transformers.TimeReminderTransformer
import me.rerere.rikkahub.data.ai.transformers.WorkspaceReminderTransformer
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.CompressMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.taskPromptPreset
import me.rerere.rikkahub.data.model.TaskContent
import me.rerere.rikkahub.data.model.TaskPromptKind
import me.rerere.rikkahub.data.model.assemble
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceTerminalSessionManager
import org.koin.java.KoinJavaComponent.getKoin
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.AssistantRegexPhase
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.allChildConversationIds
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.model.commonUnchangedNodePrefix
import me.rerere.rikkahub.data.model.fillModelSnapshots
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import me.rerere.rikkahub.data.model.localFileUrls
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.data.model.resolveLogicalSubAgentId
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.model.withAssistantUpdate
import me.rerere.rikkahub.data.model.withoutConversationFields
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.web.BadRequestException
import me.rerere.rikkahub.web.NotFoundException
import me.rerere.rikkahub.utils.applyPlaceholders
import java.util.Locale
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val TAG = "ChatService"

internal fun backgroundTextGenerationParams(
    model: Model,
    conversationId: Uuid,
    reasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
): TextGenerationParams = TextGenerationParams(
    model = model,
    reasoningLevel = reasoningLevel,
    customHeaders = model.customHeaders,
    customBody = model.customBodies,
    sessionId = conversationId.toString(),
)

private val forkTitleSuffixRegex = Regex("""\((\d+)\)$""")

internal fun forkConversationTitle(sourceTitle: String, existingTitles: Set<String>): String {
    // 源标题已带 (N) 后缀时递增序号，避免多次 fork 后叠加成 xxx(1)(1)(1)
    val suffix = forkTitleSuffixRegex.find(sourceTitle)
    val baseTitle = suffix?.let { sourceTitle.removeRange(it.range) } ?: sourceTitle
    val start = suffix?.groupValues?.get(1)?.toIntOrNull()?.plus(1) ?: 1
    return generateSequence(start) { it + 1 }
        .map { "$baseTitle($it)" }
        .first { it !in existingTitles }
}

internal fun createForkConversation(
    source: Conversation,
    messageNodes: List<MessageNode>,
    existingTitles: Set<String> = emptySet(),
): Conversation = Conversation(
    id = Uuid.random(),
    assistantId = source.assistantId,
    title = forkConversationTitle(source.title, existingTitles),
    messageNodes = messageNodes,
    customSystemPrompt = source.customSystemPrompt,
    modeInjectionIds = source.modeInjectionIds,
    lorebookIds = source.lorebookIds,
    config = source.config,
    workspaceCwd = source.workspaceCwd,
    folderId = source.folderId,
)

/** 在 [afterNodeId] 节点之后插入压缩检查点；该节点已不存在时返回 null。 */
internal fun insertContextCheckpoint(
    conversation: Conversation,
    afterNodeId: Uuid,
    summary: String,
): Conversation? {
    val nodes = conversation.messageNodes
    val index = nodes.indexOfFirst { it.id == afterNodeId }
    if (index == -1) return null
    val checkpoint = UIMessage.user(summary).copy(isContextCheckpoint = true).toMessageNode()
    return conversation.copy(
        messageNodes = nodes.subList(0, index + 1) + checkpoint + nodes.subList(index + 1, nodes.size),
    )
}

/**
 * 被压缩的那段历史是否原封不动：锚点还在、这段节点一个不少、顺序没变、每条选中的还是原来那条。
 * 范围之外（保留区、之后新增的消息）怎么变都不影响。
 */
internal fun isCompressedRangeIntact(
    nodes: List<MessageNode>,
    anchorNodeId: Uuid,
    fingerprint: List<Pair<Uuid, Uuid>>,
): Boolean {
    val anchorIndex = nodes.indexOfFirst { it.id == anchorNodeId }
    if (anchorIndex < 0) return false
    val start = anchorIndex - fingerprint.size + 1
    if (start < 0) return false
    for (i in fingerprint.indices) {
        val node = nodes[start + i]
        val current = node.messages.getOrNull(node.selectIndex) ?: return false
        if (node.id != fingerprint[i].first || current.id != fingerprint[i].second) return false
    }
    return true
}

/** 文档式压缩声明模板里的占位符；数量 / 字数留空时给一句「你自己决定」。 */
private fun documentDeclarationPlaceholders(settings: Settings, additionalPrompt: String): Map<String, String> {
    val minCount = settings.compressDocMinCount
    val maxCount = settings.compressDocMaxCount
    val docCountRule = when {
        minCount > 0 && maxCount > 0 -> "至少 $minCount 份，最多 $maxCount 份。"
        maxCount > 0 -> "最多 $maxCount 份。"
        minCount > 0 -> "至少 $minCount 份。"
        else -> "你自己决定。"
    }
    val minTokens = settings.compressDocMinTokens
    val maxTokens = settings.compressDocMaxTokens
    val docTokensRule = when {
        minTokens > 0 && maxTokens > 0 ->
            "$minTokens ~ $maxTokens token（约 ${approximateCharCountForTokens(minTokens)} ~ ${approximateCharCountForTokens(maxTokens)} 字）。"
        maxTokens > 0 -> "不超过 $maxTokens token（约 ${approximateCharCountForTokens(maxTokens)} 字）。"
        minTokens > 0 -> "不少于 $minTokens token（约 ${approximateCharCountForTokens(minTokens)} 字）。"
        else -> "你自己决定。"
    }
    return mapOf(
        "doc_count_rule" to docCountRule,
        "doc_tokens_rule" to docTokensRule,
        "max_tool_calls" to settings.compressMaxToolCalls.coerceAtLeast(1).toString(),
        "additional_context" to if (additionalPrompt.isNotBlank()) "用户的额外要求：$additionalPrompt" else "",
    )
}


/**
 * 清理会话中未执行的悬挂工具部件（用于进入下一轮生成前的校验）：
 * - 对允许立即恢复执行的末尾目标节点（[messageRange] 终点或最后一条节点），保留 `Approved` / `Denied` / `Answered` 工具以供 `GenerationLoop` 继续执行；
 * - 对所有其他未执行的悬挂工具，仅收尾该工具部件（完整工具补写 `cancelled` 输出，流式半截残片剥离），绝不连坐删除整条包含已完成工具步骤的助手消息；
 * - 仅当收尾后某条助手消息完全为空白空壳时才将其移除。
 */
internal fun sanitizeConversationInvalidMessages(
    conversation: Conversation,
    messageRange: ClosedRange<Int>? = null,
): Conversation {
    val nodes = conversation.messageNodes
    if (nodes.isEmpty()) return conversation
    val resumableNodeIndex = messageRange?.endInclusive ?: nodes.lastIndex
    var changed = false

    val updatedNodes = nodes.mapIndexedNotNull { nodeIndex, node ->
        val safeSelect = if (node.selectIndex in node.messages.indices) node.selectIndex else 0
        if (safeSelect != node.selectIndex) changed = true
        val currentMsg = node.messages.getOrNull(safeSelect) ?: return@mapIndexedNotNull null
        val allowResumable = nodeIndex == resumableNodeIndex
        val needsFix = currentMsg.getTools().any { tool ->
            !tool.isExecuted && !(allowResumable && tool.canResumeExecution)
        }
        if (!needsFix) {
            if (safeSelect != node.selectIndex) node.copy(selectIndex = safeSelect) else node
        } else {
            val repaired = currentMsg.finalizeInterruptedParts(
                keepPendingApprovals = false,
                keepResumableApprovals = allowResumable,
                status = "cancelled",
                errorMessage = "Tool execution was not completed before continuing conversation.",
                stripMetadataKeys = setOf("rikka_ask_user_spec"),
            )
            changed = true
            if (repaired.isEmptyAssistantShell()) {
                val remaining = node.messages.filterIndexed { idx, _ -> idx != safeSelect }
                if (remaining.isEmpty()) {
                    null
                } else {
                    node.copy(
                        messages = remaining,
                        selectIndex = (safeSelect - 1).coerceIn(0, remaining.lastIndex),
                    )
                }
            } else {
                val newMessages = node.messages.toMutableList().apply {
                    set(safeSelect, repaired)
                }
                node.copy(messages = newMessages, selectIndex = safeSelect)
            }
        }
    }

    return if (!changed && updatedNodes.size == nodes.size) {
        conversation
    } else {
        conversation.copy(messageNodes = updatedNodes)
    }
}

/**
 * 从数据库冷加载会话（当前无运行中的生成协程）时恢复因划掉后台/进程被杀遗留的中间状态：
 * - 保留等待用户点击批准的 `Pending` 工具；
 * - 将执行中途因进程退出中断的 `Auto` / `Approved` 工具补齐 `interrupted` 结果，剥离半截流式碎片，结束未封口的思考计时。
 */
internal fun recoverColdLoadedConversation(conversation: Conversation): Conversation {
    val nodes = conversation.messageNodes
    if (nodes.isEmpty()) return conversation
    var changed = false
    val stripKeys = setOf("rikka_ask_user_spec")

    val updatedNodes = nodes.mapNotNull { node ->
        var removedBeforeSelected = 0
        val safeSelect = node.selectIndex.coerceIn(0, (node.messages.size - 1).coerceAtLeast(0))
        if (safeSelect != node.selectIndex) changed = true
        val keptMessages = buildList {
            node.messages.forEachIndexed { idx, msg ->
                val finalized = msg.finalizeInterruptedParts(
                    keepPendingApprovals = true,
                    keepResumableApprovals = false,
                    status = "interrupted",
                    errorMessage = "Application exited before tool execution completed.",
                    stripMetadataKeys = stripKeys,
                )
                if (finalized !== msg) changed = true
                if (finalized.isEmptyAssistantShell()) {
                    changed = true
                    if (idx < safeSelect) removedBeforeSelected++
                } else {
                    add(finalized)
                }
            }
        }
        if (keptMessages.isEmpty()) {
            changed = true
            null
        } else {
            val nextSelect = (safeSelect - removedBeforeSelected).coerceIn(0, keptMessages.lastIndex)
            if (keptMessages == node.messages && nextSelect == node.selectIndex) {
                node
            } else {
                node.copy(messages = keptMessages, selectIndex = nextSelect)
            }
        }
    }

    return if (!changed) conversation else conversation.copy(messageNodes = updatedNodes)
}

data class ChatError(
    val id: Uuid = Uuid.random(),
    val title: String? = null,
    val error: Throwable,
    val conversationId: Uuid? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val solution: ChatErrorSolution? = null,
)

enum class ChatErrorSolution {
    CheckFastModelSettings,
}

enum class ToolEditAction {
    SAVE_ONLY,
    RERUN_TOOL_AND_CONTINUE,
    CONTINUE_FROM_EDITED_OUTPUT,
}

data class SubConversationStepSummary(
    val toolCallId: String = "",
    val toolName: String,
    val inputPreview: String,
    val isExecuted: Boolean,
    val isPendingApproval: Boolean = false,
    val fullInput: String? = null,
    val outputText: String? = null,
    val approvalState: String? = null,
)

data class SubConversationAttachmentSummary(
    val type: String,
    val name: String? = null,
    val url: String? = null,
)

data class SubConversationToolDetail(
    val toolCallId: String,
    val messagePosition: Int,
    val toolName: String,
    val isExecuted: Boolean,
    val isPendingApproval: Boolean = false,
    val approvalState: String = "auto",
    val input: String,
    val output: String? = null,
)

data class SubConversationJsonSnapshot(
    val conversation: Conversation,
    val status: String,
    val processingStatus: String?,
    val assistantName: String?,
    val modelName: String?,
    val pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
)

internal val DEFAULT_SUB_CONVERSATION_READ_INCLUDE = setOf("text", "tool_summary")

data class SubConversationPendingToolInfo(
    val toolCallId: String,
    val toolName: String,
    val input: String,
    val allowUserApproval: Boolean,
    val allowAgentApproval: Boolean,
)

data class SubConversationSendResult(
    val conversationId: Uuid,
    val logicalId: String = conversationId.toString(),
    val title: String,
    val status: String, // "completed" | "running" | "waiting_approval" | "waiting_user_approval" | "failed" | "interrupted_by_user"
    val timedOut: Boolean,
    /** 本轮全部正文（插件接口 `rikka.subAgents.send` 沿用） */
    val reply: String?,
    /** 给主代理 `conversation_send` 用的回复：只含本轮最后几段正文，见 [buildSubConversationTurnDigest] */
    val recentReply: String? = null,
    /** 本轮总共有几段正文；多于 [recentReply] 带上的段数时，说明前面的被省略了 */
    val totalTextSegments: Int = 0,
    val includedTextSegments: Int = 0,
    /** 本轮发起的工具调用总数；本条消息还没开始跑（后台运行 / 排队）时为空 */
    val toolCallCount: Int? = null,
    /** 本轮经文件工具成功写入 / 编辑的文件 */
    val changedFiles: List<String> = emptyList(),
    /** 本轮子代理留给主代理的记录 */
    val notes: List<SubConversationNote> = emptyList(),
    /** 本轮最后一次工具调用；本轮没有任何正文时由 `conversation_send` 带给主代理 */
    val lastToolCall: SubConversationStep? = null,
    val pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
    val processingStatus: String?,
    val assistantId: Uuid? = null,
    val assistantName: String? = null,
    val modelName: String? = null,
    // 仅当本条消息没有开成新的一轮时非空：
    // "queued" = 子代理正在运行，消息已排队，会在它下一个步骤边界作为插话并入；
    // "blocked_by_approval" = 子代理停在待审批，审批处理完之前不会送达
    val delivery: String? = null,
)

/**
 * `conversation_send` 需要为子代理开新一轮，但主对话名下占着名额的子代理（运行中 / 排队中 / 已预占）已达并发上限。
 * 消息没有发送也没有排队。
 */
class SubAgentConcurrencyLimitException(
    val limit: Int,
    val occupied: List<Uuid>,
) : IllegalStateException("Concurrent sub-agent limit reached ($limit)")

data class SubConversationApproveResult(
    val conversationId: Uuid,
    val logicalId: String,
    val status: String, // "approved_and_resumed" | "denied_and_resumed" | "already_handled" | "completed" | "waiting_approval" | "waiting_user_approval" | "failed" | "interrupted_by_user"
    val handledToolCallIds: List<String>,
    val subAgentStatus: String,
    val message: String,
    val reply: String? = null,
    val pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
)

data class SubConversationMessageSnapshot(
    val position: Int,
    val role: String,
    val text: String = "",
    val hasText: Boolean = true,
    val reasoning: String? = null,
    val toolSteps: List<SubConversationStepSummary> = emptyList(),
    val attachments: List<SubConversationAttachmentSummary> = emptyList(),
    val usage: me.rerere.ai.core.TokenUsage? = null,
)

data class SubConversationReadResult(
    val conversationId: Uuid,
    val title: String,
    val status: String,
    val processingStatus: String?,
    val totalMessages: Int,
    val messages: List<SubConversationMessageSnapshot>,
    val pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
    val assistantId: Uuid? = null,
    val assistantName: String? = null,
    val modelName: String? = null,
    val toolDetails: List<SubConversationToolDetail> = emptyList(),
    val omittedEarlierMessages: Int = 0,
    val hasMoreAfter: Boolean = false,
)

internal data class SubConversationSliceOutcome(
    val snapshots: List<SubConversationMessageSnapshot>,
    val toolDetails: List<SubConversationToolDetail>,
    val omittedEarlierMessages: Int,
    val hasMoreAfter: Boolean,
)

internal fun sliceSubConversationMessages(
    dialogue: List<UIMessage>,
    offset: Int? = null,
    limit: Int = 5,
    roles: Set<MessageRole>? = null,
    include: Set<String> = DEFAULT_SUB_CONVERSATION_READ_INCLUDE,
    toolCallIds: Set<String>? = null,
): SubConversationSliceOutcome {
    val safeLimit = limit.coerceIn(1, 50)

    // 读取不做任何截断：要读多少由调用方用 limit / roles / include / tool_call_ids 自己控制
    fun extractToolOutputText(parts: List<UIMessagePart>): String? = subConversationToolOutputText(parts)

    if (!toolCallIds.isNullOrEmpty()) {
        val details = buildList {
            dialogue.forEachIndexed { position, msg ->
                msg.parts.forEach { part ->
                    when (part) {
                        is UIMessagePart.Tool -> if (part.toolCallId in toolCallIds) {
                            add(
                                SubConversationToolDetail(
                                    toolCallId = part.toolCallId,
                                    messagePosition = position,
                                    toolName = part.toolName,
                                    isExecuted = part.isExecuted,
                                    isPendingApproval = part.isPending,
                                    approvalState = me.rerere.rikkahub.data.ai.tools.formatApprovalState(part.approvalState),
                                    input = part.input,
                                    output = extractToolOutputText(part.output),
                                )
                            )
                        }

                        is UIMessagePart.ServerTool -> if (part.toolCallId in toolCallIds) {
                            val inputRaw = part.input?.toString().orEmpty()
                            val outputRaw = part.output?.toString()
                            add(
                                SubConversationToolDetail(
                                    toolCallId = part.toolCallId,
                                    messagePosition = position,
                                    toolName = part.toolName,
                                    isExecuted = part.isFinished,
                                    isPendingApproval = false,
                                    approvalState = part.status.name.lowercase(),
                                    input = inputRaw,
                                    output = outputRaw,
                                )
                            )
                        }

                        else -> Unit
                    }
                }
            }
        }
        return SubConversationSliceOutcome(
            snapshots = emptyList(),
            toolDetails = details,
            omittedEarlierMessages = 0,
            hasMoreAfter = false,
        )
    }

    val indexed = dialogue.mapIndexed { idx, msg -> idx to msg }
        .let { list ->
            if (roles.isNullOrEmpty()) list else list.filter { (_, msg) -> msg.role in roles }
        }

    val selected = if (offset == null) {
        indexed.takeLast(safeLimit)
    } else {
        val start = offset.coerceAtLeast(0)
        indexed.filter { (pos, _) -> pos >= start }.take(safeLimit)
    }

    val includeText = "text" in include
    val includeReasoning = "reasoning" in include
    val includeToolSummary = "tool_summary" in include
    val includeToolInput = "tool_input" in include
    val includeToolOutput = "tool_output" in include
    val includeTools = includeToolSummary || includeToolInput || includeToolOutput
    val includeAttachments = "attachments" in include
    val includeUsage = "usage" in include

    val snapshots = selected.map { (pos, msg) ->
        val rawText = if (includeText) msg.toText() else ""
        val reasoningText = if (includeReasoning) {
            val combined = msg.parts.filterIsInstance<UIMessagePart.Reasoning>()
                .joinToString("\n\n") { it.reasoning }
                .trim()
            combined.ifEmpty { null }
        } else {
            null
        }
        val toolSteps = if (includeTools) {
            msg.getTools().map { tool ->
                val fullIn = if (includeToolInput) tool.input else null
                val outTxt = if (includeToolOutput) extractToolOutputText(tool.output) else null
                SubConversationStepSummary(
                    toolCallId = tool.toolCallId,
                    toolName = tool.toolName,
                    inputPreview = tool.input.replace("\n", " ").take(120),
                    isExecuted = tool.isExecuted,
                    isPendingApproval = tool.isPending,
                    fullInput = fullIn,
                    outputText = outTxt,
                    approvalState = if (includeToolInput || includeToolOutput) {
                        me.rerere.rikkahub.data.ai.tools.formatApprovalState(tool.approvalState)
                    } else {
                        null
                    },
                )
            }
        } else {
            emptyList()
        }
        val attachments = if (includeAttachments) {
            msg.parts.mapNotNull { part ->
                when (part) {
                    is UIMessagePart.Image -> SubConversationAttachmentSummary(
                        type = "image",
                        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
                    )
                    is UIMessagePart.Video -> SubConversationAttachmentSummary(
                        type = "video",
                        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
                    )
                    is UIMessagePart.Audio -> SubConversationAttachmentSummary(
                        type = "audio",
                        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
                    )
                    is UIMessagePart.Document -> SubConversationAttachmentSummary(
                        type = "document",
                        name = part.fileName,
                        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
                    )
                    else -> null
                }
            }
        } else {
            emptyList()
        }
        SubConversationMessageSnapshot(
            position = pos,
            role = msg.role.name,
            text = rawText,
            hasText = includeText,
            reasoning = reasoningText,
            toolSteps = toolSteps,
            attachments = attachments,
            usage = if (includeUsage) msg.usage else null,
        )
    }

    val firstPos = snapshots.firstOrNull()?.position
    val lastPos = snapshots.lastOrNull()?.position
    val omittedEarlier = firstPos ?: 0
    val hasMoreAfter = lastPos != null && lastPos < dialogue.lastIndex

    return SubConversationSliceOutcome(
        snapshots = snapshots,
        toolDetails = emptyList(),
        omittedEarlierMessages = omittedEarlier,
        hasMoreAfter = hasMoreAfter,
    )
}

private fun subConversationToolOutputText(parts: List<UIMessagePart>): String? {
    if (parts.isEmpty()) return null
    return parts.joinToString("\n") { p ->
        when (p) {
            is UIMessagePart.Text -> p.text
            is UIMessagePart.Image -> "[image: ${me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(p.url)}]"
            is UIMessagePart.Document -> "[document: ${p.fileName} (${p.mime})]"
            is UIMessagePart.Audio -> "[audio: ${me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(p.url)}]"
            is UIMessagePart.Video -> "[video: ${me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(p.url)}]"
            else -> p.toString()
        }
    }
}

private fun subConversationAttachmentOf(part: UIMessagePart): SubConversationAttachmentSummary? = when (part) {
    is UIMessagePart.Image -> SubConversationAttachmentSummary(
        type = "image",
        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
    )
    is UIMessagePart.Video -> SubConversationAttachmentSummary(
        type = "video",
        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
    )
    is UIMessagePart.Audio -> SubConversationAttachmentSummary(
        type = "audio",
        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
    )
    is UIMessagePart.Document -> SubConversationAttachmentSummary(
        type = "document",
        name = part.fileName,
        url = me.rerere.rikkahub.data.ai.tools.sanitizeBlobString(part.url),
    )
    else -> null
}

/**
 * 子代理对话时间线上的一步。子代理一整轮（含全部工具调用）是同一条助手消息，按消息读取选不到想要的范围，
 * 所以 `conversation_read` 以「步」为单位：一条用户消息、一段助手正文、一次工具调用各算一步。
 */
data class SubConversationStep(
    /** 从对话开头数起的固定编号（1 起）。新步骤只会加在末尾，已有编号不变，也不受筛选与 include 影响。 */
    val step: Int,
    /** 所属消息在对话中的位置（0 起） */
    val messagePosition: Int,
    val role: String,
    /** "user" | "text" | "tool" | "reasoning" | "attachments"（后两种仅当思考 / 媒体后面还没有正文或工具时出现） */
    val type: String,
    val text: String? = null,
    /** 紧挨在这一步之前的思考内容 */
    val reasoning: String? = null,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolInput: String? = null,
    val toolOutput: String? = null,
    val approvalState: String? = null,
    val isExecuted: Boolean? = null,
    val isPendingApproval: Boolean = false,
    /** 工具真正开始 / 结束执行的时间；没有结果时用它区分「没启动」和「启动了但结果没落地」 */
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val attachments: List<SubConversationAttachmentSummary> = emptyList(),
    /** 所属助手消息的用量，挂在该消息的最后一步上 */
    val usage: me.rerere.ai.core.TokenUsage? = null,
)

internal data class SubConversationStepSlice(
    val steps: List<SubConversationStep>,
    val totalSteps: Int,
    /** 往前翻一页时直接传给 offset 的固定编号；前面没有更多时为空 */
    val prevOffset: Int?,
    /** 往后翻一页时直接传给 offset 的固定编号；后面没有更多时为空 */
    val nextOffset: Int?,
)

data class SubConversationStepReadResult(
    val conversationId: Uuid,
    val title: String,
    val status: String,
    val processingStatus: String?,
    val totalMessages: Int,
    val totalSteps: Int,
    val steps: List<SubConversationStep>,
    val prevOffset: Int?,
    val nextOffset: Int?,
    val pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
    val assistantId: Uuid? = null,
    val assistantName: String? = null,
    val modelName: String? = null,
    /** 本轮子代理留给主代理的记录；只在默认读取（不指定 offset / tool_call_ids）时带上 */
    val notes: List<SubConversationNote> = emptyList(),
)

/**
 * 把对话摊成按时间排的完整步骤序列（思考、附件、用量都带上，由 [sliceSubConversationSteps] 按需裁掉）。
 * 编号只由消息结构决定：思考与媒体不单独占号，而是挂到它后面那一步上；后面还没有正文或工具时暂时自成一步，
 * 等后续内容到来时由后者沿用同一个编号。
 */
internal fun countSubConversationStepsInMessage(msg: UIMessage): Int {
    if (msg.role == MessageRole.USER) {
        val hasText = msg.parts.any { part ->
            when (part) {
                is UIMessagePart.Text -> part.text.isNotBlank()
                is UIMessagePart.Tool -> part.displayText()?.isNotBlank() == true
                else -> false
            }
        }
        val hasAttachment = msg.parts.any { subConversationAttachmentOf(it) != null }
        return if (hasText || hasAttachment) 1 else 0
    }

    var count = 0
    var hasPendingNonBlankText = false
    var hasPendingReasoning = false
    var hasPendingAttachments = false

    fun flushText() {
        if (hasPendingNonBlankText) {
            count++
            hasPendingReasoning = false
            hasPendingAttachments = false
        }
        hasPendingNonBlankText = false
    }

    for (part in msg.parts) {
        when (part) {
            is UIMessagePart.Text -> {
                if (part.text.isNotEmpty() && part.text.isNotBlank()) {
                    hasPendingNonBlankText = true
                }
            }

            is UIMessagePart.Reasoning -> {
                flushText()
                if (part.reasoning.isNotBlank()) {
                    hasPendingReasoning = true
                }
            }

            is UIMessagePart.Tool,
            is UIMessagePart.ServerTool -> {
                flushText()
                count++
                hasPendingReasoning = false
                hasPendingAttachments = false
            }

            else -> if (subConversationAttachmentOf(part) != null) {
                flushText()
                hasPendingAttachments = true
            }
        }
    }
    flushText()
    if (hasPendingReasoning || hasPendingAttachments) {
        count++
    }
    return count
}

internal fun appendSubConversationStepsForMessage(
    out: MutableList<SubConversationStep>,
    position: Int,
    baseStepCount: Int,
    msg: UIMessage,
) {
    val role = msg.role.name
    var nextStepNo = baseStepCount + 1
    if (msg.role == MessageRole.USER) {
        val text = msg.toText()
        val attachments = msg.parts.mapNotNull(::subConversationAttachmentOf)
        if (text.isNotBlank() || attachments.isNotEmpty()) {
            out += SubConversationStep(
                step = nextStepNo,
                messagePosition = position,
                role = role,
                type = "user",
                text = text,
                attachments = attachments,
            )
        }
        return
    }

    val firstOutIdx = out.size
    val pendingText = StringBuilder()
    val pendingReasoning = StringBuilder()
    val pendingAttachments = ArrayList<SubConversationAttachmentSummary>()

    fun takeReasoning(): String? = pendingReasoning.toString().trim().ifEmpty { null }.also { pendingReasoning.clear() }
    fun takeAttachments(): List<SubConversationAttachmentSummary> =
        pendingAttachments.toList().also { pendingAttachments.clear() }

    fun flushText() {
        if (pendingText.isNotBlank()) {
            out += SubConversationStep(
                step = nextStepNo++,
                messagePosition = position,
                role = role,
                type = "text",
                text = pendingText.toString(),
                reasoning = takeReasoning(),
                attachments = takeAttachments(),
            )
        }
        pendingText.clear()
    }

    msg.parts.forEach { part ->
        when (part) {
            is UIMessagePart.Text -> if (part.text.isNotEmpty()) {
                if (pendingText.isNotEmpty()) pendingText.append('\n')
                pendingText.append(part.text)
            }

            is UIMessagePart.Reasoning -> {
                flushText()
                if (part.reasoning.isNotBlank()) {
                    if (pendingReasoning.isNotEmpty()) pendingReasoning.append("\n\n")
                    pendingReasoning.append(part.reasoning)
                }
            }

            is UIMessagePart.Tool -> {
                flushText()
                out += SubConversationStep(
                    step = nextStepNo++,
                    messagePosition = position,
                    role = role,
                    type = "tool",
                    reasoning = takeReasoning(),
                    toolCallId = part.toolCallId,
                    toolName = part.toolName,
                    toolInput = part.input,
                    toolOutput = subConversationToolOutputText(part.output),
                    approvalState = me.rerere.rikkahub.data.ai.tools.formatApprovalState(part.approvalState),
                    isExecuted = part.isExecuted,
                    isPendingApproval = part.isPending,
                    startedAt = part.startedAt?.toString(),
                    finishedAt = part.finishedAt?.toString(),
                    attachments = takeAttachments(),
                )
            }

            is UIMessagePart.ServerTool -> {
                flushText()
                out += SubConversationStep(
                    step = nextStepNo++,
                    messagePosition = position,
                    role = role,
                    type = "tool",
                    reasoning = takeReasoning(),
                    toolCallId = part.toolCallId,
                    toolName = part.toolName,
                    toolInput = part.input?.toString().orEmpty(),
                    toolOutput = part.output?.toString(),
                    approvalState = part.status.name.lowercase(),
                    isExecuted = part.isFinished,
                    attachments = takeAttachments(),
                )
            }

            else -> subConversationAttachmentOf(part)?.let { attachment ->
                flushText()
                pendingAttachments += attachment
            }
        }
    }
    flushText()
    if (pendingReasoning.isNotBlank() || pendingAttachments.isNotEmpty()) {
        val reasoning = takeReasoning()
        out += SubConversationStep(
            step = nextStepNo++,
            messagePosition = position,
            role = role,
            type = if (reasoning != null) "reasoning" else "attachments",
            reasoning = reasoning,
            attachments = takeAttachments(),
        )
    }
    val usage = msg.usage
    if (usage != null && out.size > firstOutIdx) {
        out[out.lastIndex] = out.last().copy(usage = usage)
    }
}

internal fun buildSubConversationSteps(dialogue: List<UIMessage>): List<SubConversationStep> {
    val steps = ArrayList<SubConversationStep>()
    dialogue.forEachIndexed { position, msg ->
        appendSubConversationStepsForMessage(
            out = steps,
            position = position,
            baseStepCount = steps.size,
            msg = msg,
        )
    }
    return steps
}

/**
 * 从步骤时间线里取一段：
 * - [offset] 为空：取最后 [limit] 步；正数：从该固定编号起往后取；负数：从末尾倒数第 |offset| 步起往后取；
 * - [toolCallIds] 非空：返回这些工具调用所在的全部步骤，不再套用 [offset] / [limit]；
 * - [include] 控制默认不带的附加内容：`reasoning` / `attachments` / `usage`。正文与工具调用的完整入参、返回始终带上。
 */
internal fun sliceSubConversationSteps(
    dialogue: List<UIMessage>,
    offset: Int? = null,
    limit: Int = 5,
    roles: Set<MessageRole>? = null,
    include: Set<String> = emptySet(),
    toolCallIds: Set<String>? = null,
): SubConversationStepSlice {
    val roleNames = roles?.mapTo(HashSet()) { it.name }
    val safeLimit = limit.coerceAtLeast(1)
    val includeReasoning = "reasoning" in include
    val includeAttachments = "attachments" in include
    val includeUsage = "usage" in include

    if (!toolCallIds.isNullOrEmpty()) {
        val matched = ArrayList<SubConversationStep>()
        var totalSteps = 0
        dialogue.forEachIndexed { position, msg ->
            val msgCount = countSubConversationStepsInMessage(msg)
            val roleMatch = roleNames.isNullOrEmpty() || msg.role.name in roleNames
            val hasRequestedTool = roleMatch && msg.parts.any { part ->
                (part is UIMessagePart.Tool && part.toolCallId in toolCallIds) ||
                    (part is UIMessagePart.ServerTool && part.toolCallId in toolCallIds)
            }
            if (hasRequestedTool) {
                val tmp = ArrayList<SubConversationStep>(msgCount)
                appendSubConversationStepsForMessage(tmp, position, totalSteps, msg)
                for (step in tmp) {
                    if (step.toolCallId in toolCallIds) {
                        matched += step.copy(
                            reasoning = if (includeReasoning) step.reasoning else null,
                            attachments = if (includeAttachments) step.attachments else emptyList(),
                            usage = if (includeUsage) step.usage else null,
                        )
                    }
                }
            }
            totalSteps += msgCount
        }
        return SubConversationStepSlice(
            steps = matched,
            totalSteps = totalSteps,
            prevOffset = null,
            nextOffset = null,
        )
    }

    // 轻量第一遍：仅计算每条消息产出的步数与起止编号，不拼接历史正文或大工具输出字符串
    val msgBaseStep = IntArray(dialogue.size)
    val msgStepCount = IntArray(dialogue.size)
    var totalSteps = 0
    var filteredStepNumbers: IntArray? = null
    var filteredCount = 0

    if (roleNames.isNullOrEmpty()) {
        for (i in dialogue.indices) {
            msgBaseStep[i] = totalSteps
            val c = countSubConversationStepsInMessage(dialogue[i])
            msgStepCount[i] = c
            totalSteps += c
        }
        filteredCount = totalSteps
    } else {
        val stepBuf = ArrayList<Int>(dialogue.size * 2)
        for (i in dialogue.indices) {
            msgBaseStep[i] = totalSteps
            val c = countSubConversationStepsInMessage(dialogue[i])
            msgStepCount[i] = c
            if (c > 0 && dialogue[i].role.name in roleNames) {
                for (k in 1..c) {
                    stepBuf.add(totalSteps + k)
                }
            }
            totalSteps += c
        }
        filteredStepNumbers = stepBuf.toIntArray()
        filteredCount = filteredStepNumbers.size
    }

    fun filteredStepAt(idx: Int): Int =
        filteredStepNumbers?.get(idx) ?: (idx + 1)

    val startIdx = when {
        offset == null -> (filteredCount - safeLimit).coerceAtLeast(0)
        offset < 0 -> (filteredCount + offset).coerceAtLeast(0)
        else -> {
            if (filteredStepNumbers == null) {
                (offset - 1).coerceIn(0, filteredCount)
            } else {
                var found = filteredCount
                for (idx in 0 until filteredCount) {
                    if (filteredStepNumbers[idx] >= offset) {
                        found = idx
                        break
                    }
                }
                found
            }
        }
    }
    val endIdx = (startIdx + safeLimit).coerceAtMost(filteredCount)

    val selected = if (startIdx >= endIdx) {
        emptyList()
    } else {
        val minStepNo = filteredStepAt(startIdx)
        val maxStepNo = filteredStepAt(endIdx - 1)
        val wantedSteps = if (filteredStepNumbers != null) {
            HashSet<Int>(endIdx - startIdx).apply {
                for (idx in startIdx until endIdx) add(filteredStepNumbers[idx])
            }
        } else {
            null
        }
        val out = ArrayList<SubConversationStep>(endIdx - startIdx)
        for (i in dialogue.indices) {
            val c = msgStepCount[i]
            if (c <= 0) continue
            val firstStep = msgBaseStep[i] + 1
            val lastStep = msgBaseStep[i] + c
            if (lastStep < minStepNo) continue
            if (firstStep > maxStepNo) break
            if (!roleNames.isNullOrEmpty() && dialogue[i].role.name !in roleNames) continue
            val tmp = ArrayList<SubConversationStep>(c)
            appendSubConversationStepsForMessage(tmp, i, msgBaseStep[i], dialogue[i])
            for (step in tmp) {
                val inWindow = if (wantedSteps != null) {
                    step.step in wantedSteps
                } else {
                    step.step in minStepNo..maxStepNo
                }
                if (inWindow) {
                    out += step.copy(
                        reasoning = if (includeReasoning) step.reasoning else null,
                        attachments = if (includeAttachments) step.attachments else emptyList(),
                        usage = if (includeUsage) step.usage else null,
                    )
                }
            }
        }
        out
    }

    return SubConversationStepSlice(
        steps = selected,
        totalSteps = totalSteps,
        prevOffset = if (startIdx > 0) filteredStepAt((startIdx - safeLimit).coerceAtLeast(0)) else null,
        nextOffset = if (endIdx < filteredCount) filteredStepAt(endIdx) else null,
    )
}

/**
 * 「状态 + 最后一步」里的最后一步：只在最近一条用户消息之后的助手步骤里取，避免把上一轮的内容或主代理自己发的任务当成进展。
 * [allowToolDetails] 为假（主代理没有免审批的「查看状态」权限）时只取最后一段正文，不暴露工具调用。
 * 思考、附件、用量不带，要看用 `conversation_read`。
 */
internal fun lastSubConversationStep(
    steps: List<SubConversationStep>,
    allowToolDetails: Boolean,
): SubConversationStep? {
    val turn = steps.subList(steps.indexOfLast { it.type == "user" } + 1, steps.size)
    val picked = if (allowToolDetails) {
        turn.lastOrNull { it.type == "text" || it.type == "tool" }
    } else {
        turn.lastOrNull { it.type == "text" }
    }
    return picked?.copy(reasoning = null, attachments = emptyList(), usage = null)
}

/** 已经有结果的工具调用次数。`conversation_wait` 的步数按它的增量算：子代理一次并行调 3 个工具算 3 步。 */
internal fun countFinishedToolCalls(dialogue: List<UIMessage>): Int =
    dialogue.sumOf { it.finishedToolCountCached() }

/** 后台完成通知与 `conversation_send` 同步返回里带的正文段数、文件清单条数上限 */
internal const val SUB_AGENT_DIGEST_TEXT_SEGMENTS = 3
internal const val SUB_AGENT_DIGEST_MAX_FILES = 30
/** 子代理的后代（嵌套子代理）全部停下后，等它被完成通知唤醒开新一轮的宽限时间；超过这个时间它还没动，就按「已结束」出报告 */
private const val SUB_AGENT_DESCENDANT_QUIET_GRACE_MS = 1_500L

/** 复制自己为子代理时，挂在第一条主代理 user 消息上的系统通知（只在派发那一次出现）。 */
internal const val SELF_FORK_SYSTEM_NOTE =
    "【系统通知】本次会话已停用子代理派发与指挥功能（无法再创建或操控子代理）。"

/** 复制自己为子代理的会话标题统一带 [Fork] 前缀，列表里会自动再加 🤖。 */
internal fun String.withForkPrefix(): String = if (startsWith("[Fork]")) this else "[Fork] $this"

private val SUB_AGENT_FILE_WRITE_TOOLS = setOf("workspace_write_file", "workspace_edit_file")

/**
 * 只挂在子代理会话里的工具：子代理用它给主代理留一条记录（中途的发现、偏离指示的决定、需要主代理确认的事等）。
 * 记录就是这次工具调用本身，随本轮的结果一起交给主代理（后台完成通知、`conversation_send` 同步返回、
 * `conversation_wait`、`conversation_read` 默认读取），不会打断或唤醒主代理。
 * 名字以 `conversation_` 开头，入参因此不会把密钥代名词展开成真值（见 SecretKeySanitizer.shouldExpandToolInput）。
 */
const val SUB_AGENT_REPORT_TOOL_NAME = "conversation_report"

/** 子代理用 [SUB_AGENT_REPORT_TOOL_NAME] 留给主代理的一条记录。[step] 与 `conversation_read` 的步骤编号一致。 */
data class SubConversationNote(
    val step: Int,
    val text: String,
)

/** 从步骤里挑出成功记下的留言（原文，不截断）。 */
internal fun subConversationNotesOf(steps: List<SubConversationStep>): List<SubConversationNote> =
    steps.mapNotNull { step ->
        if (step.type != "tool" || step.toolName != SUB_AGENT_REPORT_TOOL_NAME) return@mapNotNull null
        // 只认工具确实记下的：被拒绝、报错（如内容为空）、还没执行的调用不算
        val recorded = runCatching {
            me.rerere.rikkahub.utils.JsonInstant.parseToJsonElement(step.toolOutput.orEmpty())
                .jsonObject["recorded"]?.jsonPrimitive?.contentOrNull == "true"
        }.getOrDefault(false)
        if (!recorded) return@mapNotNull null
        val text = runCatching {
            me.rerere.rikkahub.utils.JsonInstant.parseToJsonElement(step.toolInput.orEmpty())
                .jsonObject["message"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.trim()
        if (text.isNullOrEmpty()) null else SubConversationNote(step = step.step, text = text)
    }

/** 本轮（最近一条用户消息之后）的留言，供 `conversation_wait` 与 `conversation_read` 默认读取使用。 */
internal fun currentTurnSubConversationNotes(dialogue: List<UIMessage>): List<SubConversationNote> {
    val lastUser = dialogue.indexOfLast { it.role == MessageRole.USER }
    return subConversationNotesOf(buildSubConversationSteps(dialogue).filter { it.messagePosition > lastUser })
}

/**
 * 子代理最近一轮（最近一条用户消息之后）的概要，供后台完成通知与 `conversation_send` 同步返回使用。
 * 过程细节不在这里，要看用 `conversation_read`。
 */
internal data class SubConversationTurnDigest(
    /** 本轮最后几段正文（时间正序）。被工具调用或思考隔开的正文各算一段 */
    val textSegments: List<String>,
    /** 本轮总共有几段正文 */
    val totalTextSegments: Int,
    /** 本轮发起的工具调用总数（不含给主代理留言的 [SUB_AGENT_REPORT_TOOL_NAME]） */
    val toolCallCount: Int,
    /**
     * 本轮经 `workspace_write_file` / `workspace_edit_file` 成功写入或编辑的文件，按首次出现的顺序去重。
     * 命令行（`workspace_shell` / `workspace_terminal`）里改的文件没有记录，不在其中。
     */
    val changedFiles: List<String>,
    /** 本轮子代理留给主代理的记录 */
    val notes: List<SubConversationNote> = emptyList(),
    /** 本轮最后一次工具调用（完整入参与返回，不含留言工具）。本轮没有任何正文时用它顶替正文 */
    val lastToolCall: SubConversationStep? = null,
) {
    val text: String? get() = textSegments.joinToString("\n\n").ifBlank { null }
}

internal fun buildSubConversationTurnDigest(
    messages: List<UIMessage>,
    maxTextSegments: Int = SUB_AGENT_DIGEST_TEXT_SEGMENTS,
): SubConversationTurnDigest {
    val dialogue = messages.filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
    val lastUser = dialogue.indexOfLast { it.role == MessageRole.USER }
    val turn = dialogue.subList(lastUser + 1, dialogue.size)
    val turnSteps = buildSubConversationSteps(dialogue).filter { it.messagePosition > lastUser }

    val segments = ArrayList<String>()
    val pending = StringBuilder()
    fun appendText(text: String) {
        if (text.isEmpty()) return
        if (pending.isNotEmpty()) pending.append('\n')
        pending.append(text)
    }
    fun flush() {
        val text = pending.toString().trim()
        if (text.isNotEmpty()) segments += text
        pending.clear()
    }

    var toolCallCount = 0
    val changedFiles = LinkedHashSet<String>()
    turn.forEach { msg ->
        msg.parts.forEach { part ->
            when (part) {
                is UIMessagePart.Text -> appendText(part.text)
                is UIMessagePart.Tool -> {
                    if (part.toolName != SUB_AGENT_REPORT_TOOL_NAME) toolCallCount++
                    // 声明为正文显示的工具调用（插件 / MCP 显示声明）按正文算，与 UIMessage.toText 一致
                    val shownAsText = part.displayText()?.takeIf { it.isNotBlank() }
                    if (shownAsText != null) appendText(shownAsText) else flush()
                    if (part.toolName in SUB_AGENT_FILE_WRITE_TOOLS) {
                        writtenFilePathOf(part)?.let(changedFiles::add)
                    }
                }
                is UIMessagePart.ServerTool -> {
                    toolCallCount++
                    flush()
                }
                else -> flush()
            }
        }
        flush()
    }

    return SubConversationTurnDigest(
        textSegments = segments.takeLast(maxTextSegments.coerceAtLeast(1)),
        totalTextSegments = segments.size,
        toolCallCount = toolCallCount,
        changedFiles = changedFiles.toList(),
        notes = subConversationNotesOf(turnSteps),
        lastToolCall = turnSteps
            .lastOrNull { it.type == "tool" && it.toolName != SUB_AGENT_REPORT_TOOL_NAME }
            ?.copy(reasoning = null, attachments = emptyList(), usage = null),
    )
}

/** 文件工具成功时返回的 JSON 里带 `path`；报错、被拒绝、被取消的调用没有，不算改过文件。 */
private fun writtenFilePathOf(tool: UIMessagePart.Tool): String? {
    val outputText = tool.output.firstNotNullOfOrNull { (it as? UIMessagePart.Text)?.text } ?: return null
    return runCatching {
        me.rerere.rikkahub.utils.JsonInstant.parseToJsonElement(outputText).jsonObject["path"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

/** 子代理的粗粒度三值状态，见 [ChatService.subAgentState]。 */
enum class SubAgentState { Active, Failed, Done }

/** 后台完成通知里一个子代理的内容。 */
internal data class CompletedSubAgentReport(
    val childId: Uuid,
    val logicalId: String,
    val title: String,
    val assistantName: String?,
    val modelName: String?,
    val status: String, // "completed" | "waiting_approval" | "failed" | "interrupted_by_user" | "interrupted_by_agent" | "incomplete"
    /** 本轮最后几段正文；没有正文时是对应状态的说明文字 */
    val reply: String,
    val totalTextSegments: Int = 0,
    val includedTextSegments: Int = 0,
    val toolCallCount: Int = 0,
    val changedFiles: List<String> = emptyList(),
    val notes: List<SubConversationNote> = emptyList(),
    val lastToolCall: SubConversationStep? = null,
    val pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
    val allowInspect: Boolean,
    /** 能否带工具调用的入参与返回：与 `conversation_wait` 相同，需要免审批的「查看状态」权限 */
    val allowToolDetails: Boolean = allowInspect,
)

/** 用比内容里最长的一串反引号更长的围栏包住原文，内容本身带代码块时也不会提前闭合。 */
private fun StringBuilder.appendFenced(text: String) {
    val longestRun = Regex("`+").findAll(text).maxOfOrNull { it.value.length } ?: 0
    val fence = "`".repeat(maxOf(3, longestRun + 1))
    appendLine(fence)
    appendLine(text.trimEnd('\n'))
    appendLine(fence)
}

/**
 * 发给主代理的后台子代理通知正文。界面（`ChatMessageSubAgentNotification`）依赖其中三处写法，不要改：
 * 开头的 [SUB_AGENT_NOTIFICATION_HEADER] / [SUB_AGENT_INTERRUPT_NOTIFICATION_HEADER]、
 * 每个子代理的 "### Sub-Agent `编号`" 标题、以及 "- Status: 状态" 行的开头。
 */
internal fun formatSubAgentNotification(reports: List<CompletedSubAgentReport>): String {
    val hasInterruptOrError = reports.any { it.status != "completed" }
    return buildString {
        if (hasInterruptOrError) {
            appendLine(SUB_AGENT_INTERRUPT_NOTIFICATION_HEADER)
            appendLine("The following background sub-agent task(s) spawned by this conversation have completed or paused due to an interruption/approval request:")
        } else {
            appendLine(SUB_AGENT_NOTIFICATION_HEADER)
            appendLine("The following background sub-agent task(s) spawned by this conversation have finished execution:")
        }
        reports.forEach { r ->
            appendLine()
            append("### Sub-Agent `").append(r.logicalId).append("`: ").append(r.title)
            if (!r.assistantName.isNullOrBlank()) {
                append(" (Assistant: ").append(r.assistantName)
                if (r.allowInspect && !r.modelName.isNullOrBlank()) {
                    append(", Model: ").append(r.modelName)
                }
                append(")")
            }
            appendLine()
            append("- Status: ").append(r.status)
            // 工具调用只报总数（属于「查看状态」权限）；过程要看用 conversation_read
            if (r.allowInspect) {
                append(" · ").append(r.toolCallCount).append(if (r.toolCallCount == 1) " tool call" else " tool calls")
            }
            appendLine()
            if (r.pendingApprovalTools.isNotEmpty()) {
                appendLine("- Pending Tool Approval(s) (Call `conversation_approve` with `conversation_id=\"${r.logicalId}\"` and `approved=true/false` to approve or deny):")
                r.pendingApprovalTools.forEach { pt ->
                    appendLine("  - tool_call_id: `${pt.toolCallId}` | tool: `${pt.toolName}` | input: `${pt.input.replace("\n", " ").take(400)}`")
                }
            }
            if (r.totalTextSegments > r.includedTextSegments && r.includedTextSegments > 0) {
                appendLine("- Output / Message (last ${r.includedTextSegments} of ${r.totalTextSegments} text segments from this turn):")
            } else {
                appendLine("- Output / Message:")
            }
            appendLine(r.reply.trim())
            // 本轮一段正文都没有：带上最后一次工具调用（完整入参与返回，不截断），让主代理知道停在哪。
            // 等主代理审批时上面已经列出待审批的调用，不重复
            val lastTool = r.lastToolCall
            if (r.includedTextSegments == 0 && r.status != "waiting_approval" && r.allowToolDetails && lastTool != null) {
                appendLine()
                appendLine("- Last tool call (the sub-agent wrote no text this turn; step ${lastTool.step}): `${lastTool.toolName.orEmpty()}`")
                appendLine("Input:")
                appendFenced(lastTool.toolInput.orEmpty())
                val output = lastTool.toolOutput
                if (output == null) {
                    appendLine("Output: (none, the call did not finish)")
                } else {
                    appendLine("Output:")
                    appendFenced(output)
                }
            }
            if (r.notes.isNotEmpty()) {
                appendLine()
                appendLine("- Important notes marked during this turn (${r.notes.size}):")
                r.notes.forEach { note ->
                    appendLine("[step ${note.step}] ${note.text}")
                }
            }
            if (r.allowInspect && r.changedFiles.isNotEmpty()) {
                appendLine()
                appendLine("- Files written/edited via file tools (${r.changedFiles.size}):")
                r.changedFiles.take(SUB_AGENT_DIGEST_MAX_FILES).forEach { path ->
                    appendLine("  - `$path`")
                }
                val more = r.changedFiles.size - SUB_AGENT_DIGEST_MAX_FILES
                if (more > 0) appendLine("  - ... and $more more")
            }
        }
    }.trim()
}

/**
 * `conversation_wait` 是否该返回、为什么返回；还该继续等时返回 null。等一个与等一批是同一套规则：
 * - "all_settled"：等的子代理都不在运行了；
 * - "needs_attention"：其中有一个需要主代理处理（等主代理审批 / 失败 / 被用户中断），不必等其他的；
 * - "any_settled"：仅 [returnOnAny] 为真时——开始等待时还在运行的子代理里，有一个不在运行了（跑完或停下），不必等其他的。
 *   开始等待时就已经停下的不算，否则带着一个已结束的子代理反复调用会每次都立即返回；
 * - "steps_reached"：其中任意一个从开始等待起新完成的工具调用数达到 [steps]；
 * - "timeout"：到时间了。
 */
internal fun subConversationWaitReturnReason(
    statuses: List<String>,
    newToolCalls: List<Int>,
    steps: Int?,
    timedOut: Boolean,
    returnOnAny: Boolean = false,
    wasRunningAtStart: List<Boolean> = emptyList(),
): String? = when {
    statuses.none { it == "running" } -> "all_settled"
    statuses.any {
        it == "waiting_approval" || it == "failed" || it == "interrupted_by_user" ||
            it == "interrupted_by_agent" || it == "incomplete"
    } -> "needs_attention"
    returnOnAny && statuses.indices.any { i ->
        wasRunningAtStart.getOrElse(i) { false } && statuses[i] != "running"
    } -> "any_settled"
    steps != null && newToolCalls.any { it >= steps } -> "steps_reached"
    timedOut -> "timeout"
    else -> null
}

/** 子代理在 `conversation_wait` 返回那一刻的状态与最后一步。 */
data class SubConversationOutcome(
    val conversationId: Uuid,
    val title: String,
    /** "running" | "completed" | "waiting_approval" | "waiting_user_approval" | "failed" | "interrupted_by_user" | "paused" */
    val status: String,
    val processingStatus: String?,
    val totalSteps: Int,
    /** 从开始等待起新完成的工具调用数 */
    val newToolCalls: Int,
    val lastStep: SubConversationStep?,
    val pendingApprovalTools: List<SubConversationPendingToolInfo> = emptyList(),
    val assistantName: String? = null,
    val modelName: String? = null,
    /** 本轮子代理留给主代理的记录 */
    val notes: List<SubConversationNote> = emptyList(),
)

data class SubConversationWaitResult(
    val reason: String,
    val elapsedMs: Long,
    val outcomes: List<SubConversationOutcome>,
)

private val inputTransformers by lazy {
    listOf(
        TimeReminderTransformer,
        RegexInputTransformer,
        PromptInjectionTransformer,
        PlaceholderTransformer,
        DocumentAsPromptTransformer,
        OcrTransformer,
    )
}

private val outputTransformers by lazy {
    listOf(
        ThinkTagTransformer,
        Base64ImageToLocalFileTransformer,
        RegexOutputTransformer,
    )
}

class ChatService(
    private val context: Application,
    private val appScope: AppScope,
    private val appEventBus: AppEventBus,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val memoryRepository: MemoryRepository,
    private val generationLoop: GenerationLoop,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val translationHandler: TranslationHandler,
    private val templateTransformer: TemplateTransformer,
    private val providerManager: ProviderManager,
    private val chatToolFactory: ChatToolFactory,
    val mcpManager: McpManager,
    private val filesManager: FilesManager,
    private val workspaceRepository: WorkspaceRepository,
    private val pluginBridge: me.rerere.rikkahub.data.plugin.PluginBridge,
    private val folderRepository: FolderRepository,
) {
    // workspace 系统提示注入 (依赖 workspaceRepository, 故在类内构造)
    private val workspaceReminderTransformer = WorkspaceReminderTransformer(workspaceRepository)

    private val sessionManager = ConversationSessionManager(
        scope = appScope,
        createInitialConversation = { id ->
            // 仅作为尚未加载/尚未落库会话的占位对象，必须标为 newConversation = true，
            // 防止在空闲回收后被后台唤醒或误读时，带着当前 UI 助手的 assistantId 覆写数据库中的真会话。
            Conversation.ofId(
                id = id,
                assistantId = settingsStore.settingsFlow.value.getCurrentAssistant().id,
                newConversation = true,
            )
        },
        onGenerationFinished = ::onSessionGenerationFinished,
        onSessionRemoved = memoryConsolidationScheduler::onConversationLeft,
    )

    // 错误状态
    private val _errors = MutableStateFlow<List<ChatError>>(emptyList())
    val errors: StateFlow<List<ChatError>> = _errors.asStateFlow()

    fun addError(
        error: Throwable,
        conversationId: Uuid? = null,
        title: String? = null,
        solution: ChatErrorSolution? = null,
    ) {
        if (error is CancellationException) return
        _errors.update {
            it + ChatError(title = title, error = error, conversationId = conversationId, solution = solution)
        }
    }

    fun dismissError(id: Uuid) {
        _errors.update { list -> list.filter { it.id != id } }
    }

    fun clearAllErrors() {
        _errors.value = emptyList()
    }

    // 生成完成流
    private val _generationDoneFlow = MutableSharedFlow<Uuid>()
    val generationDoneFlow: SharedFlow<Uuid> = _generationDoneFlow.asSharedFlow()

    // 子代理父子注册锁与并发限流池
    private val subAgentRegistrationMutex = Mutex()
    private val subAgentConcurrencyPool = SubAgentConcurrencyPool()

    // 后台子代理完成与中断自动通知状态机
    private val subAgentNotificationLock = Any()
    private val pendingBackgroundSubAgents = ConcurrentHashMap<Uuid, MutableSet<Uuid>>()
    private val unconsumedCompletedSubAgents = ConcurrentHashMap<Uuid, LinkedHashMap<Uuid, CompletedSubAgentReport>>()
    private val activeWaitingSubAgentReaders = ConcurrentHashMap<Uuid, AtomicInteger>()
    private val parentSubAgentNotifyJobs = ConcurrentHashMap<Uuid, Job>()
    private val subAgentWatchJobs = ConcurrentHashMap<Uuid, Job>()
    // stopGenerationNow 留在后台的收尾任务；该会话的下一轮开始前会先等它结束
    private val stopCleanupJobs = ConcurrentHashMap<Uuid, Job>()
    private val subAgentTurnErrors = ConcurrentHashMap<Uuid, String>()
    private val subAgentStoppedByUser = ConcurrentHashMap.newKeySet<Uuid>()
    // 主代理主动 conversation_stop / interrupt 掉的：状态上看是正常结束（idle），但这一支是被人为掐断的
    private val subAgentStoppedByAgent = ConcurrentHashMap.newKeySet<Uuid>()
    // 本轮因「单轮工具调用步数上限」没能继续调用工具：同样看起来是正常结束，但活没干完
    private val subAgentStepLimitHit = ConcurrentHashMap.newKeySet<Uuid>()
    private val subAgentStateSignal = MutableSharedFlow<Uuid>(extraBufferCapacity = 128)

    private fun notifySubAgentStateChanged(conversationId: Uuid) {
        subAgentStateSignal.tryEmit(conversationId)
    }

    init {
        // 监听各助手的子代理并发上限变化：用户调高并发数时，立刻唤醒正在排队的子代理
        appScope.launch {
            settingsStore.settingsFlow
                .map { s -> s.assistants.associate { it.id to it.subAgentMaxConcurrency.coerceAtLeast(1) } }
                .distinctUntilChanged()
                .collect {
                    subAgentConcurrencyPool.refreshAllWaitQueues { parentId ->
                        resolveParentSubAgentMaxConcurrency(parentId)
                    }
                }
        }
    }

    private suspend fun resolveParentSubAgentMaxConcurrency(parentId: Uuid): Int {
        val latestSettings = settingsStore.awaitLoaded()
        val parentConv = getOrLoadConversation(parentId)
        val parentAssistant = parentConv?.let { latestSettings.getStoredAssistantOf(it) }
            ?: latestSettings.getCurrentAssistant()
        return parentAssistant.subAgentMaxConcurrency.coerceAtLeast(1)
    }

    fun cleanup() = runCatching { sessionManager.cleanup() }

    private fun onSessionGenerationFinished(session: ConversationSession, cause: Throwable?) {
        // 取消只来自停止（已自行暂停）或删除，这里再暂停会盖掉停止后用户发送时恢复的队列
        if (cause != null && cause !is CancellationException) session.messageQueue.pause()
        if (session.state.value.currentMessages.any { message ->
                message.pendingToolsCached().isNotEmpty()
            }) {
            session.messageQueue.failReplyWaiters(context.getString(R.string.chat_page_voice_tool_approval))
        }
        notifySubAgentStateChanged(session.id)
        appScope.launch { dispatchNextQueuedMessage(session.id) }
    }

    // 保留 UI/Web 的入口，生命周期和状态查询统一交给 SessionManager。
    fun addConversationReference(conversationId: Uuid) {
        sessionManager.acquire(conversationId)
    }

    fun removeConversationReference(conversationId: Uuid) {
        sessionManager.release(conversationId)
    }

    fun getConversationFlow(conversationId: Uuid): StateFlow<Conversation> =
        sessionManager.getConversationFlow(conversationId)

    fun getGenerationJobStateFlow(conversationId: Uuid): Flow<Job?> =
        sessionManager.getGenerationJobStateFlow(conversationId)

    fun getProcessingStatusFlow(conversationId: Uuid): StateFlow<String?> =
        sessionManager.getProcessingStatusFlow(conversationId)

    fun getReplyMessageIdFlow(conversationId: Uuid): StateFlow<Uuid?> =
        sessionManager.getReplyMessageIdFlow(conversationId)

    fun getGenerationStartedAtFlow(conversationId: Uuid): StateFlow<Long?> =
        sessionManager.getGenerationStartedAtFlow(conversationId)

    fun getConversationJobs(): Flow<Map<Uuid, Job?>> = sessionManager.getConversationJobs()

    private fun launchGenerationJob(
        conversationId: Uuid,
        keepAliveInBackground: Boolean = true,
        block: suspend () -> Unit,
    ): Job {
        if (!keepAliveInBackground) {
            return appScope.launch(context = Dispatchers.Default, start = CoroutineStart.LAZY) { block() }
        }

        return appScope.launch(context = Dispatchers.Default, start = CoroutineStart.LAZY) {
            val generationId = Uuid.random()
            val foregroundStarted = ChatGenerationForegroundService.acquire(
                context = context,
                generationId = generationId,
                conversationId = conversationId,
            )
            try {
                block()
            } finally {
                if (foregroundStarted) {
                    ChatGenerationForegroundService.release(context, generationId)
                }
            }
        }
    }

    // ---- 初始化对话 ----

    suspend fun initializeConversation(conversationId: Uuid) {
        sessionManager.withSession(conversationId) { session ->
            ensureInitialized(session)
            settingsStore.selectAssistant(session.state.value.assistantId)
        }
    }

    private suspend fun ensureInitialized(session: ConversationSession) {
        if (session.isInitialized) return
        val loaded = loadConversation(session.id) ?: run {
            // 新建空白对话
            val assistant = settingsStore.awaitLoaded().getCurrentAssistant()
            Conversation.ofId(
                id = session.id,
                assistantId = assistant.id,
                newConversation = true
            )
        }
        session.initialize { loaded }
        // 库里那份就是刚读出来的这份：记下引用，之后的保存只写变化的那部分
        session.persistedNodes = loaded.messageNodes
    }

    // 引入会话配置之前创建的会话没有固定配置，加载时按助手当前的值补上，之后不再随助手变化。
    // 同时对进程异常退出/划掉后台后遗留的半截未决状态做冷启动恢复，保留所有已完成的连续工具调用步骤。
    private suspend fun loadConversation(conversationId: Uuid): Conversation? {
        val raw = conversationRepo.getConversationById(conversationId) ?: return null
        val settings = settingsStore.awaitLoaded()
        // 冷启动恢复要遍历所有节点、纯 CPU；调用方可能是主线程（ChatVM 的 viewModelScope）
        val recovered = withContext(Dispatchers.Default) { recoverColdLoadedConversation(raw) }
        val bound = recovered.bindConfig(settings)
        if (recovered !== raw) {
            val persistable = withContext(Dispatchers.Default) { sanitizeBase64Images(bound) }
            // 只有被恢复改过的节点需要重写，前缀原样保留
            conversationRepo.updateConversation(
                persistable,
                commonUnchangedNodePrefix(raw.messageNodes, persistable.messageNodes),
            )
            return persistable
        }
        if (bound !== recovered) conversationRepo.updateConversationConfig(bound)
        return bound
    }

    /**
     * 安全获取会话（优先读内存中已初始化的活跃会话，否则从数据库加载），
     * 绝不触发 `getConversationFlow` 在找不到 ID 时自动向数据库插入默认助手空白会话的副作用。
     */
    suspend fun getOrLoadConversation(conversationId: Uuid): Conversation? {
        sessionManager.get(conversationId)
            ?.takeIf { it.isInitialized }
            ?.state?.value
            ?.let { return it }
        return loadConversation(conversationId)
    }

    /**
     * 静默把已存在的会话（如侧边栏树状子代理、顶栏胶囊或后台被唤醒的主对话）从数据库加载到内存 session，
     * 绝不切换当前全局选中的助手。
     */
    suspend fun ensureConversationLoaded(conversationId: Uuid) {
        val existingSession = sessionManager.get(conversationId)
        if (existingSession != null && existingSession.isInitialized) {
            return
        }
        val loaded = loadConversation(conversationId) ?: return
        val session = sessionManager.getOrCreate(conversationId)
        session.initialize { loaded }
        session.persistedNodes = loaded.messageNodes
    }

    /**
     * 批量获取子代理会话的轻量摘要（优先复用内存中已初始化的活跃 session，其余只查数据库元信息列，
     * 不反序列化 `nodes` 也不创建常驻 `ConversationSession`）。
     */
    suspend fun getSubConversationSummaries(ids: Collection<Uuid>): Map<Uuid, Conversation> {
        if (ids.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Uuid, Conversation>(ids.size)
        val missing = ArrayList<Uuid>()
        for (id in ids) {
            val active = sessionManager.get(id)?.takeIf { it.isInitialized }?.state?.value
            if (active != null) {
                result[id] = active
            } else {
                missing.add(id)
            }
        }
        if (missing.isNotEmpty()) {
            result.putAll(conversationRepo.getConversationSummariesByIds(missing))
        }
        return result
    }

    // ---- 发送消息 ----

    fun getMessageQueueFlow(conversationId: Uuid): StateFlow<MessageQueueState> =
        sessionManager.getMessageQueueFlow(conversationId)

    fun removeQueuedMessage(conversationId: Uuid, messageId: Uuid) {
        sessionManager.get(conversationId)?.messageQueue?.remove(messageId)?.let(::cleanupQueuedAttachments)
        dispatchNextQueuedMessage(conversationId)
    }

    fun beginEditQueuedMessage(conversationId: Uuid, messageId: Uuid): QueuedMessage? =
        sessionManager.get(conversationId)?.messageQueue?.beginEdit(messageId)

    fun finishEditQueuedMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>? = null
    ) {
        sessionManager.get(conversationId)?.messageQueue?.finishEdit(messageId, parts)
            ?.let(::cleanupQueuedAttachments)
        dispatchNextQueuedMessage(conversationId)
    }

    private fun cleanupQueuedAttachments(previous: QueuedMessage) {
        val candidates = previous.parts.localFileUrls()
        if (candidates.isEmpty()) return
        appScope.launch {
            try {
                // 未打开的会话及未选中的分支也可能引用同一附件。
                val persistedReferences =
                    candidates.filter { conversationRepo.hasFileReference(it) }.toSet()
                // 数据库查询挂起期间队列可能已推进，删除前重新读取内存引用。
                val currentSessions = sessionManager.snapshot()
                val unusedFiles = unreferencedQueuedAttachmentUrls(
                    previous = previous,
                    conversations = currentSessions.map { it.state.value },
                    pendingMessages = currentSessions.flatMap {
                        it.messageQueue.state.value.messages + listOfNotNull(it.submittingMessage)
                    },
                ) - persistedReferences
                if (unusedFiles.isNotEmpty()) {
                    filesManager.deleteChatFiles(unusedFiles.map { it.toUri() })
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // 无法确认引用时保留文件，避免误删。
                Log.w(TAG, "Failed to clean queued attachments", e)
            }
        }
    }

    fun resumeMessageQueue(conversationId: Uuid) {
        sessionManager.get(conversationId)?.messageQueue?.resume()
        dispatchNextQueuedMessage(conversationId)
    }

    fun sendMessage(conversationId: Uuid, content: List<UIMessagePart>, answer: Boolean = true) {
        if (content.isEmptyInputMessage()) return
        pluginBridge.emit("message.send", kotlinx.serialization.json.buildJsonObject {
            put("conversationId", conversationId.toString())
            put("text", content.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text })
            put("answer", answer)
        })
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            if (session.messageQueue.state.value.messages.isEmpty()) session.messageQueue.resume()
            session.messageQueue.enqueue(content, answer)
            dispatchNextQueuedMessage(conversationId)
        }
        notifySubAgentStateChanged(conversationId)
    }

    /** Enqueue immediately; the result belongs to this item even after edits or later turns. */
    fun enqueueVoiceMessage(conversationId: Uuid, text: String): Deferred<String?> {
        val session = sessionManager.getOrCreate(conversationId)
        val reply = CompletableDeferred<String?>()
        synchronized(session) {
            check(text.isNotBlank()) { context.getString(R.string.chat_page_voice_empty) }
            check(!session.messageQueue.state.value.paused || session.messageQueue.state.value.messages.isEmpty()) {
                context.getString(R.string.chat_page_voice_resume_queue)
            }
            check(session.state.value.currentMessages.none { message ->
                message.parts.any { it is UIMessagePart.Tool && it.isPending }
            }) { context.getString(R.string.chat_page_voice_tools_before_resume) }
            if (session.messageQueue.state.value.messages.isEmpty()) session.messageQueue.resume()
            session.messageQueue.enqueue(listOf(UIMessagePart.Text(text)), reply = reply)
            dispatchNextQueuedMessage(conversationId)
        }
        return reply
    }

    private fun dispatchNextQueuedMessage(conversationId: Uuid): Job? {
        val session = sessionManager.get(conversationId) ?: return null
        synchronized(session) {
            // A pending tool approval is still part of the current turn.
            if (session.getJob() != null || session.state.value.currentMessages.any { message ->
                    message.parts.any { it is UIMessagePart.Tool && it.isPending }
                }) return null
            val next = session.messageQueue.takeNext() ?: return null
            session.submittingMessage = next
            return sendQueuedMessage(session, next)
        }
    }

    private fun sendQueuedMessage(session: ConversationSession, queued: QueuedMessage): Job {
        val conversationId = session.id
        session.replyMessageId.value = null
        val content = queued.parts
        val answer = queued.answer
        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = answer,
        ) {
            try {
                // 上一轮若是被 stopGenerationNow 打断的，先等它的后台收尾结束，避免收尾与本轮互相覆写
                stopCleanupJobs[conversationId]?.join()
                // 必须先从数据库完成会话初始化，彻底隔离全局「当前助手」状态：
                // 防止空闲回收后后台唤醒（如子代理跑完回调主代理）拿到占位空壳，把原会话 assistantId 与历史覆写洗白。
                ensureInitialized(session)
                finishInterruptedPendingTools(conversationId)

                val currentConversation = session.state.value
                val settings = settingsStore.awaitLoaded()
                val assistant = settings.getAssistantById(currentConversation.assistantId)
                    ?: settings.getCurrentAssistant()
                val processedContent = preprocessUserInputParts(content, assistant, conversationId = conversationId)

                // 添加消息到列表
                val newConversation = currentConversation.copy(
                    messageNodes = currentConversation.messageNodes + UIMessage(
                        role = MessageRole.USER,
                        parts = processedContent,
                    ).toMessageNode(),
                )
                saveConversation(conversationId, newConversation)
                session.submittingMessage = null

                // 开始补全
                if (answer) {
                    handleMessageComplete(conversationId)
                }

                queued.reply?.completeWith(runCatching {
                    val realTurnError = subAgentTurnErrors[conversationId]
                    if (realTurnError != null) {
                        error(realTurnError)
                    }
                    val messages = session.state.value.currentMessages
                    val isSubConv = session.state.value.config?.parentConversationId != null
                    if (!isSubConv) {
                        check(!session.messageQueue.state.value.paused) { context.getString(R.string.chat_page_voice_generation_failed) }
                        check(messages.none { message -> message.parts.any { it is UIMessagePart.Tool && it.isPending } }) {
                            context.getString(R.string.chat_page_voice_tool_approval)
                        }
                    }
                    val previousIds = currentConversation.currentMessages.map { it.id }.toSet()
                    messages.filter { it.id !in previousIds && it.role == MessageRole.ASSISTANT }
                        .joinToString("\n") { it.toText() }
                })
                // Voice owns playback, including when its observer has already left the page.
                // The ordinary autoplay collector must not read a late voice reply again.
                if (queued.reply == null) _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                queued.reply?.completeExceptionally(e)
                Log.w(TAG, "sendQueuedMessage failed", e)
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = context.getString(R.string.error_title_send_message))
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) queued.reply?.completeExceptionally(cause)
            synchronized(session) {
                if (session.submittingMessage?.id == queued.id) session.submittingMessage = null
            }
        }
        session.setJob(job)
        return job
    }

    /**
     * @param depth 该消息的正则深度（0 = 最后一条）；新发送 / 插话的消息为 0，编辑历史消息时为其实际深度
     */
    private suspend fun preprocessUserInputParts(
        parts: List<UIMessagePart>,
        assistant: Assistant,
        depth: Int = 0,
        conversationId: Uuid? = null,
    ): List<UIMessagePart> {
        val ctx = PluginCtx(
            task = "chat",
            assistantId = assistant.id,
            conversationId = conversationId,
            workspaceId = assistant.workspaceId,
        )
        val afterPlugin = pluginBridge.inputBeforeSave(parts, assistant, ctx)
        return afterPlugin.map { part ->
            when (part) {
                is UIMessagePart.Text -> {
                    part.copy(
                        text = part.text.replaceRegexes(
                            assistant = assistant,
                            scope = AssistantAffectScope.USER,
                            phase = AssistantRegexPhase.PERSIST,
                            depth = depth,
                        )
                    )
                }

                else -> part
            }
        }
    }

    // ---- 重新生成消息 ----

    fun regenerateAtMessage(
        conversationId: Uuid,
        message: UIMessage,
        regenerateAssistantMsg: Boolean = true
    ) = synchronized(sessionManager.getOrCreate(conversationId)) {
        val session = sessionManager.getOrCreate(conversationId)
        val previousJob = session.getJob()

        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = message.role == MessageRole.USER || regenerateAssistantMsg,
        ) {
            try {
                previousJob?.join()
                ensureInitialized(session)
                val conversation = session.state.value

                if (message.role == MessageRole.USER) {
                    // 如果是用户消息，则截止到当前消息
                    val node = conversation.getMessageNodeByMessage(message)
                    val indexAt = conversation.messageNodes.indexOf(node)
                    val newConversation = conversation.copy(
                        messageNodes = conversation.messageNodes.subList(0, indexAt + 1)
                    )
                    saveConversation(conversationId, newConversation)
                    handleMessageComplete(conversationId)
                } else {
                    if (regenerateAssistantMsg) {
                        val node = conversation.getMessageNodeByMessage(message)
                        val nodeIndex = conversation.messageNodes.indexOf(node)
                        handleMessageComplete(conversationId, messageRange = 0..<nodeIndex)
                    } else {
                        saveConversation(conversationId, conversation)
                    }
                }

                _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = context.getString(R.string.error_title_regenerate_message))
            }
        }

        session.setJob(job)
    }

    /**
     * 直接基于当前末尾上下文继续连续生成：不追加 USER 消息、不执行新用户消息前的悬挂工具收尾，
     * 也不改写任何已有 parts。供空输入且末尾为已执行工具时发送键的「继续」模式使用。
     */
    fun continueGeneration(conversationId: Uuid) {
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            if (session.getJob()?.isActive != true) {
                val job = launchGenerationJob(
                    conversationId = conversationId,
                    keepAliveInBackground = true,
                ) {
                    try {
                        stopCleanupJobs[conversationId]?.join()
                        ensureInitialized(session)
                        if (canContinueGenerationFromToolTail(session.state.value)) {
                            handleMessageComplete(conversationId)
                            _generationDoneFlow.emit(conversationId)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        session.messageQueue.pause()
                        addError(e, conversationId, title = context.getString(R.string.error_title_generation))
                    }
                }
                session.setJob(job)
            }
        }
    }

    /**
     * 双层 Roll 之内层单步 Roll / 单工具重跑：
     * - 当 [rerunTool] 为 false 时：保留 [message] 中 `0..<partIndex` 的前置步骤（如已执行的工具和思考），
     *   在当前 [MessageNode] 下新建一个分支，截断后续步骤并让模型从此处重新生成下一步。
     * - 当 [rerunTool] 为 true 且 `parts[partIndex]` 是 [UIMessagePart.Tool] 时：
     *   保留 `0..partIndex`，将该工具的输出清空并标记为 `Approved`，让 `GenerationLoop` 原地重跑该工具并继续后续生成。
     */
    fun regenerateAtPart(
        conversationId: Uuid,
        message: UIMessage,
        partIndex: Int,
        rerunTool: Boolean = false,
    ) = synchronized(sessionManager.getOrCreate(conversationId)) {
        val session = sessionManager.getOrCreate(conversationId)
        val previousJob = session.getJob()

        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = true,
        ) {
            try {
                previousJob?.join()
                ensureInitialized(session)
                val conversation = session.state.value
                val node = conversation.getMessageNodeByMessageId(message.id) ?: return@launchGenerationJob
                val nodeIndex = conversation.messageNodes.indexOf(node)
                if (nodeIndex < 0) return@launchGenerationJob
                val targetMsg = node.messages.firstOrNull { it.id == message.id } ?: return@launchGenerationJob
                if (partIndex !in targetMsg.parts.indices) return@launchGenerationJob

                val prefixParts = if (rerunTool && targetMsg.parts[partIndex] is UIMessagePart.Tool) {
                    val toolPart = targetMsg.parts[partIndex] as UIMessagePart.Tool
                    targetMsg.parts.subList(0, partIndex) + toolPart.copy(
                        output = emptyList(),
                        approvalState = ToolApprovalState.Approved,
                    )
                } else {
                    targetMsg.parts.subList(0, partIndex)
                }

                if (prefixParts.isEmpty()) {
                    // 等价于整条助手消息重发
                    handleMessageComplete(conversationId, messageRange = 0..<nodeIndex)
                } else {
                    val branchedMessage = UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = prefixParts,
                        modelId = targetMsg.modelId,
                        modelSnapshot = targetMsg.modelSnapshot,
                    )
                    val updatedNode = node.copy(
                        messages = node.messages + branchedMessage,
                        selectIndex = node.messages.size,
                    )
                    val truncatedNodes = conversation.messageNodes.subList(0, nodeIndex) + updatedNode
                    saveConversation(conversationId, conversation.copy(messageNodes = truncatedNodes))
                    handleMessageComplete(conversationId, messageRange = 0..nodeIndex)
                }

                _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = context.getString(R.string.error_title_regenerate_message))
            }
        }

        session.setJob(job)
    }

    /**
     * 直接编辑助手消息中某个工具调用的 `input`（入参 JSON）与 `output`（返回文本），
     * 并可选从该工具处立即重跑工具或基于修改后的输出重新生成后续步骤。
     */
    fun editToolCallPart(
        conversationId: Uuid,
        messageId: Uuid,
        toolCallId: String,
        newInput: String,
        newOutputText: String?,
        actionAfterEdit: ToolEditAction = ToolEditAction.SAVE_ONLY,
    ) = synchronized(sessionManager.getOrCreate(conversationId)) {
        val session = sessionManager.getOrCreate(conversationId)
        val previousJob = session.getJob()

        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = actionAfterEdit != ToolEditAction.SAVE_ONLY,
        ) {
            try {
                previousJob?.join()
                ensureInitialized(session)
                val conversation = session.state.value
                val node = conversation.getMessageNodeByMessageId(messageId) ?: return@launchGenerationJob
                val nodeIndex = conversation.messageNodes.indexOf(node)
                val targetMsg = node.messages.firstOrNull { it.id == messageId } ?: return@launchGenerationJob
                val toolIndex = targetMsg.parts.indexOfFirst {
                    it is UIMessagePart.Tool && it.toolCallId == toolCallId
                }
                if (toolIndex < 0) return@launchGenerationJob
                val originalTool = targetMsg.parts[toolIndex] as UIMessagePart.Tool

                val updatedOutput = when {
                    actionAfterEdit == ToolEditAction.RERUN_TOOL_AND_CONTINUE -> emptyList()
                    newOutputText != null -> {
                        val nonTextParts = originalTool.output.filterNot { it is UIMessagePart.Text }
                        listOf(UIMessagePart.Text(newOutputText)) + nonTextParts
                    }
                    else -> originalTool.output
                }

                val updatedTool = originalTool.copy(
                    input = newInput,
                    output = updatedOutput,
                    approvalState = if (actionAfterEdit == ToolEditAction.RERUN_TOOL_AND_CONTINUE) {
                        ToolApprovalState.Approved
                    } else {
                        originalTool.approvalState
                    },
                )

                when (actionAfterEdit) {
                    ToolEditAction.SAVE_ONLY -> {
                        val newParts = targetMsg.parts.toMutableList().apply {
                            set(toolIndex, updatedTool)
                        }
                        val updatedNode = node.copy(
                            messages = node.messages.map { msg ->
                                if (msg.id == messageId) msg.copy(parts = newParts) else msg
                            }
                        )
                        val updatedNodes = conversation.messageNodes.toMutableList().apply {
                            set(nodeIndex, updatedNode)
                        }
                        saveConversation(conversationId, conversation.copy(messageNodes = updatedNodes))
                    }

                    ToolEditAction.RERUN_TOOL_AND_CONTINUE,
                    ToolEditAction.CONTINUE_FROM_EDITED_OUTPUT -> {
                        val truncatedParts = targetMsg.parts.subList(0, toolIndex) + updatedTool
                        val branchedMessage = UIMessage(
                            role = MessageRole.ASSISTANT,
                            parts = truncatedParts,
                            modelId = targetMsg.modelId,
                            modelSnapshot = targetMsg.modelSnapshot,
                        )
                        val updatedNode = node.copy(
                            messages = node.messages + branchedMessage,
                            selectIndex = node.messages.size,
                        )
                        val truncatedNodes = conversation.messageNodes.subList(0, nodeIndex) + updatedNode
                        saveConversation(conversationId, conversation.copy(messageNodes = truncatedNodes))
                        handleMessageComplete(conversationId, messageRange = 0..nodeIndex)
                        _generationDoneFlow.emit(conversationId)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = "编辑工具调用失败")
            }
        }

        session.setJob(job)
    }

    // ---- 处理工具调用审批 ----

    fun handleToolApproval(
        conversationId: Uuid,
        toolCallId: String,
        approved: Boolean,
        reason: String = "",
        answer: String? = null,
    ) = synchronized(sessionManager.getOrCreate(conversationId)) {
        // 若是正在 execute 中挂起等待 ctx.askUser 的插件工具，直接将回答唤醒给该工具协程，不打断当前生成循环
        val liveValue = if (approved) (answer ?: "") else reason
        if (me.rerere.rikkahub.data.plugin.PluginToolLiveAskRegistry.complete(toolCallId, liveValue)) {
            return@synchronized
        }
        val session = sessionManager.getOrCreate(conversationId)
        val previousJob = session.getJob()

        val hasOtherPendingTools = session.state.value.messageNodes.any { node ->
            node.currentMessage.parts.any { part ->
                part is UIMessagePart.Tool && part.isPending && part.toolCallId != toolCallId
            }
        }

        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = !hasOtherPendingTools,
        ) {
            try {
                afterPreviousGeneration(previousJob) {
                    val hasPendingTools = session.approvalMutex.withLock {
                        session.initialize {
                            loadConversation(conversationId) ?: session.state.value
                        }
                        val conversation = session.state.value
                        // Ignore double taps and stale approvals for completed or inactive tools.
                        val hasTargetPending = conversation.currentMessages.any { message ->
                            message.getTools().any { it.toolCallId == toolCallId && it.isPending }
                        }
                        if (!hasTargetPending) {
                            null
                        } else {
                            val newApprovalState = when {
                                answer != null -> ToolApprovalState.Answered(answer)
                                approved -> ToolApprovalState.Approved
                                else -> ToolApprovalState.Denied(reason)
                            }

                            // Update the tool approval state
                            val isAskKeyAnswered = answer != null && conversation.currentMessages.any { message ->
                                message.getTools().any { it.toolCallId == toolCallId && it.toolName == "ask_key" }
                            }
                            val updatedNodes = conversation.messageNodes.map { node ->
                                node.copy(
                                    messages = node.messages.map { msg ->
                                        msg.copy(
                                            parts = msg.parts.map { part ->
                                                when {
                                                    part is UIMessagePart.Tool && part.toolCallId == toolCallId -> {
                                                        part.copy(approvalState = newApprovalState)
                                                    }

                                                    else -> part
                                                }
                                            }
                                        )
                                    }
                                )
                            }
                            val updatedConversation = conversation.copy(
                                messageNodes = updatedNodes,
                                config = if (isAskKeyAnswered) {
                                    conversation.config?.copy(enableSecretKeyAlias = true)
                                } else {
                                    conversation.config
                                },
                            )
                            saveConversation(conversationId, updatedConversation)

                            // Check if there are still pending tools
                            val stillPending = updatedNodes.any { node ->
                                node.currentMessage.parts.any { part ->
                                    part is UIMessagePart.Tool && part.isPending
                                }
                            }

                            val parentId = updatedConversation.config?.parentConversationId
                            if (parentId != null) {
                                synchronized(subAgentNotificationLock) {
                                    // 清除可能尚未消费的旧 waiting_approval 通知
                                    val existingReport = unconsumedCompletedSubAgents[parentId]?.get(conversationId)
                                    if (existingReport?.status == "waiting_approval") {
                                        unconsumedCompletedSubAgents[parentId]?.remove(conversationId)
                                    }
                                    if (!stillPending) {
                                        pendingBackgroundSubAgents.getOrPut(parentId) { linkedSetOf() }.add(conversationId)
                                    }
                                }
                            }
                            stillPending
                        }
                    } ?: return@afterPreviousGeneration

                    val parentId = session.state.value.config?.parentConversationId

                    // Only continue generation when all pending tools are handled
                    if (!hasPendingTools) {
                        val completionDeferred = CompletableDeferred<String?>()
                        if (parentId != null) {
                            val settings = settingsStore.awaitLoaded()
                            val parentConv = getOrLoadConversation(parentId)
                            val parentAssistant = parentConv?.let { settings.getAssistantOf(it) }
                            val logicalId = parentConv?.resolveLogicalSubAgentId(conversationId) ?: conversationId.toString()
                            registerBackgroundSubAgentWatch(
                                parentConversationId = parentId,
                                targetId = conversationId,
                                logicalId = logicalId,
                                replyDeferred = completionDeferred,
                                allowInspect = parentAssistant?.subAgentAllowInspect ?: true,
                                allowToolDetails = parentAssistant?.let { it.subAgentAllowInspect && !it.subAgentApproveInspect } ?: true,
                            )
                        }
                        try {
                            handleMessageComplete(conversationId)
                            val realTurnError = subAgentTurnErrors[conversationId]
                            if (realTurnError != null) {
                                completionDeferred.completeExceptionally(IllegalStateException(realTurnError))
                            } else {
                                val latestText = session.state.value.currentMessages
                                    .lastOrNull { it.role == MessageRole.ASSISTANT }
                                    ?.toText()
                                completionDeferred.complete(latestText)
                            }
                        } catch (t: Throwable) {
                            completionDeferred.completeExceptionally(t)
                            throw t
                        }
                    }

                    _generationDoneFlow.emit(conversationId)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, conversationId, title = context.getString(R.string.error_title_tool_approval))
            }
        }

        session.setJob(job, cancelPrevious = false)
    }

    // ---- 处理消息补全 ----

    private suspend fun handleMessageComplete(
        conversationId: Uuid,
        messageRange: ClosedRange<Int>? = null
    ) {
        val session = sessionManager.getOrCreate(conversationId)
        ensureInitialized(session)
        val settings = settingsStore.awaitLoaded()
        val initialConversation = session.state.value
        // 模型、思考级别、搜索、工具等以会话上固定的配置为准
        val assistant = settings.getAssistantOf(initialConversation)
        val model = settings.getChatModelOf(initialConversation)
            ?: throw IllegalStateException("No chat model selected")

        val senderName = if (assistant.useAssistantAvatar) {
            assistant.name.ifEmpty { context.getString(R.string.assistant_page_default_assistant) }
        } else {
            model.displayName
        }
        val useExternalWebSearch = shouldUseExternalWebSearch(assistant, model)

        subAgentTurnErrors.remove(conversationId)
        subAgentStoppedByUser.remove(conversationId)
        subAgentStoppedByAgent.remove(conversationId)
        subAgentStepLimitHit.remove(conversationId)

        runCatching {

            // reset suggestions
            updateConversation(conversationId, initialConversation.copy(chatSuggestions = emptyList()))

            // memory tool
            if (!model.abilities.contains(ModelAbility.TOOL)) {
                if (useExternalWebSearch || mcpManager.getAllAvailableTools(assistant).isNotEmpty()) {
                    addError(
                        IllegalStateException(context.getString(R.string.tools_warning)),
                        conversationId,
                        title = context.getString(R.string.error_title_tool_unavailable)
                    )
                }
            }

            // check invalid messages
            checkInvalidMessages(conversationId, messageRange)
            val conversation = getConversationFlow(conversationId).value

            val isSubConversation = conversation.config?.autoApproveTools == true ||
                conversation.config?.parentConversationId != null
            val parentId = conversation.config?.parentConversationId
            val subAgentCode = if (parentId != null) {
                getOrLoadConversation(parentId)?.resolveLogicalSubAgentId(conversationId)
            } else null
            // 子代理控制工具的挂载门槛：主对话恒为 true；子代理仅在被主代理授权「再派发」时为 true；
            // 嵌套子代理（父会话本身也是子代理）恒为 false —— 嵌套最多到父子孙三层
            val canUseSubAgentTools = if (parentId == null) {
                // 主对话保持旧行为（历史遗留的 autoApproveTools 会话不算主对话，照旧不挂）
                !isSubConversation
            } else {
                val parentConv = getOrLoadConversation(parentId)
                val parentAssistant = parentConv?.let { settings.getAssistantOf(it) }
                val parentIsSubAgent = parentConv?.config?.parentConversationId != null
                !parentIsSubAgent && parentAssistant?.subAgentNestingIds?.contains(assistant.id) == true
            }
            // 子代理的工具审批已在 ChatToolFactory.createTools 中按「用户审批 / 主代理审批」逐工具设置 needsApproval
            val autoApproveTools = false

            val tools = try {
                chatToolFactory.createTools(
                    settings = settings,
                    assistant = assistant,
                    model = model,
                    workspaceCwd = conversation.workspaceCwd,
                    conversationId = conversationId,
                    chatService = this,
                    isSubConversation = isSubConversation,
                    parentConversationId = parentId,
                    subAgentCode = subAgentCode,
                    canUseSubAgentTools = canUseSubAgentTools,
                )
            } catch (error: InvalidMcpServerNamesException) {
                sessionManager.get(conversationId)?.messageQueue?.pause()
                addError(
                    error = IllegalStateException(
                        context.getString(
                            R.string.error_mcp_invalid_server_name,
                            error.names.joinToString(", "),
                        )
                    ),
                    conversationId = conversationId,
                )
                // 这一轮没跑起来：排队的压缩请求不能干等
                withContext(NonCancellable) { flushPendingCompressions(conversationId, cancelled = false) }
                return
            }

            // start generating
            val session = sessionManager.getOrCreate(conversationId)
            val configuredMaxSteps = if (isSubConversation) {
                val overrideSteps = conversation.config?.subAgentMaxStepsOverride
                when {
                    overrideSteps != null -> if (overrideSteps <= 0) 0 else overrideSteps
                    assistant.subAgentMaxSteps > 0 -> assistant.subAgentMaxSteps
                    else -> 0
                }
            } else {
                0
            }
            val steeredReplyDeferreds = mutableListOf<CompletableDeferred<String?>>()
            // 增量落库的脏区起点。闸门插入压缩检查点后节点会往后挪一位，由闸门回调修正
            val checkpointStartNodeIndex = AtomicInteger(
                (messageRange?.endInclusive ?: (conversation.messageNodes.size - 1)).coerceAtLeast(0)
            )

            val runGeneration: suspend () -> Unit = {
                generationLoop.generateText(
                    settings = settings,
                    model = model,
                    processingStatus = session.processingStatus,
                    messages = conversation.currentMessages.let {
                        if (messageRange != null) {
                            it.subList(messageRange.start, messageRange.endInclusive + 1)
                        } else {
                            it
                        }
                    },
                    assistant = assistant,
                    conversationId = conversationId,
                    conversationSystemPrompt = conversation.customSystemPrompt,
                    workspaceCwd = conversation.workspaceCwd,
                    memories = memoryRepository.getFiles(assistant.memoryId),
                    inputTransformers = buildList {
                        add(TimeReminderTransformer)
                        add(workspaceReminderTransformer)
                        addAll(inputTransformers.drop(1))
                        add(templateTransformer)
                    },
                    outputTransformers = outputTransformers,
                    tools = tools,
                    maxSteps = configuredMaxSteps,
                    autoApproveTools = autoApproveTools,
                    isSubAgent = isSubConversation,
                    parentConversationId = parentId,
                    subAgentCode = subAgentCode,
                    canUseSubAgentTools = canUseSubAgentTools,
                    onStepLimitReached = { subAgentStepLimitHit.add(conversationId) },
                    // 逐个落库：单个工具调用一完成就写回，不等整批（模型无感，纯应用内部）
                    onToolCheckpoint = { toolMessages ->
                        updateConversationState(conversationId, checkDeletedFiles = false) { current ->
                            current.updateCurrentMessages(toolMessages)
                        }
                        checkpointConversationStep(conversationId, checkpointStartNodeIndex.get())
                    },
                    // 发请求前的闸门：排队中的压缩 / 到点的自动压缩在这里做完，循环随后换成状态里的最新消息
                    beforeRequest = {
                        val gate = runCompressionGate(conversationId)
                        if (gate != null) {
                            checkpointStartNodeIndex.set(minOf(checkpointStartNodeIndex.get() + 1, gate.checkpointIndex))
                            gate.messages
                        } else {
                            null
                        }
                    },
                    pollQueuedUserMessages = {
                        val steered = mutableListOf<UIMessage>()
                        // 若该对话有后台运行完毕且尚未被 conversation_read 消费的子代理结果，在下一步直接通过 Steer 通道通知父代理
                        drainCompletedSubAgentNotificationText(conversationId)?.let { notifyText ->
                            steered += UIMessage(
                                role = MessageRole.USER,
                                parts = listOf(UIMessagePart.Text(notifyText)),
                            )
                        }
                        val pollContext = currentCoroutineContext()
                        while (true) {
                            val next = synchronized(session) {
                                // 已被停止 / 打断的这一轮不能再取走排队消息：取消与入队都在同一把锁内，
                                // 打断之后才入队的消息属于下一轮
                                if (pollContext.isActive) session.messageQueue.takeNext() else null
                            } ?: break
                            val processed = preprocessUserInputParts(next.parts, assistant, conversationId = conversationId)
                            steered += UIMessage(
                                role = MessageRole.USER,
                                parts = processed,
                            )
                            if (next.answer) {
                                next.reply?.let { steeredReplyDeferreds.add(it) }
                            } else {
                                next.reply?.complete("")
                            }
                        }
                        steered
                    },
                ).onCompletion { cause ->
                    // 无论正常完成、用户按掉还是自然报错，统一收尾未决推理与半截工具，保住已执行的所有步骤并持久化
                    val interruptedMsg = when {
                        cause == null -> null
                        cause is CancellationException -> "Generation cancelled by user before tool execution completed."
                        else -> {
                            val curSettings = settingsStore.settingsFlow.value
                            val rawMsg = cause.message ?: cause.javaClass.simpleName
                            val safeMsg = curSettings.redactSecretKeyValues(rawMsg, curSettings.enableSecretKeyAlias)
                            "Generation interrupted before tool execution completed: $safeMsg"
                        }
                    }
                    val updatedConversation = session.finishGeneration(
                        cause = cause,
                        interruptedErrorMessage = interruptedMsg,
                    ) { conversation ->
                        saveConversation(conversationId, conversation)
                    }
                    // 这一轮没再经过闸门就结束时，把还排着的压缩请求处理掉
                    withContext(NonCancellable) {
                        flushPendingCompressions(conversationId, cancelled = cause is CancellationException)
                    }
                    if (steeredReplyDeferreds.isNotEmpty()) {
                        val latestReply = updatedConversation.currentMessages
                            .lastOrNull { it.role == MessageRole.ASSISTANT }
                            ?.toText()
                            .orEmpty()
                        val turnErr = subAgentTurnErrors[conversationId]
                        steeredReplyDeferreds.forEach { deferred ->
                            when {
                                cause != null -> deferred.completeExceptionally(cause)
                                turnErr != null -> deferred.completeExceptionally(IllegalStateException(turnErr))
                                else -> deferred.complete(latestReply)
                            }
                        }
                        steeredReplyDeferreds.clear()
                    }

                    // 生成结束：取消 Live Update 通知，后台时发送完成通知
                    appEventBus.emit(
                        AppEvent.ChatGenerationEnded(
                            conversationId = conversationId,
                            senderName = senderName,
                            contentPreview = updatedConversation.currentMessages.lastOrNull()
                                ?.toText()?.take(50)?.trim() ?: "",
                        )
                    )
                }.collect { chunk ->
                    when (chunk) {
                        is GenerationChunk.Messages -> {
                            updateConversationState(conversationId, checkDeletedFiles = false) { current ->
                                current.updateCurrentMessages(chunk.messages)
                            }
                            sessionManager.getOrCreate(conversationId).replyMessageId.value =
                                chunk.messages.lastOrNull { it.role == MessageRole.ASSISTANT }?.id

                            if (chunk.checkpoint) {
                                checkpointConversationStep(conversationId, checkpointStartNodeIndex.get())
                            }

                            // 通知等边缘副作用由 ChatNotificationManager 消费；
                            // tryEmit 不挂起，事件丢失只影响单次通知更新，不能反压生成链
                            chunk.messages.lastOrNull()?.let { lastMessage ->
                                appEventBus.tryEmit(
                                    AppEvent.ChatGenerationUpdate(conversationId, lastMessage, senderName)
                                )
                            }
                        }
                    }
                }
            }

            if (isSubConversation && parentId != null) {
                subAgentConcurrencyPool.withSlot(
                    parentId = parentId,
                    childId = conversationId,
                    getMaxConcurrency = { resolveParentSubAgentMaxConcurrency(parentId) },
                    onWaitingQueue = { queuePos ->
                        session.processingStatus.value = "排队等待并发执行 (#$queuePos)..."
                    },
                    onAcquired = {
                        if (session.processingStatus.value?.startsWith("排队等待") == true) {
                            session.processingStatus.value = null
                        }
                    },
                    onCancelled = {
                        if (session.processingStatus.value?.startsWith("排队等待") == true) {
                            session.processingStatus.value = null
                        }
                    },
                    block = runGeneration,
                )
            } else {
                runGeneration()
            }
        }.onFailure {
            // 生成没跑起来：排队的压缩请求不能干等
            runCatching {
                withContext(NonCancellable) {
                    flushPendingCompressions(conversationId, cancelled = it is CancellationException)
                }
            }
            // 兜底取消 Live Update 通知（生成开始前失败时 onCompletion 不会执行）
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            val curSettings = settingsStore.settingsFlow.value
            val rawErrorMsg = it.message ?: it.javaClass.simpleName
            val safeErrorMsg = curSettings.redactSecretKeyValues(rawErrorMsg, curSettings.enableSecretKeyAlias)
            if (it is CancellationException) throw it
            subAgentTurnErrors[conversationId] = safeErrorMsg
            sessionManager.get(conversationId)?.messageQueue?.pause()

            // 若是后台子代理请求失败且尚未产生有效助手回复，把错误详情记入子对话，绝不留空白空壳
            val failedSession = sessionManager.get(conversationId)
            val failedConv = failedSession?.state?.value
            if (failedConv?.config?.parentConversationId != null) {
                val lastNode = failedConv.messageNodes.lastOrNull()
                if (lastNode == null || lastNode.role == MessageRole.USER || lastNode.currentMessage.parts.isEmptyInputMessage()) {
                    val errMsg = UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = listOf(
                            UIMessagePart.Text("⚠️ 子代理执行失败: $safeErrorMsg")
                        ),
                        modelId = model.id,
                    )
                    val updatedNodes = if (lastNode?.role == MessageRole.ASSISTANT && lastNode.currentMessage.parts.isEmptyInputMessage()) {
                        failedConv.messageNodes.dropLast(1) + errMsg.toMessageNode()
                    } else {
                        failedConv.messageNodes + errMsg.toMessageNode()
                    }
                    runCatching {
                        saveConversation(conversationId, failedConv.copy(messageNodes = updatedNodes))
                    }
                }
            }

            Log.w(TAG, "handleMessageComplete failed", it)
            addError(it, conversationId, title = context.getString(R.string.error_title_generation))
            Logging.log(TAG, "handleMessageComplete: $it")
            Logging.log(TAG, it.stackTraceToString())
        }.onSuccess {
            val finalConversation = getConversationFlow(conversationId).value
            val isSubConv = finalConversation.config?.parentConversationId != null

            sessionManager.launchWithSession(conversationId) {
                generateTitle(conversationId, finalConversation)
            }
            if (!isSubConv) {
                sessionManager.launchWithSession(conversationId) {
                    generateSuggestion(conversationId, finalConversation)
                }
            }
            if (assistant.enableMemory && assistant.enableAutoMemoryConsolidation) memoryConsolidationScheduler.onTurnFinished(finalConversation)
        }
    }

    // ---- 检查无效消息 ----

    private suspend fun checkInvalidMessages(
        conversationId: Uuid,
        messageRange: ClosedRange<Int>? = null,
    ) {
        val conversation = getConversationFlow(conversationId).value
        val sanitized = sanitizeConversationInvalidMessages(conversation, messageRange)
        if (sanitized !== conversation) {
            updateConversation(conversationId, sanitized)
            runCatching {
                val persistable = sanitizeBase64Images(sanitized)
                if (conversationRepo.existsConversationById(conversationId)) {
                    val session = sessionManager.get(conversationId)
                    conversationRepo.updateConversation(
                        persistable,
                        commonUnchangedNodePrefix(session?.persistedNodes, persistable.messageNodes),
                    )
                    session?.persistedNodes = persistable.messageNodes
                }
            }
        }
    }

    private fun cancelToolByUser(tool: UIMessagePart.Tool): UIMessagePart.Tool {
        return tool.copy(
            output = listOf(
                UIMessagePart.Text(
                    """{"status":"cancelled","error":"Generation cancelled by user before tool execution completed."}"""
                )
            ),
            // 执行到一半被停止的工具，耗时算到取消为止
            finishedAt = tool.finishedAt ?: tool.startedAt?.let { Clock.System.now() },
        )
    }

    private suspend fun finishInterruptedPendingTools(conversationId: Uuid) {
        val session = sessionManager.getOrCreate(conversationId)
        ensureInitialized(session)
        val currentConversation = session.state.value
        val lastNode = currentConversation.messageNodes.lastOrNull() ?: return
        val lastMessage = lastNode.currentMessage
        val updatedMessage = lastMessage.finishPendingTools(::cancelToolByUser)
        if (updatedMessage == lastMessage) {
            return
        }

        val updatedNodes = if (updatedMessage.isEmptyAssistantShell()) {
            val remaining = lastNode.messages.filter { it.id != lastMessage.id }
            if (remaining.isEmpty()) {
                currentConversation.messageNodes.dropLast(1)
            } else {
                val nextSelect = lastNode.selectIndex.coerceAtMost(remaining.lastIndex)
                currentConversation.messageNodes.dropLast(1) + lastNode.copy(
                    messages = remaining,
                    selectIndex = nextSelect,
                )
            }
        } else {
            currentConversation.messageNodes.dropLast(1) + lastNode.copy(
                messages = lastNode.messages.map { message ->
                    if (message.id == lastMessage.id) updatedMessage else message
                }
            )
        }
        saveConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    // ---- 生成标题 ----

    suspend fun generateTitle(
        conversationId: Uuid,
        conversation: Conversation,
        force: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val shouldGenerate = when {
            force -> true
            conversation.title.isBlank() -> true
            else -> false
        }
        if (!shouldGenerate) return@withContext

        val settings = settingsStore.awaitLoaded()
        // 关掉自动生成后只跳过对话结束时的自动调用，手动重新生成照常执行
        if (!force && !settings.enableAutoTitle) return@withContext

        runCatching {
            val model = settings.findModelById(settings.fastModelId)
            val titleCtx = PluginCtx(
                task = "title",
                assistantId = conversation.assistantId,
                conversationId = conversationId,
                model = model,
            )
            val contentText = conversation.currentMessages
                .takeLast(4).joinToString("\n\n") { it.summaryAsText(maxLength = 500) }
            val assembled = settings.taskPromptPreset(TaskPromptKind.TITLE).assemble(
                content = TaskContent.Text(contentText),
                placeholders = mapOf("locale" to Locale.getDefault().displayName),
            )
            // 插件钩子拿到的仍然是一整段文本
            val defaultPrompt = assembled.joinToString("\n\n") { it.toText() }
            val extra = buildJsonObject {
                put("conversationId", conversationId.toString())
                put("content", contentText)
                put("locale", Locale.getDefault().displayName)
            }

            val rawTitle = if (pluginBridge.hasTaskReplace("title")) {
                val r = pluginBridge.taskReplace("title", JsonObject(extra + ("prompt" to JsonPrimitive(defaultPrompt))), titleCtx)
                when (r) {
                    is JsonPrimitive -> r.content
                    null -> ""
                    else -> r.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: r.toString()
                }
            } else {
                when (val before = pluginBridge.taskBeforePrompt("title", defaultPrompt, extra, titleCtx)) {
                    is TaskBeforeResult.ShortCircuit -> before.output
                    is TaskBeforeResult.Proceed -> {
                        val resolvedModel = model
                            ?: throw IllegalStateException(context.getString(R.string.error_fast_model_not_found))
                        val provider = resolvedModel.findProvider(settings.providers)
                            ?: throw IllegalStateException(context.getString(R.string.error_fast_model_provider_not_found))
                        val providerHandler = providerManager.getProviderByType(provider)
                        val token = PluginRequestContexts.register(PluginRequestContext(titleCtx.toJson()) { true })
                        try {
                            val baseParams = backgroundTextGenerationParams(resolvedModel, conversationId, settings.fastModelReasoningLevel)
                            val result = providerHandler.generateText(
                                providerSetting = provider,
                                messages = if (before.value == defaultPrompt) assembled else listOf(UIMessage.user(prompt = before.value)),
                                params = baseParams.copy(customHeaders = baseParams.customHeaders + CustomHeader(PluginRequestContexts.HEADER, token)),
                            )
                            result.message.toText().trim()
                        } finally {
                            PluginRequestContexts.remove(token)
                        }
                    }
                }
            }

            val finalTitle = pluginBridge.taskAfterText("title", rawTitle, extra, titleCtx).trim()
            if (finalTitle.isNotEmpty() && conversationRepo.existsConversationById(conversationId)) {
                // 仅按单列局部更新标题，绝不用数据库旧快照整行覆盖正在流式输出或刚注册子代理的活跃会话
                updateConversationMetadata(
                    conversationId = conversationId,
                    update = { it.copy(title = finalTitle) },
                    persist = { conversationRepo.updateConversationTitle(conversationId, it.title) },
                )
            }
        }.onFailure {
            Log.w(TAG, "generateTitle failed", it)
            addError(
                error = it,
                conversationId = conversationId,
                title = context.getString(R.string.error_title_generate_title),
                solution = ChatErrorSolution.CheckFastModelSettings,
            )
        }
    }

    // ---- 生成建议 ----

    suspend fun generateSuggestion(
        conversationId: Uuid,
        conversation: Conversation,
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val settings = settingsStore.awaitLoaded()
            if (!settings.enableSuggestion) return@runCatching
            val model = settings.findModelById(settings.fastModelId)
            val sugCtx = PluginCtx(
                task = "suggestion",
                assistantId = conversation.assistantId,
                conversationId = conversationId,
                model = model,
            )
            val contentText = conversation.currentMessages
                .takeLast(8).joinToString("\n\n") { it.summaryAsText(maxLength = 500) }
            val assembled = settings.taskPromptPreset(TaskPromptKind.SUGGESTION).assemble(
                content = TaskContent.Text(contentText),
                placeholders = mapOf("locale" to Locale.getDefault().displayName),
            )
            // 插件钩子拿到的仍然是一整段文本
            val defaultPrompt = assembled.joinToString("\n\n") { it.toText() }
            val extra = buildJsonObject {
                put("conversationId", conversationId.toString())
                put("content", contentText)
                put("locale", Locale.getDefault().displayName)
            }

            sessionManager.get(conversationId)?.let { session ->
                updateConversation(
                    conversationId,
                    session.state.value.copy(chatSuggestions = emptyList())
                )
            }

            val rawText = if (pluginBridge.hasTaskReplace("suggestion")) {
                val r = pluginBridge.taskReplace("suggestion", JsonObject(extra + ("prompt" to JsonPrimitive(defaultPrompt))), sugCtx)
                when (r) {
                    is JsonPrimitive -> r.content
                    is JsonArray -> r.joinToString("\n") { it.jsonPrimitive.content }
                    null -> ""
                    else -> r.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: r.toString()
                }
            } else {
                when (val before = pluginBridge.taskBeforePrompt("suggestion", defaultPrompt, extra, sugCtx)) {
                    is TaskBeforeResult.ShortCircuit -> before.output
                    is TaskBeforeResult.Proceed -> {
                        val resolvedModel = model ?: return@runCatching
                        val provider = resolvedModel.findProvider(settings.providers) ?: return@runCatching
                        val providerHandler = providerManager.getProviderByType(provider)
                        val token = PluginRequestContexts.register(PluginRequestContext(sugCtx.toJson()) { true })
                        try {
                            val baseParams = backgroundTextGenerationParams(resolvedModel, conversationId, settings.fastModelReasoningLevel)
                            val result = providerHandler.generateText(
                                providerSetting = provider,
                                messages = if (before.value == defaultPrompt) assembled else listOf(UIMessage.user(before.value)),
                                params = baseParams.copy(customHeaders = baseParams.customHeaders + CustomHeader(PluginRequestContexts.HEADER, token)),
                            )
                            result.message.toText()
                        } finally {
                            PluginRequestContexts.remove(token)
                        }
                    }
                }
            }

            val finalText = pluginBridge.taskAfterText("suggestion", rawText, extra, sugCtx)
            val suggestions = finalText.split("\n").map { it.trim() }.filter { it.isNotBlank() }.take(10)

            if (conversationRepo.existsConversationById(conversationId)) {
                // 仅按单列局部更新建议，绝不用数据库旧快照整行覆盖正在流式输出或刚注册子代理的活跃会话
                updateConversationMetadata(
                    conversationId = conversationId,
                    update = { it.copy(chatSuggestions = suggestions) },
                    persist = { conversationRepo.updateConversationSuggestions(conversationId, it.chatSuggestions) },
                )
            }
        }.onFailure {
            Log.w(TAG, "generateSuggestion failed", it)
        }
    }

    // ---- 压缩对话历史 ----

    /**
     * 压缩请求。空闲时当场执行；生成中由循环在下一个请求边界（工具都跑完、还没发下一个请求）取走。
     *
     * 摘要生成期间如果开始了新一轮生成，请求会带着已经生成的摘要等下一个请求边界再插入，
     * 不会去动正在流式写入的会话。
     */
    private class CompressionRequest(
        val additionalPrompt: String,
        val keepRecentMessages: Int,
    ) {
        val result = CompletableDeferred<Result<Unit>>()

        /** 已经有协程在生成摘要。 */
        @Volatile
        var claimed: Boolean = false

        /** 摘要已经生成，等安全点插入。 */
        @Volatile
        var ready: ReadySummary? = null
    }

    private class ReadySummary(
        val summary: String,
        val anchorNodeId: Uuid,
        val fingerprint: List<Pair<Uuid, Uuid>>,
    )

    /** 闸门做完压缩后交给循环的结果：换成状态里的最新消息，并告诉它检查点插在第几个节点。 */
    private class CompressionGateResult(
        val messages: List<UIMessage>,
        val checkpointIndex: Int,
    )

    private val pendingCompressions = mutableMapOf<Uuid, MutableList<CompressionRequest>>()

    /**
     * 压缩对话历史。空闲时当场压；生成中不会失败，而是排队等循环在下一个请求边界做完再继续。
     */
    suspend fun compressConversation(
        conversationId: Uuid,
        additionalPrompt: String,
        keepRecentMessages: Int = 32,
    ): Result<Unit> {
        val session = sessionManager.getOrCreate(conversationId)
        ensureInitialized(session)
        if (session.isGenerating && session.state.value.pendingToolCalls.isNotEmpty()) {
            // 停在待审批的工具上：循环要等审批完才会到下一个请求边界，让请求方干等没有意义（上级代理自己也要审批）
            return Result.failure(IllegalStateException(context.getString(R.string.chat_page_compress_pending_tools)))
        }
        val request = CompressionRequest(additionalPrompt, keepRecentMessages)
        enqueueCompression(conversationId, request)
        if (!session.isGenerating) {
            try {
                executeCompression(conversationId, session, request, atSafePoint = false)
                    ?.let { finishCompression(conversationId, request, it) }
            } catch (e: CancellationException) {
                // 请求方自己被取消了：撤掉请求，别让它留在队列里等以后被闸门做掉
                finishCompression(conversationId, request, Result.failure(e))
                throw e
            }
        }
        return request.result.await()
    }

    /**
     * 执行一个压缩请求：按当前状态算范围 → 生成摘要 → 插入检查点。
     * 返回 null 表示这次没做完：别的协程已经在做，或者摘要期间开始了生成（摘要留着等闸门）。
     */
    private suspend fun executeCompression(
        conversationId: Uuid,
        session: ConversationSession,
        request: CompressionRequest,
        atSafePoint: Boolean,
    ): Result<Unit>? {
        if (!tryClaimCompression(request)) return null
        try {
            val settings = settingsStore.awaitLoaded()
            val conversation = session.state.value
            val nodes = conversation.messageNodes
            // 上一个检查点之前的消息已被它的摘要覆盖，只压缩它之后、保留区之前的部分。
            val checkpointIndex = nodes.indexOfLast { it.currentMessage.isContextCheckpoint }
            val cutIndex = nodes.size - request.keepRecentMessages.coerceAtLeast(0)
            if (cutIndex <= checkpointIndex + 1) {
                throw IllegalStateException(context.getString(R.string.chat_page_compress_not_enough_messages))
            }
            val rangeNodes = nodes.subList(checkpointIndex.coerceAtLeast(0), cutIndex)
            val messagesToCompress = rangeNodes.map { it.currentMessage }
            // 生成循环只从最后一条消息恢复工具调用，待处理的工具被压到检查点之前就再也不会执行。
            check(messagesToCompress.none { message -> message.getTools().any { it.isPending || it.canResumeExecution } }) {
                context.getString(R.string.chat_page_compress_pending_tools)
            }
            val summary = when (settings.compressMode) {
                CompressMode.LEGACY -> compressLegacy(conversationId, conversation, messagesToCompress, request.additionalPrompt, settings)
                CompressMode.SEGMENT -> compressSegment(conversationId, conversation, messagesToCompress, request.additionalPrompt, settings)
                CompressMode.DOCUMENT -> compressDocument(conversationId, conversation, messagesToCompress, request.additionalPrompt, settings)
            }
            return insertCompressionSummary(
                conversationId = conversationId,
                session = session,
                request = request,
                ready = ReadySummary(
                    summary = summary,
                    anchorNodeId = rangeNodes.last().id,
                    fingerprint = rangeNodes.map { it.id to it.currentMessage.id },
                ),
                atSafePoint = atSafePoint,
            )
        } catch (e: CancellationException) {
            request.claimed = false
            throw e
        } catch (e: Throwable) {
            return Result.failure(e)
        }
    }

    /**
     * 在安全点插入摘要。[atSafePoint] 为 false 且此刻正在生成时，只把摘要存成待插入并返回 null，交给闸门。
     */
    private suspend fun insertCompressionSummary(
        conversationId: Uuid,
        session: ConversationSession,
        request: CompressionRequest,
        ready: ReadySummary,
        atSafePoint: Boolean,
    ): Result<Unit>? {
        val updated = synchronized(session) {
            val latest = session.state.value
            if (!atSafePoint && session.isGenerating) {
                request.ready = ready
                request.claimed = false
                null
            } else {
                // 只有被压缩的那段历史变了才算冲突；保留区和之后新增的消息怎么变都不管
                if (!isCompressedRangeIntact(latest.messageNodes, ready.anchorNodeId, ready.fingerprint)) {
                    throw IllegalStateException(context.getString(R.string.chat_page_compress_conversation_changed))
                }
                insertContextCheckpoint(latest, ready.anchorNodeId, ready.summary)
                    ?.copy(chatSuggestions = emptyList())
                    ?.also { updateConversation(conversationId, it) }
                    ?: throw IllegalStateException(context.getString(R.string.chat_page_compress_conversation_changed))
            }
        } ?: return null
        saveConversation(conversationId, updated)
        pluginBridge.emit("context.compressed", kotlinx.serialization.json.buildJsonObject {
            put("conversationId", conversationId.toString())
        })
        return Result.success(Unit)
    }

    /**
     * 循环发请求前的闸门：排队中的压缩请求在这里做完，自动压缩也在这里检查（每个请求边界一次）。
     * 做了压缩就返回状态里的最新消息，循环把自己的列表换成它；否则返回 null。
     */
    private suspend fun runCompressionGate(conversationId: Uuid): CompressionGateResult? {
        val session = sessionManager.getOrCreate(conversationId)
        val requests = snapshotCompressions(conversationId)
        val settings = settingsStore.awaitLoaded()
        val willRun = requests.any { it.ready != null || !it.claimed } ||
            autoCompressHit(session.state.value, settings.getAssistantOf(session.state.value))
        if (!willRun) return null

        val previousStatus = session.processingStatus.value
        session.processingStatus.value = context.getString(R.string.chat_page_compressing)
        try {
            var gate: CompressionGateResult? = null
            for (request in requests) {
                val result = processCompressionRequest(conversationId, session, request, atSafePoint = true)
                    ?: continue
                finishCompression(conversationId, request, result)
                if (result.isSuccess) gate = compressionGateResult(session)
            }
            if (gate == null && requests.none { it.claimed }) {
                val conversation = session.state.value
                val assistant = settings.getAssistantOf(conversation)
                if (autoCompressHit(conversation, assistant)) {
                    val result = executeCompression(
                        conversationId = conversationId,
                        session = session,
                        request = CompressionRequest("", assistant.autoCompressKeepRecent),
                        atSafePoint = true,
                    )
                    if (result != null) {
                        result.onFailure { error -> reportAutoCompressFailure(conversationId, error) }
                        if (result.isSuccess) gate = compressionGateResult(session)
                    }
                }
            }
            return gate
        } finally {
            session.processingStatus.value = previousStatus
        }
    }

    /** 这一轮结束时的兜底：循环没再经过闸门就结束时，把还排着的请求处理掉。 */
    private suspend fun flushPendingCompressions(conversationId: Uuid, cancelled: Boolean) {
        val requests = snapshotCompressions(conversationId)
        if (requests.isEmpty()) return
        val session = sessionManager.get(conversationId)
        for (request in requests) {
            val result = when {
                // 摘要已经生成：直接插，不再花钱
                request.ready != null && session != null ->
                    insertCompressionSummary(conversationId, session, request, request.ready!!, atSafePoint = true)
                // 这一轮被停掉了：不重新生成摘要
                cancelled -> Result.failure(IllegalStateException(context.getString(R.string.chat_page_compress_cancelled)))
                // 摘要还在别的协程里生成：它会在锁里自己找安全点
                request.claimed -> null
                session == null -> Result.failure(IllegalStateException(context.getString(R.string.chat_page_compress_cancelled)))
                else -> executeCompression(conversationId, session, request, atSafePoint = true)
            } ?: continue
            finishCompression(conversationId, request, result)
        }
    }

    private suspend fun processCompressionRequest(
        conversationId: Uuid,
        session: ConversationSession,
        request: CompressionRequest,
        atSafePoint: Boolean,
    ): Result<Unit>? {
        val ready = request.ready
        if (ready != null) return insertCompressionSummary(conversationId, session, request, ready, atSafePoint)
        return executeCompression(conversationId, session, request, atSafePoint)
    }

    private fun compressionGateResult(session: ConversationSession): CompressionGateResult {
        val state = session.state.value
        return CompressionGateResult(
            messages = state.currentMessages,
            checkpointIndex = state.messageNodes.indexOfLast { it.currentMessage.isContextCheckpoint },
        )
    }

    private fun enqueueCompression(conversationId: Uuid, request: CompressionRequest) {
        synchronized(pendingCompressions) {
            pendingCompressions.getOrPut(conversationId) { mutableListOf() }.add(request)
        }
    }

    private fun snapshotCompressions(conversationId: Uuid): List<CompressionRequest> =
        synchronized(pendingCompressions) { pendingCompressions[conversationId]?.toList().orEmpty() }

    private fun removeCompression(conversationId: Uuid, request: CompressionRequest) {
        synchronized(pendingCompressions) {
            val list = pendingCompressions[conversationId] ?: return
            list.remove(request)
            if (list.isEmpty()) pendingCompressions.remove(conversationId)
        }
    }

    /** 抢占一个请求来生成摘要：已经有协程在做就返回 false。 */
    private fun tryClaimCompression(request: CompressionRequest): Boolean =
        synchronized(pendingCompressions) {
            if (request.claimed) false else { request.claimed = true; true }
        }

    private fun finishCompression(conversationId: Uuid, request: CompressionRequest, result: Result<Unit>) {
        removeCompression(conversationId, request)
        request.result.complete(result)
    }

    /** 自动压缩到点了吗：消息条数或 token 任一达到上限。 */
    private fun autoCompressHit(conversation: Conversation, assistant: Assistant): Boolean {
        if (!assistant.autoCompressEnabled) return false
        val messageLimit = assistant.autoCompressMessageLimit
        val tokenLimit = assistant.autoCompressTokenLimit
        if (messageLimit <= 0 && tokenLimit <= 0) return false
        val hitMessages = messageLimit > 0 && conversation.messageNodes.size >= messageLimit
        val hitTokens = tokenLimit > 0 && resolveContextTokens(conversation) >= tokenLimit
        return hitMessages || hitTokens
    }

    private fun reportAutoCompressFailure(conversationId: Uuid, error: Throwable) {
        Log.w(TAG, "auto compress failed for $conversationId", error)
        // 「消息不够压」是常态（刚压过），不打扰用户；其它失败才提示
        if (error.message != context.getString(R.string.chat_page_compress_not_enough_messages)) {
            addError(error, conversationId, title = context.getString(R.string.error_title_compress_conversation))
        }
    }

    /** 上下文 token：优先用最近一轮的实际用量，拿不到再用字符估算。 */
    private fun resolveContextTokens(conversation: Conversation): Int {
        val usage = conversation.currentMessages.lastOrNull { it.usage != null }?.usage
        if (usage != null && usage.promptTokens > 0) return usage.promptTokens
        return conversation.currentMessages.sumOf { estimateTokens(it.summaryAsTextBounded(maxLength = 2000)) }
    }

    /** 压缩用的模型：设置里选了「使用对话模型」就用当前对话的模型，否则用单独的压缩模型。 */
    private fun resolveCompressModel(settings: Settings, conversation: Conversation): Model? =
        if (settings.compressUseChatModel) {
            settings.getChatModelOf(conversation) ?: settings.findModelById(settings.compressModelId)
        } else {
            settings.findModelById(settings.compressModelId) ?: settings.getChatModelOf(conversation)
        }

    /**
     * 把一段提示词交给压缩模型（插件可整体替换 / 前后改写），返回最终摘要文本。
     */
    private suspend fun runCompressPrompt(
        conversationId: Uuid,
        conversation: Conversation,
        settings: Settings,
        model: Model?,
        messages: List<UIMessage>,
        extra: JsonObject,
    ): String {
        val compCtx = PluginCtx(
            task = "compress",
            assistantId = conversation.assistantId,
            conversationId = conversationId,
            model = model,
        )
        // 插件钩子拿到的仍然是一整段文本
        val prompt = messages.joinToString("\n\n") { it.toText() }
        val rawSummary = if (pluginBridge.hasTaskReplace("compress")) {
            val r = pluginBridge.taskReplace("compress", JsonObject(extra + ("prompt" to JsonPrimitive(prompt))), compCtx)
            when (r) {
                is JsonPrimitive -> r.content
                null -> ""
                else -> r.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: r.toString()
            }
        } else {
            when (val before = pluginBridge.taskBeforePrompt("compress", prompt, extra, compCtx)) {
                is TaskBeforeResult.ShortCircuit -> before.output
                is TaskBeforeResult.Proceed -> {
                    val resolvedModel = model ?: throw IllegalStateException("No model available for compression")
                    val provider = resolvedModel.findProvider(settings.providers)
                        ?: throw IllegalStateException("Provider not found")
                    val providerHandler = providerManager.getProviderByType(provider)
                    val token = PluginRequestContexts.register(PluginRequestContext(compCtx.toJson()) { true })
                    try {
                        val baseParams = backgroundTextGenerationParams(resolvedModel, conversationId)
                        val result = providerHandler.generateText(
                            providerSetting = provider,
                            messages = if (before.value == prompt) messages else listOf(UIMessage.user(before.value)),
                            params = baseParams.copy(customHeaders = baseParams.customHeaders + CustomHeader(PluginRequestContexts.HEADER, token)),
                        )
                        result.message.toText().trim()
                    } finally {
                        PluginRequestContexts.remove(token)
                    }
                }
            }
        }
        return pluginBridge.taskAfterText("compress", rawSummary, extra, compCtx).trim().takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Failed to generate compressed summary")
    }

    /** 旧压缩：把历史转成纯文本，交给压缩模型写一段自由摘要；超过 256 条时分块并行再拼接。 */
    private suspend fun compressLegacy(
        conversationId: Uuid,
        conversation: Conversation,
        messagesToCompress: List<UIMessage>,
        additionalPrompt: String,
        settings: Settings,
    ): String {
        val model = resolveCompressModel(settings, conversation)
        val maxMessagesPerChunk = 256

        fun splitMessages(messages: List<UIMessage>): List<List<UIMessage>> {
            if (messages.size <= maxMessagesPerChunk) return listOf(messages)
            val mid = messages.size / 2
            val left = splitMessages(messages.subList(0, mid))
            val right = splitMessages(messages.subList(mid, messages.size))
            return left + right
        }

        suspend fun compressMessages(messages: List<UIMessage>): String {
            val contentToCompress = messages.joinToString("\n\n") {
                // 上一份摘要是更早历史的唯一来源，不能截断。
                it.summaryAsTextBounded(maxLength = if (it.isContextCheckpoint) Int.MAX_VALUE else 2000)
            }
            val assembled = settings.taskPromptPreset(TaskPromptKind.COMPRESS_LEGACY).assemble(
                content = TaskContent.Text(contentToCompress),
                placeholders = mapOf(
                    "target_tokens" to settings.compressTargetTokens.toString(),
                    "additional_context" to if (additionalPrompt.isNotBlank()) {
                        "Additional instructions from user: $additionalPrompt"
                    } else "",
                    "locale" to Locale.getDefault().displayName,
                ),
            )
            val extra = buildJsonObject {
                put("conversationId", conversationId.toString())
                put("content", contentToCompress)
                put("targetTokens", settings.compressTargetTokens)
                put("additionalPrompt", additionalPrompt)
            }
            return runCompressPrompt(conversationId, conversation, settings, model, assembled, extra)
        }

        val summaries = coroutineScope {
            splitMessages(messagesToCompress)
                .map { chunk -> async { compressMessages(chunk) } }
                .awaitAll()
        }
        return summaries.joinToString("\n\n")
    }

    /** 段落式：按「每段多少条消息」切开，每段转成 XML 各自摘要一次，最后拼起来。 */
    private suspend fun compressSegment(
        conversationId: Uuid,
        conversation: Conversation,
        messagesToCompress: List<UIMessage>,
        additionalPrompt: String,
        settings: Settings,
    ): String {
        val model = resolveCompressModel(settings, conversation)
        val segmentSize = settings.compressSegmentMessages.coerceAtLeast(1)
        val segments = messagesToCompress.chunked(segmentSize)

        suspend fun summarizeSegment(messages: List<UIMessage>): String {
            val xml = messages.toCompressionXml()
            val assembled = settings.taskPromptPreset(TaskPromptKind.COMPRESS_SEGMENT).assemble(
                content = TaskContent.Text(xml),
                placeholders = mapOf(
                    "target_tokens" to settings.compressTargetTokens.toString(),
                    "additional_context" to if (additionalPrompt.isNotBlank()) {
                        "Additional instructions from user: $additionalPrompt"
                    } else "",
                    "locale" to Locale.getDefault().displayName,
                ),
            )
            val extra = buildJsonObject {
                put("conversationId", conversationId.toString())
                put("content", xml)
                put("targetTokens", settings.compressTargetTokens)
                put("additionalPrompt", additionalPrompt)
                put("segmentMessages", messages.size)
            }
            return runCompressPrompt(conversationId, conversation, settings, model, assembled, extra)
        }

        val summaries = coroutineScope {
            segments.map { chunk -> async { summarizeSegment(chunk) } }.awaitAll()
        }
        return summaries.joinToString("\n\n")
    }

    /**
     * 文档式：顺承对话，让模型自己写若干份文档作为压缩结果。
     * - 压缩模型选了「使用对话模型」：原样带上这段历史（工具调用、结果都在），末尾追加压缩声明；
     * - 选了其它压缩模型：把这段历史转成任何模型都能读的 XML。
     * - 设置里开了「允许用编辑工具改写摘要」且上一份摘要存在：把那份摘要按 Markdown 标题拆成文档
     *   交给模型原地改（多给编辑 / 删除工具，仍可写新文档）；此时数量与字数约束整体留空，
     *   只有工具调用次数上限仍然生效，落盘按 Markdown 标题拼接。
     */
    private suspend fun compressDocument(
        conversationId: Uuid,
        conversation: Conversation,
        messagesToCompress: List<UIMessage>,
        additionalPrompt: String,
        settings: Settings,
    ): String {
        val model = resolveCompressModel(settings, conversation)
            ?: throw IllegalStateException("No model available for compression")

        // 上一份摘要（上下文里实际在用的那个检查点）存在且开关打开 → 编辑模式
        val previousSummary = messagesToCompress.firstOrNull { it.isContextCheckpoint }
        val existingDocuments = if (settings.compressAllowEditSummary && previousSummary != null) {
            parseSummaryDocuments(previousSummary.toText())
        } else {
            emptyList()
        }
        val editMode = existingDocuments.isNotEmpty()
        // 编辑模式下数量 / 字数约束整体留空：声明里变成「你自己决定」，收集器里也不再校验
        val effectiveSettings = if (editMode) {
            settings.copy(
                compressDocMinCount = 0,
                compressDocMaxCount = 0,
                compressDocMinTokens = 0,
                compressDocMaxTokens = 0,
            )
        } else {
            settings
        }
        val collector = CompressionDocCollector(
            minCount = effectiveSettings.compressDocMinCount,
            maxCount = effectiveSettings.compressDocMaxCount,
            minTokens = effectiveSettings.compressDocMinTokens,
            maxTokens = effectiveSettings.compressDocMaxTokens,
            maxToolCalls = effectiveSettings.compressMaxToolCalls.coerceAtLeast(1),
            existing = existingDocuments,
        )

        // 编辑模式下把检查点那条消息换成带编号的文档清单（只在内存里，不落盘；
        // XML 模式下照旧走 toCompressionXml，标签被转义成文本，模型照样读得到）
        val history = if (editMode) {
            messagesToCompress.map { message ->
                if (message.isContextCheckpoint) {
                    message.copy(parts = listOf(UIMessagePart.Text(collector.renderForModel())))
                } else {
                    message
                }
            }
        } else {
            messagesToCompress
        }

        // 用对话模型：内容是真实历史（原样带上，工具调用和结果都在）；其它压缩模型：转成 XML
        val content = if (settings.compressUseChatModel) {
            TaskContent.Messages(history)
        } else {
            TaskContent.Text(history.toCompressionXml())
        }
        val messages = settings.taskPromptPreset(TaskPromptKind.COMPRESS_DOCUMENT).assemble(
            content = content,
            contentPlaceholder = null,
            placeholders = documentDeclarationPlaceholders(effectiveSettings, additionalPrompt),
        )

        // 压缩这一轮不要按条数截断：要把整段要压的历史都交给模型
        val compressAssistant = (settings.getAssistantById(conversation.assistantId) ?: Assistant())
            .copy(contextMessageLimit = 0)

        generationLoop.generateText(
            settings = settings,
            model = model,
            messages = messages,
            assistant = compressAssistant,
            tools = collector.tools(),
            maxSteps = collector.maxToolCalls,
            autoApproveTools = true,
            conversationId = conversationId,
            pluginTask = "compress",
        ).collect { /* 只关心工具写出来的文档 */ }

        if (collector.render().isBlank()) {
            throw IllegalStateException("模型没有写出任何压缩文档")
        }
        // 编辑模式下模型可能一次工具都没调：落盘的就是原摘要原样，而这批新消息会被新检查点挡在上下文之外
        if (collector.changeCount == 0) {
            throw IllegalStateException("模型没有更新摘要")
        }
        if (collector.toolCallCount >= collector.maxToolCalls) {
            addError(
                error = IllegalStateException(
                    "压缩工具调用次数达到上限（${collector.maxToolCalls}），已使用已保存的 ${collector.documentCount} 份文档"
                ),
                conversationId = conversationId,
                title = context.getString(R.string.error_title_compress_conversation),
            )
        }
        return collector.render()
    }

    // ---- 聊天页配置 ----

    /**
     * 聊天页对助手的修改：会话持有的字段只改当前会话，其余写回助手设置。
     *
     * @param update 接收会话视角下的助手，返回修改后的助手
     */
    suspend fun updateChatAssistant(conversationId: Uuid, update: (Assistant) -> Assistant) {
        sessionManager.withSession(conversationId) { session ->
            ensureInitialized(session)
            val settings = settingsStore.awaitLoaded()
            val conversation = session.state.value
            val stored = settings.getStoredAssistantOf(conversation)
            val updated = update(settings.getAssistantOf(conversation))
            val assistant = updated.withoutConversationFields(conversation, stored)
            session.updateMetadata(
                update = { it.withAssistantUpdate(updated, settings) },
                persist = conversationRepo::updateConversationConfig,
            )
            if (assistant != stored) {
                settingsStore.update { latest ->
                    latest.copy(assistants = latest.assistants.map { if (it.id == assistant.id) assistant else it })
                }
            }
        }
    }

    /**
     * 切换搜索方式，传 null 的一项保持不变。
     * 模型内置搜索在会话开始前是模型自身的开关，开始后固定在会话上。
     */
    suspend fun updateChatSearch(
        conversationId: Uuid,
        enableWebSearch: Boolean? = null,
        builtInSearch: Boolean? = null,
    ) {
        sessionManager.withSession(conversationId) { session ->
            ensureInitialized(session)
            val conversation = session.state.value
            settingsStore.update { settings ->
                val assistant = settings.getAssistantOf(conversation)
                val model = settings.getChatModelOf(conversation)
                settings.copy(
                    assistants = if (enableWebSearch == null) {
                        settings.assistants
                    } else {
                        settings.assistants.map {
                            if (it.id == assistant.id) it.copy(enableWebSearch = enableWebSearch) else it
                        }
                    },
                    providers = if (builtInSearch == null || model == null) {
                        settings.providers
                    } else {
                        settings.providers.map { provider ->
                            provider.editModel(
                                model.copy(
                                    tools = if (builtInSearch) {
                                        model.tools + BuiltInTools.Search
                                    } else {
                                        model.tools - BuiltInTools.Search
                                    }
                                )
                            )
                        }
                    },
                )
            }
        }
    }

    // ---- 对话状态更新 ----

    private fun updateConversation(conversationId: Uuid, conversation: Conversation) {
        if (conversation.id != conversationId) return
        val session = sessionManager.getOrCreate(conversationId)
        checkFilesDelete(conversation, session.state.value)
        session.updateConversation(conversation)
        notifySubAgentStateChanged(conversationId)
    }

    fun updateConversationState(conversationId: Uuid, update: (Conversation) -> Conversation) {
        updateConversationState(conversationId = conversationId, checkDeletedFiles = true, update = update)
    }

    internal fun updateConversationState(
        conversationId: Uuid,
        checkDeletedFiles: Boolean,
        update: (Conversation) -> Conversation,
    ) {
        val session = sessionManager.getOrCreate(conversationId)
        var previous: Conversation? = null
        val updated = session.updateConversation { current ->
            previous = current
            update(current)
        }
        if (checkDeletedFiles) {
            previous?.let { checkFilesDelete(updated, it) }
            notifySubAgentStateChanged(conversationId)
        }
    }

    private suspend fun updateConversationMetadata(
        conversationId: Uuid,
        update: (Conversation) -> Conversation,
        persist: suspend (Conversation) -> Unit,
    ) {
        sessionManager.withSession(conversationId) { session ->
            session.initialize {
                loadConversation(conversationId)
                    ?: throw NotFoundException("Conversation not found")
            }
            session.updateMetadata(update, persist)
        }
    }

    suspend fun toggleConversationPinned(conversationId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            update = { it.copy(isPinned = !it.isPinned) },
            persist = { conversationRepo.updatePinStatus(conversationId, it.isPinned) },
        )
    }

    suspend fun renameConversation(conversationId: Uuid, title: String) {
        if (conversationRepo.existsConversationById(conversationId)) {
            updateConversationMetadata(
                conversationId = conversationId,
                update = { it.copy(title = title) },
                persist = { conversationRepo.updateConversationTitle(conversationId, it.title) },
            )
        } else {
            val updatedConversation = getConversationFlow(conversationId).value.copy(title = title)
            saveConversation(conversationId, updatedConversation)
        }
    }

    suspend fun moveConversationToAssistant(conversationId: Uuid, assistantId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            // 文件夹属于助手，移动后清除原助手的文件夹归属。
            update = { it.copy(assistantId = assistantId, folderId = null) },
            persist = { conversationRepo.updateConversationAssistant(conversationId, it.assistantId) },
        )
    }

    /**
     * 移动会话到文件夹（folderId 为 null 表示移出到未归类）。
     *
     * 若该会话当前有活跃 session（正在查看或后台生成），先同步内存态再落库：
     * 否则仅改数据库 folder_id，而内存里那份 Conversation 仍是旧 folderId，
     * 后续任意 saveConversation(id, state.value) 会用整对象把 folder_id 覆盖回旧值，导致移动丢失。
     * 先改内存可确保这段窗口内的整对象保存也带上新 folderId。
     */
    suspend fun moveConversationToFolder(conversationId: Uuid, folderId: Uuid?) {
        if (sessionManager.get(conversationId) != null) {
            updateConversationState(conversationId) { it.copy(folderId = folderId) }
        }
        conversationRepo.updateConversationFolderId(conversationId, folderId)
    }

    /**
     * 文件夹内是否存在正在生成回复的会话。
     * 仅活跃 session 可能在生成；内存态 folderId 为权威（移动会先同步内存态）。
     */
    fun hasGeneratingConversationInFolder(folderId: Uuid): Boolean {
        return sessionManager.snapshot().any { it.isGenerating && it.state.value.folderId == folderId }
    }

    /**
     * 删除文件夹（folder_id 归属会被清空，会话本身保留）。
     *
     * 先把内存中归属该文件夹的活跃 session folderId 置空，再删库：
     * 否则 clearFolder 只改了数据库，而活跃 session 内存态仍指向该文件夹，
     * 后续整对象保存会写回一个已被删除的 folder_id，导致会话在列表中悬空。
     */
    suspend fun deleteFolder(folderId: Uuid) {
        sessionManager.snapshot()
            .filter { it.state.value.folderId == folderId }
            .forEach { updateConversationState(it.id) { c -> c.copy(folderId = null) } }
        folderRepository.deleteFolder(folderId)
    }

    private fun checkFilesDelete(newConversation: Conversation, oldConversation: Conversation) {
        if (newConversation.messageNodes === oldConversation.messageNodes) return
        val oldFiles = oldConversation.files
        if (oldFiles.isEmpty()) return

        val session = sessionManager.get(newConversation.id)
        val queuedFiles = (session?.messageQueue?.state?.value?.messages.orEmpty() +
                listOfNotNull(session?.submittingMessage))
            .flatMap { it.parts }.localFileUrls().map { it.toUri() }
        val newFileSet = (newConversation.files + queuedFiles).toHashSet()
        val deletedFiles = oldFiles.filter { file -> file !in newFileSet }
        if (deletedFiles.isNotEmpty()) {
            filesManager.deleteChatFiles(deletedFiles)
            Log.w(TAG, "checkFilesDelete: $deletedFiles")
        }
    }

    private suspend fun sanitizeBase64Images(
        conversation: Conversation,
        fromNodeIndex: Int = 0,
    ): Conversation {
        if (conversation.messageNodes.isEmpty()) return conversation
        val safeStart = fromNodeIndex.coerceIn(0, conversation.messageNodes.size)
        var hasAnyBase64 = false
        for (i in safeStart until conversation.messageNodes.size) {
            if (conversation.messageNodes[i].messages.any { it.hasBase64Part() }) {
                hasAnyBase64 = true
                break
            }
        }
        if (!hasAnyBase64) return conversation

        val cleanedNodes = withContext(Dispatchers.Default) {
            val result = ArrayList<MessageNode>(conversation.messageNodes.size)
            for (i in 0 until safeStart) {
                result.add(conversation.messageNodes[i])
            }
            for (i in safeStart until conversation.messageNodes.size) {
                val node = conversation.messageNodes[i]
                if (node.messages.none { it.hasBase64Part() || it.isEmptyAssistantShell() }) {
                    result.add(node)
                    continue
                }
                var removedBeforeSelected = 0
                val safeSelect = node.selectIndex.coerceIn(0, (node.messages.size - 1).coerceAtLeast(0))
                val convertedMessages = buildList {
                    node.messages.forEachIndexed { idx, msg ->
                        val converted = if (msg.hasBase64Part()) {
                            filesManager.convertBase64ImagePartToLocalFile(msg)
                        } else {
                            msg
                        }
                        if (converted.isEmptyAssistantShell()) {
                            if (idx < safeSelect) removedBeforeSelected++
                        } else {
                            add(converted)
                        }
                    }
                }
                if (convertedMessages.isNotEmpty()) {
                    val nextSelect = (safeSelect - removedBeforeSelected).coerceIn(0, convertedMessages.lastIndex)
                    result.add(node.copy(messages = convertedMessages, selectIndex = nextSelect))
                }
            }
            result
        }
        return conversation.copy(messageNodes = cleanedNodes)
    }

    /**
     * 连续工具调用的单步增量落库（每个工具步骤启动/完成时触发）：
     * 即使进程中途被划掉或闪退，已跑完的所有工具步骤也已经在 SQLite 中落盘。
     */
    private suspend fun checkpointConversationStep(
        conversationId: Uuid,
        dirtyFromNodeIndex: Int,
    ) {
        runCatching {
            val session = sessionManager.getOrCreate(conversationId)
            session.saveMutex.withLock {
                val current = session.state.value
                if (current.messageNodes.isEmpty()) return@withLock
                val settings = settingsStore.awaitLoaded()
                // 脏区起点以「上次落库的那份」为准；调用方给的只是提示，取两者里更早的
                val dirtyFrom = minOf(
                    dirtyFromNodeIndex,
                    commonUnchangedNodePrefix(session.persistedNodes, current.messageNodes),
                )
                // 注意：「读快照 → 转换 → 写回会话状态」这三步之间不要再加挂起点（切线程 / IO）。
                // 工具结果落库（onToolCheckpoint）是并发的，会在中间改会话状态；
                // 用旧快照整体覆盖会把刚写进来的工具结果回退掉（曾因此让 fork 出来的子代理在抽屉里反复出现 / 隐藏）。
                val prepared = sanitizeBase64Images(
                    conversation = current
                        .bindConfig(settings)
                        .fillModelSnapshots(settings, fromNodeIndex = dirtyFrom)
                        .copy(updateAt = java.time.Instant.now()),
                    fromNodeIndex = dirtyFrom,
                )
                var stateChangedMeanwhile = false
                val mergedPrepared = session.updateConversation { live ->
                    // 期间状态又变了（节点列表已不是同一个对象）：不覆盖，这一轮检查点直接跳过，交给下一轮
                    if (live.messageNodes !== current.messageNodes) {
                        stateChangedMeanwhile = true
                        return@updateConversation live
                    }
                    val mergedConfig = mergeSubAgentRegistrationConfig(prepared.config, live.config)
                    if (prepared !== current || mergedConfig != live.config) {
                        live.copy(
                            messageNodes = prepared.messageNodes,
                            updateAt = prepared.updateAt,
                            config = mergedConfig,
                        )
                    } else {
                        live
                    }
                }
                if (stateChangedMeanwhile) return@withLock
                conversationRepo.checkpointConversation(
                    mergedPrepared,
                    commonUnchangedNodePrefix(session.persistedNodes, mergedPrepared.messageNodes),
                )
                session.persistedNodes = mergedPrepared.messageNodes
                notifySubAgentStateChanged(conversationId)
            }
        }.onFailure {
            Log.w(TAG, "checkpointConversationStep failed for $conversationId", it)
        }
    }

    suspend fun saveConversation(conversationId: Uuid, conversation: Conversation) {
        val session = sessionManager.getOrCreate(conversationId)
        session.saveMutex.withLock {
            val exists = conversationRepo.existsConversationById(conversation.id)
            if (!exists && conversation.title.isBlank() && conversation.messageNodes.isEmpty()) {
                return@withLock // 新会话且为空时不保存
            }

            // 终极防线：绝不允许未初始化的空白占位壳（newConversation = true，带着 UI 当前助手的 assistantId）
            // 覆盖数据库里已存在的真实会话，避免归属助手被篡改与历史消息被清空。
            val safeInput = if (exists && conversation.newConversation) {
                val persisted = loadConversation(conversation.id)
                if (persisted != null) {
                    Log.w(
                        TAG,
                        "saveConversation: intercepted uninitialized placeholder for existing conversation ${conversation.id}; preserving persisted assistantId=${persisted.assistantId}",
                    )
                }
                // 半截 / 占位内容，库里到底是什么已经对不上：之后整段重写
                session.persistedNodes = null
                preservePersistedConversationIfPlaceholder(conversation, persisted)
            } else {
                conversation.copy(newConversation = false)
            }

            // 会话落库即视为开始，此时把助手的配置固定到会话上；同时兜底将未落盘的 Base64 图片转存为本地文件，杜绝中途中断保存崩溃
            val settings = settingsStore.awaitLoaded()
            val liveConfig = session.takeIf { it.isInitialized }?.state?.value?.config
            val protectedInput = safeInput.copy(
                config = mergeSubAgentRegistrationConfig(safeInput.config, liveConfig),
            )
            val saveCtx = PluginCtx(
                task = "other",
                assistantId = protectedInput.assistantId,
                conversationId = conversationId,
                isSubAgent = protectedInput.config?.parentConversationId != null,
                parentConversationId = protectedInput.config?.parentConversationId,
                workspaceId = protectedInput.config?.workspaceId,
            )
            // 注意：这段「读快照 → 转换 → 写回会话状态」之间同样不要再加挂起点（切线程 / IO），
            // 否则并发写进来的工具结果会被下面的 updateConversation 用旧快照覆盖掉。
            val updatedConversation = sanitizeBase64Images(
                pluginBridge.conversationBeforeSave(
                    protectedInput.bindConfig(settings).fillModelSnapshots(settings),
                    saveCtx,
                )
            )
            // 再次保护性合并 plugin 回调挂起期间可能新注册的子代理映射
            val finalToPersist = updatedConversation.copy(
                newConversation = false,
                config = mergeSubAgentRegistrationConfig(
                    updatedConversation.config,
                    session.takeIf { it.isInitialized }?.state?.value?.config,
                ),
            )
            updateConversation(conversationId, finalToPersist)
            conversationRepo.upsertConversation(
                finalToPersist,
                commonUnchangedNodePrefix(session.persistedNodes, finalToPersist.messageNodes),
            )
            session.persistedNodes = finalToPersist.messageNodes
        }

        // 删除消息或切换分支也可能解除工具审批阻塞，保存成功后重新检查队列。
        // 调度器仍会检查当前生成任务、待审批工具、暂停状态及编辑占位。
        dispatchNextQueuedMessage(conversationId)
    }

    // ---- 翻译消息 ----

    fun translateMessage(
        conversationId: Uuid,
        message: UIMessage,
        targetLanguage: Locale
    ) {
        appScope.launch(Dispatchers.IO) {
            try {
                val settings = settingsStore.awaitLoaded()

                val messageText = message.parts.filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n\n") { it.text }
                    .trim()

                if (messageText.isBlank()) return@launch

                // Set loading state for translation
                val loadingText = context.getString(R.string.translating)
                updateTranslationField(conversationId, message.id, loadingText)

                translationHandler.translateText(
                    settings = settings,
                    sourceText = messageText,
                    targetLanguage = targetLanguage,
                    conversationId = conversationId,
                ) { translatedText ->
                    // Update translation field in real-time
                    updateTranslationField(conversationId, message.id, translatedText)
                }.collect { /* Final translation already handled in onStreamUpdate */ }

                // Save the conversation after translation is complete
                saveConversation(conversationId, getConversationFlow(conversationId).value)
            } catch (e: Exception) {
                // Clear translation field on error
                clearTranslationField(conversationId, message.id)
                addError(e, conversationId, title = context.getString(R.string.error_title_translate_message))
            }
        }
    }

    private fun updateTranslationField(
        conversationId: Uuid,
        messageId: Uuid,
        translationText: String
    ) {
        val currentConversation = getConversationFlow(conversationId).value
        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (node.messages.any { it.id == messageId }) {
                val updatedMessages = node.messages.map { msg ->
                    if (msg.id == messageId) {
                        msg.copy(translation = translationText)
                    } else {
                        msg
                    }
                }
                node.copy(messages = updatedMessages)
            } else {
                node
            }
        }

        updateConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    // ---- 消息操作 ----

    suspend fun editMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>
    ) {
        if (parts.isEmptyInputMessage()) return

        val currentConversation = getConversationFlow(conversationId).value
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.getAssistantById(currentConversation.assistantId)
            ?: settings.getCurrentAssistant()
        val editedNodeIndex = currentConversation.messageNodes.indexOfFirst { node ->
            node.messages.any { it.id == messageId }
        }
        val processedParts = preprocessUserInputParts(
            parts = parts,
            assistant = assistant,
            depth = if (editedNodeIndex >= 0) currentConversation.messageNodes.lastIndex - editedNodeIndex else 0,
            conversationId = conversationId,
        )
        var edited = false

        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (!node.messages.any { it.id == messageId }) {
                return@map node
            }
            edited = true

            val original = node.messages.first { it.id == messageId }
            if (original.isContextCheckpoint) {
                // 摘要原地改写：新建分支会丢掉检查点标记，删除摘要时还会露出旧版本。
                return@map node.copy(
                    messages = node.messages.map { message ->
                        if (message.id == messageId) message.copy(parts = processedParts) else message
                    }
                )
            }

            node.copy(
                messages = node.messages + UIMessage(
                    role = node.role,
                    parts = processedParts,
                    // 编辑的是原消息的内容，来源仍是生成它的模型
                    modelId = original.modelId,
                    modelSnapshot = original.modelSnapshot,
                ),
                selectIndex = node.messages.size
            )
        }

        if (!edited) return

        saveConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    suspend fun forkConversationAtMessage(
        conversationId: Uuid,
        messageId: Uuid
    ): Conversation = withContext(Dispatchers.IO) {
        val currentConversation = getConversationFlow(conversationId).value
        val targetNodeIndex = currentConversation.messageNodes.indexOfFirst { node ->
            node.messages.any { it.id == messageId }
        }
        if (targetNodeIndex == -1) {
            throw NotFoundException("Message not found")
        }

        val copiedNodes = currentConversation.messageNodes
            .subList(0, targetNodeIndex + 1)
            .map { node ->
                node.copy(
                    id = Uuid.random(),
                    messages = node.messages.map { message ->
                        message.copy(
                            parts = message.parts.map { part ->
                                part.copyWithForkedFileUrl()
                            }
                        )
                    }
                )
            }

        val existingTitles = conversationRepo.getTitlesOfAssistant(currentConversation.assistantId)
        val rawFork = createForkConversation(currentConversation, copiedNodes, existingTitles)

        // 若被分支的主对话存在关联子代理，为新分支深拷贝独立的子代理副本（将副本的 parentConversationId 指向新分支主对话），
        // 并在新分支主对话的 subAgentIdMap 中将原代号（如 "sub_1" 及历史旧ID）指向新克隆的子代理 UUID，
        // 做到既不改动一字历史上下文（100% 保住缓存），又让新分支拥有完全独立的子代理且点「返回主对话」准确回到新分支。
        val truncatedSource = currentConversation.copy(messageNodes = copiedNodes)
        val sourceChildIds = truncatedSource.allChildConversationIds.toList()
        val forkConversation = if (sourceChildIds.isNotEmpty()) {
            val oldMap = currentConversation.config?.subAgentIdMap.orEmpty()
            val newIdMap = mutableMapOf<String, Uuid>()
            val newChildIds = LinkedHashSet<Uuid>()
            var nextSubIdx = 1

            for (oldChildId in sourceChildIds) {
                val clonedChildId = Uuid.random()
                if (!cloneChildConversation(oldChildId, clonedChildId, rawFork.id)) continue
                newChildIds.add(clonedChildId)

                val matchingKeys = oldMap.entries.filter { it.value == oldChildId }.map { it.key }
                var hasSubKey = false
                for (key in matchingKeys) {
                    newIdMap[key] = clonedChildId
                    if (key.startsWith("sub_")) {
                        hasSubKey = true
                        val idx = key.removePrefix("sub_").toIntOrNull()
                        if (idx != null && idx >= nextSubIdx) {
                            nextSubIdx = idx + 1
                        }
                    }
                }
                if (!hasSubKey) {
                    while ("sub_$nextSubIdx" in newIdMap) {
                        nextSubIdx++
                    }
                    newIdMap["sub_$nextSubIdx"] = clonedChildId
                    nextSubIdx++
                }
                // 同时将旧真实 UUID 字符串映射到新克隆的子代理 UUID，兼容历史消息中写了旧 UUID 的对话
                newIdMap[oldChildId.toString()] = clonedChildId
            }

            val baseConfig = rawFork.config ?: me.rerere.rikkahub.data.model.ConversationConfig()
            rawFork.copy(
                config = baseConfig.copy(
                    childConversationIds = newChildIds,
                    deletedChildConversationIds = emptySet(),
                    subAgentIdMap = newIdMap,
                )
            )
        } else {
            rawFork
        }

        persistForkConversation(forkConversation)
        memoryConsolidationScheduler.onConversationForked(forkConversation)
        pluginBridge.emit("conversation.fork", kotlinx.serialization.json.buildJsonObject {
            put("conversationId", forkConversation.id.toString())
            put("sourceConversationId", conversationId.toString())
            put("messageId", messageId.toString())
        })
        forkConversation
    }

    /**
     * 最小 fork：只保留「目标消息之前的最后一份压缩摘要 .. 目标消息」这一段的**当前分支**，
     * 丢掉全部历史版本、全部子代理（不克隆、不保留编号映射）。
     *
     * 新对话的内容正好等于模型现在看到的那一段（[limitContext] 就是从最后一份摘要开始取的），
     * 所以成本只跟尾部长度有关，不再跟整段对话长度有关；克隆子代理那一大坨也一并消失。
     *
     * 目标消息之前没有摘要时抛 [BadRequestException]，UI 侧据此把入口灰掉。
     */
    suspend fun forkMinimalFromCheckpoint(
        conversationId: Uuid,
        messageId: Uuid,
    ): Conversation = withContext(Dispatchers.IO) {
        val currentConversation = getConversationFlow(conversationId).value
        val nodes = currentConversation.messageNodes
        val targetNodeIndex = nodes.indexOfFirst { node -> node.messages.any { it.id == messageId } }
        if (targetNodeIndex == -1) {
            throw NotFoundException("Message not found")
        }
        val checkpointIndex = (targetNodeIndex downTo 0)
            .firstOrNull { nodes[it].currentMessage.isContextCheckpoint }
            ?: throw BadRequestException("No context checkpoint before this message")

        val copiedNodes = nodes.subList(checkpointIndex, targetNodeIndex + 1).map { node ->
            val current = node.currentMessage
            MessageNode(
                id = Uuid.random(),
                messages = listOf(
                    current.copy(parts = current.parts.map { part -> part.copyWithForkedFileUrl() })
                ),
                selectIndex = 0,
            )
        }

        val existingTitles = conversationRepo.getTitlesOfAssistant(currentConversation.assistantId)
        val forkConversation = Conversation(
            id = Uuid.random(),
            assistantId = currentConversation.assistantId,
            title = forkConversationTitle(currentConversation.title, existingTitles),
            messageNodes = copiedNodes,
            customSystemPrompt = currentConversation.customSystemPrompt,
            modeInjectionIds = currentConversation.modeInjectionIds,
            lorebookIds = currentConversation.lorebookIds,
            // 抛弃一切子代理：清空编号映射，绝不留下指向源对话的悬空映射（否则「返回主对话」会跳回源对话）
            config = null,
            workspaceCwd = currentConversation.workspaceCwd,
            folderId = currentConversation.folderId,
        )

        persistForkConversation(forkConversation)
        memoryConsolidationScheduler.onConversationForked(forkConversation)
        pluginBridge.emit("conversation.fork", kotlinx.serialization.json.buildJsonObject {
            put("conversationId", forkConversation.id.toString())
            put("sourceConversationId", conversationId.toString())
            put("messageId", messageId.toString())
            put("minimal", true)
        })
        forkConversation
    }

    /**
     * fork 时克隆一个子代理会话到 [clonedChildId]，归属改到 [newParentId]。
     *
     * - 源子代理还在内存里（有未落库的改动）时走内存克隆，保证不丢最新内容；
     * - 否则直接搬数据库行，正文一个字节都不解析（原来是整段读出来解析成对象、再序列化写回）。
     *
     * 两种路径都不进 [sessionManager]：克隆出来的会话没人引用，建常驻 session 会永久驻留内存。
     */
    private suspend fun cloneChildConversation(
        sourceChildId: Uuid,
        clonedChildId: Uuid,
        newParentId: Uuid,
    ): Boolean {
        val inMemory = sessionManager.get(sourceChildId)?.takeIf { it.isInitialized }?.state?.value
        if (inMemory != null) {
            val clonedChild = inMemory.copy(
                id = clonedChildId,
                messageNodes = inMemory.messageNodes.map { node ->
                    node.copy(
                        id = Uuid.random(),
                        messages = node.messages.map { msg ->
                            msg.copy(parts = msg.parts.map { part -> part.copyWithForkedFileUrl() })
                        }
                    )
                },
                config = (inMemory.config ?: me.rerere.rikkahub.data.model.ConversationConfig()).copy(
                    parentConversationId = newParentId,
                    childConversationIds = emptySet(),
                    deletedChildConversationIds = emptySet(),
                    subAgentIdMap = emptyMap(),
                ),
            )
            persistForkConversation(clonedChild)
            return true
        }

        val summary = conversationRepo.getConversationSummariesByIds(listOf(sourceChildId))[sourceChildId]
            ?: return false
        val clonedConfig = (summary.config ?: me.rerere.rikkahub.data.model.ConversationConfig()).copy(
            parentConversationId = newParentId,
            childConversationIds = emptySet(),
            deletedChildConversationIds = emptySet(),
            subAgentIdMap = emptyMap(),
        )
        conversationRepo.cloneConversationRows(
            sourceId = sourceChildId,
            newId = clonedChildId,
            title = summary.title,
            config = me.rerere.rikkahub.utils.JsonInstant.encodeToString(clonedConfig),
        )
        return true
    }

    /**
     * 新会话只落库、不进 [sessionManager]：fork 主对话与克隆子代理用。
     *
     * 走 [saveConversation] 会用 `getOrCreate` 建一个没人引用的常驻 session（refCount 恒为 0，
     * 永远不触发空闲回收），fork 一次就是 1+N 份完整节点树永久驻留内存。
     */
    private suspend fun persistForkConversation(conversation: Conversation) {
        val settings = settingsStore.awaitLoaded()
        val prepared = sanitizeBase64Images(
            pluginBridge.conversationBeforeSave(
                conversation.bindConfig(settings).fillModelSnapshots(settings),
                PluginCtx(
                    task = "other",
                    assistantId = conversation.assistantId,
                    conversationId = conversation.id,
                    isSubAgent = conversation.config?.parentConversationId != null,
                    parentConversationId = conversation.config?.parentConversationId,
                    workspaceId = conversation.config?.workspaceId,
                ),
            )
        ).copy(newConversation = false)
        conversationRepo.upsertConversation(prepared, dirtyFromNodeIndex = 0)
    }

    suspend fun selectMessageNode(
        conversationId: Uuid,
        nodeId: Uuid,
        selectIndex: Int
    ) {
        val currentConversation = getConversationFlow(conversationId).value
        val targetNode = currentConversation.messageNodes.firstOrNull { it.id == nodeId }
            ?: throw NotFoundException("Message node not found")

        if (selectIndex !in targetNode.messages.indices) {
            throw BadRequestException("Invalid selectIndex")
        }

        if (targetNode.selectIndex == selectIndex) {
            return
        }

        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (node.id == nodeId) {
                node.copy(selectIndex = selectIndex)
            } else {
                node
            }
        }

        saveConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        messageId: Uuid,
        failIfMissing: Boolean = true,
    ) {
        val currentConversation = getConversationFlow(conversationId).value
        val updatedConversation = buildConversationAfterMessageDelete(currentConversation, messageId)

        if (updatedConversation == null) {
            if (failIfMissing) {
                throw NotFoundException("Message not found")
            }
            return
        }

        saveConversation(conversationId, updatedConversation)
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        message: UIMessage,
    ) {
        deleteMessage(conversationId, message.id, failIfMissing = false)
    }

    private fun buildConversationAfterMessageDelete(
        conversation: Conversation,
        messageId: Uuid,
    ): Conversation? {
        val targetNodeIndex = conversation.messageNodes.indexOfFirst { node ->
            node.messages.any { it.id == messageId }
        }
        if (targetNodeIndex == -1) {
            return null
        }

        val updatedNodes = conversation.messageNodes.mapIndexedNotNull { index, node ->
            if (index != targetNodeIndex) {
                return@mapIndexedNotNull node
            }

            val nextMessages = node.messages.filterNot { it.id == messageId }
            if (nextMessages.isEmpty()) {
                return@mapIndexedNotNull null
            }

            val nextSelectIndex = node.selectIndex.coerceAtMost(nextMessages.lastIndex)
            node.copy(
                messages = nextMessages,
                selectIndex = nextSelectIndex,
            )
        }

        return conversation.copy(messageNodes = updatedNodes)
    }

    private fun UIMessagePart.copyWithForkedFileUrl(): UIMessagePart {
        fun copyLocalFileIfNeeded(url: String): String {
            if (!url.startsWith("file:")) return url
            val copied = filesManager.createChatFilesByContents(listOf(url.toUri())).firstOrNull()
            return copied?.toString() ?: url
        }

        return when (this) {
            is UIMessagePart.Image -> copy(url = copyLocalFileIfNeeded(url))
            is UIMessagePart.Document -> copy(url = copyLocalFileIfNeeded(url))
            is UIMessagePart.Video -> copy(url = copyLocalFileIfNeeded(url))
            is UIMessagePart.Audio -> copy(url = copyLocalFileIfNeeded(url))
            else -> this
        }
    }

    fun clearTranslationField(conversationId: Uuid, messageId: Uuid) {
        val currentConversation = getConversationFlow(conversationId).value
        val updatedNodes = currentConversation.messageNodes.map { node ->
            if (node.messages.any { it.id == messageId }) {
                val updatedMessages = node.messages.map { msg ->
                    if (msg.id == messageId) {
                        msg.copy(translation = null)
                    } else {
                        msg
                    }
                }
                node.copy(messages = updatedMessages)
            } else {
                node
            }
        }

        updateConversation(conversationId, currentConversation.copy(messageNodes = updatedNodes))
    }

    // 停止当前会话生成任务（不清理会话缓存）
    // suppressedByParentAgent = true 表示由主代理主动调用 conversation_stop / delete / interrupt 停止，无需再发中断通知给主代理；
    // suppressedByParentAgent = false 表示由人类用户在 UI 手动点击停止，若为后台子代理需通知主代理“已被用户中断”。
    suspend fun stopGeneration(conversationId: Uuid, suppressedByParentAgent: Boolean = false) {
        // 只发取消信号并把收尾丢到后台：工具可能不响应取消，join 住会让 UI 的停止按钮、悬浮窗、
        // Web 与插件的停止全部卡死。「等任务退出 + 补写被打断工具的状态」由 stopCleanupJobs 在后台完成。
        stopGenerationNow(conversationId, suppressedByParentAgent)
    }

    /**
     * 阻塞版停止：取消后等生成任务真正退出再补写被打断工具的状态。
     * [timeoutMs] 为空表示一直等；非空时超时返回 false（调用方据此决定是否继续，例如删除子代理时放弃删除）。
     */
    suspend fun stopGenerationAndWait(
        conversationId: Uuid,
        suppressedByParentAgent: Boolean = false,
        timeoutMs: Long? = null,
    ): Boolean {
        val jobs = cancelGenerationJobs(conversationId, suppressedByParentAgent)
        if (jobs.isEmpty()) return true
        val joined = if (timeoutMs == null) {
            jobs.forEach { it.join() }
            true
        } else {
            withTimeoutOrNull(timeoutMs) {
                jobs.forEach { it.join() }
                true
            } ?: false
        }
        if (!joined) return false
        finishInterruptedPendingTools(conversationId)
        return true
    }

    /**
     * 立即停止：发出取消信号后马上返回，不等生成任务真正退出（任务可能卡在不响应取消的工具或落库收尾上）。
     * 「等任务退出 + 补写被打断工具的状态」留在后台完成，该会话的下一轮开始前会先等它结束。
     * 供主代理的 `conversation_stop` 与 `conversation_send(interrupt=true)` 使用。
     */
    fun stopGenerationNow(conversationId: Uuid, suppressedByParentAgent: Boolean = false) {
        val jobs = cancelGenerationJobs(conversationId, suppressedByParentAgent)
        if (jobs.isEmpty()) return
        val previousCleanup = stopCleanupJobs[conversationId]
        val cleanup = appScope.launch(start = CoroutineStart.LAZY) {
            previousCleanup?.join()
            jobs.joinAll()
            finishInterruptedPendingTools(conversationId)
        }
        stopCleanupJobs[conversationId] = cleanup
        cleanup.invokeOnCompletion { stopCleanupJobs.remove(conversationId, cleanup) }
        cleanup.start()
    }

    /** 让该会话所属工作区上正在进行的终端等待立刻收手；解析不到工作区时保守地取消全部等待。 */
    private fun cancelTerminalWaits(conversationId: Uuid) {
        runCatching {
            val manager = getKoin().get<WorkspaceTerminalSessionManager>()
            val workspaceId = sessionManager.get(conversationId)?.state?.value?.assistantId
                ?.let { settingsStore.settingsFlow.value.getAssistantById(it)?.workspaceId?.toString() }
            manager.cancelWaits(workspaceId = workspaceId)
        }.onFailure {
            Log.w(TAG, "cancelTerminalWaits failed for $conversationId", it)
        }
    }

    private fun cancelGenerationJobs(conversationId: Uuid, suppressedByParentAgent: Boolean): List<Job> {
        // 先让这个会话工作区上正在进行的终端等待立刻收手（不杀终端，只是不等了），
        // 否则只能等它自己结束，或者从外面把终端砍掉
        cancelTerminalWaits(conversationId)
        synchronized(subAgentNotificationLock) {
            parentSubAgentNotifyJobs.remove(conversationId)?.cancel()
            if (suppressedByParentAgent) {
                pendingBackgroundSubAgents.values.forEach { it.remove(conversationId) }
                subAgentWatchJobs.remove(conversationId)?.cancel()
                subAgentStoppedByAgent.add(conversationId)
            } else {
                subAgentStoppedByUser.add(conversationId)
            }
        }
        val session = sessionManager.get(conversationId) ?: return emptyList()
        return synchronized(session) {
            session.messageQueue.pause()
            session.cancelJobs()
        }.also {
            notifySubAgentStateChanged(conversationId)
        }
    }

    // ---- 子对话（Sub-Agent）操控与实时状态 ----

    fun extractPendingApprovalTools(
        conversation: Conversation,
        settings: me.rerere.rikkahub.data.datastore.Settings = settingsStore.settingsFlow.value,
    ): List<SubConversationPendingToolInfo> {
        val currentMsgs = conversation.currentMessages
        if (currentMsgs.none { it.pendingToolsCached().isNotEmpty() }) return emptyList()
        val childAssistant = settings.getAssistantOf(conversation)
        val mcpServerNameToId = settings.mcpServers.associate { it.commonOptions.name to it.id }
        val result = ArrayList<SubConversationPendingToolInfo>(2)
        for (msg in currentMsgs) {
            for (tool in msg.pendingToolsCached()) {
                val allowUser = childAssistant.requiresSubAgentUserApproval(tool.toolName, mcpServerNameToId)
                val allowAgent = childAssistant.requiresSubAgentAgentApproval(tool, mcpServerNameToId)
                result.add(
                    SubConversationPendingToolInfo(
                        toolCallId = tool.toolCallId,
                        toolName = tool.toolName,
                        input = tool.input,
                        allowUserApproval = allowUser || !allowAgent,
                        allowAgentApproval = allowAgent,
                    )
                )
            }
        }
        return result
    }

    /**
     * @param persisted 调用方已从数据库读出的会话。会话停止生成约 5 秒后会被移出内存（或只剩未初始化的占位壳），
     * 这时内存里没有消息可看；不传它的话，停在待审批 / 失败 / 被中断的子代理都会被报成 idle。
     */
    fun getConversationRuntimeStatus(conversationId: Uuid, persisted: Conversation? = null): Pair<String, String?> {
        val session = sessionManager.get(conversationId)
        val conv = session?.takeIf { it.isInitialized }?.state?.value
            ?: persisted
            ?: session?.state?.value
            ?: return "idle" to null
        val pendingTools = extractPendingApprovalTools(conv)
        val queueState = session?.messageQueue?.state?.value
        val isGen = isSubConversationBusy(
            isGenerating = session?.isGenerating == true,
            isSubmitting = session?.submittingMessage != null,
            queuedCount = queueState?.messages?.size ?: 0,
            queuePaused = queueState?.paused == true,
            hasPendingApproval = pendingTools.isNotEmpty(),
        )
        val lastMsg = conv.currentMessages.lastOrNull()
        val hasFailedError = subAgentTurnErrors.containsKey(conversationId) ||
            (lastMsg?.role == MessageRole.ASSISTANT && lastMsg.startsWithTextPrefix("⚠️ 子代理执行失败:"))
        val wasInterruptedByUser = subAgentStoppedByUser.contains(conversationId) ||
            (lastMsg?.role == MessageRole.ASSISTANT && lastMsg.getTools().any { tool ->
                tool.output.any { part -> part is UIMessagePart.Text && part.text.contains("\"status\":\"cancelled\"") }
            })
        // 主代理主动掐断的：没有报错、没有 cancelled 工具输出，历史上会落进 idle 被当成正常结束
        val wasInterruptedByAgent = subAgentStoppedByAgent.contains(conversationId)
        // 步数耗尽：GenerationLoop 在有正文时不会追加任何提示文本，只能靠回调记下的集合；文本兜底只覆盖无正文的情况
        val hitStepLimit = subAgentStepLimitHit.contains(conversationId) ||
            (lastMsg?.role == MessageRole.ASSISTANT && lastMsg.toText().contains("已达到单轮工具调用步数上限"))
        val status = when {
            isGen -> "running"
            pendingTools.isNotEmpty() -> {
                if (pendingTools.any { it.allowAgentApproval }) "waiting_approval" else "waiting_user_approval"
            }
            hasFailedError -> "failed"
            wasInterruptedByUser -> "interrupted_by_user"
            wasInterruptedByAgent -> "interrupted_by_agent"
            hitStepLimit -> "incomplete"
            queueState?.paused == true -> "paused"
            else -> "idle"
        }
        return status to session?.processingStatus?.value
    }

    /**
     * 子代理的粗粒度三值状态，供 UI 面板、抽屉与 `conversation_read` 总览共用同一套判据。
     *
     * - [SubAgentState.Active]：还在跑，或停在需要有人（用户 / 主代理）审批的地方
     * - [SubAgentState.Failed]：这一支没干净结束 —— 报错、被用户停、被主代理掐断、步数耗尽
     * - [SubAgentState.Done]：正常结束，不需要再管
     */
    fun subAgentState(conversationId: Uuid, persisted: Conversation? = null): SubAgentState =
        when (getConversationRuntimeStatus(conversationId, persisted).first) {
            "running", "waiting_approval", "waiting_user_approval", "paused" -> SubAgentState.Active
            "failed", "interrupted_by_user", "interrupted_by_agent", "incomplete" -> SubAgentState.Failed
            else -> SubAgentState.Done
        }

    /**
     * 带后代 rollup 的 [subAgentState]：嵌套最多到父子孙三层，所以只看一层后代即可。
     *
     * 后代有 [SubAgentState.Active] → 自己也算 Active（它自己派发的活还没干完）；
     * 后代有 [SubAgentState.Failed] 且自己已结束 → 算 Failed（这一支有东西没干净结束）。
     *
     * [persisted] / [nestedSummaries] 用于让空闲会话走轻量摘要，不必为了判活跃把会话加载进内存。
     */
    suspend fun subAgentTreeState(
        conversationId: Uuid,
        persisted: Conversation? = null,
        nestedSummaries: Map<Uuid, Conversation> = emptyMap(),
    ): SubAgentState {
        val own = subAgentState(conversationId, persisted)
        if (own == SubAgentState.Active) return SubAgentState.Active
        val conv = persisted ?: getOrLoadConversation(conversationId) ?: return own
        val childIds = conv.allChildConversationIds - conv.config?.deletedChildConversationIds.orEmpty()
        if (childIds.isEmpty()) return own
        var sawFailed = own == SubAgentState.Failed
        for (childId in childIds) {
            when (subAgentState(childId, nestedSummaries[childId])) {
                SubAgentState.Active -> return SubAgentState.Active
                SubAgentState.Failed -> sawFailed = true
                SubAgentState.Done -> Unit
            }
        }
        return if (sawFailed) SubAgentState.Failed else SubAgentState.Done
    }

    /** 带着 [reply] 的排队消息是否因会话停在待审批工具上而发不出去（与 [dispatchNextQueuedMessage] 的判断一致）。 */
    private fun isQueuedReplyBlockedByApproval(
        session: ConversationSession,
        reply: CompletableDeferred<String?>,
    ): Boolean {
        if (session.getJob() != null || session.submittingMessage != null) return false
        if (session.messageQueue.state.value.messages.none { it.reply === reply }) return false
        return session.state.value.currentMessages.any { message ->
            message.parts.any { it is UIMessagePart.Tool && it.isPending }
        }
    }

    /**
     * 复制自己为子代理时，用父对话当前的消息树生成子代理的初始消息节点：
     * - `task`：砍掉最后一条 user 节点及其后的所有节点（历史止于上一条助手消息）；
     * - `full`：保留全部，但末尾助手消息里**未执行**的工具部件（含本次派发调用本身与其他并行调用）一律删掉，
     *   删到没有内容时整条砍掉。
     * 每个节点只取当前选中的分支，节点 id 重新生成，附件深拷贝（避免父对话删除时连带删掉子代理还在用的文件）。
     */
    private fun buildSelfForkNodes(parent: Conversation, mode: String): List<MessageNode> {
        val nodes = parent.messageNodes
        val kept: List<MessageNode> = if (mode == "full") {
            val last = nodes.lastOrNull()
            if (last == null) {
                emptyList()
            } else {
                val current = last.currentMessage
                val keptParts = current.parts.filterNot { part ->
                    part is UIMessagePart.Tool && !part.isExecuted
                }
                val hasContent = keptParts.any { part ->
                    part !is UIMessagePart.Text || part.text.isNotBlank()
                }
                if (hasContent) {
                    nodes.dropLast(1) + last.copy(messages = listOf(current.copy(parts = keptParts)))
                } else {
                    nodes.dropLast(1)
                }
            }
        } else {
            val lastUserIndex = nodes.indexOfLast { it.role == MessageRole.USER }
            if (lastUserIndex <= 0) emptyList() else nodes.subList(0, lastUserIndex)
        }
        return kept.map { node ->
            val current = node.currentMessage
            MessageNode(
                id = Uuid.random(),
                messages = listOf(
                    current.copy(parts = current.parts.map { part -> part.copyWithForkedFileUrl() })
                ),
                selectIndex = 0,
            )
        }
    }

    /**
     * 主对话通过 `conversation_send` 工具创建或向子对话发送一条普通用户指令（[MessageRole.USER]）。
     * 在子对话视角中，它只是一条标准对话，收到用户指令后正常调用工具并回复。
     */
    suspend fun sendToSubConversation(
        parentConversationId: Uuid,
        targetConversationId: Uuid? = null,
        preallocatedNewTargetId: Uuid? = null,
        targetAssistantId: Uuid? = null,
        title: String? = null,
        message: String,
        wait: Boolean = true,
        timeoutMs: Long = 60_000L,
        interrupt: Boolean = false,
        maxStepsOverride: Int? = null,
        // "task" / "full"：复制主对话上下文作为新子代理的初始历史（复制自己为子代理）；null 表示普通新建
        forkContext: String? = null,
        // 为真时（主代理的 conversation_send）：需要开新一轮而并发名额已满就抛 SubAgentConcurrencyLimitException，不排队。
        // 为假时（插件接口）保持原行为：照常发送，名额满了在并发池里排队
        rejectWhenAtCapacity: Boolean = false,
    ): SubConversationSendResult {
        require(message.isNotBlank()) { "message must not be blank" }
        require(targetConversationId != parentConversationId) {
            "Cannot send sub-agent message to the current parent conversation itself ($parentConversationId)"
        }

        val targetId = targetConversationId ?: preallocatedNewTargetId ?: Uuid.random()
        val isCreatingNew = targetConversationId == null
        // 若是新建子代理，在进入任何挂起 I/O 前确保已在内存中同步分配 sub_N 编号，严格保证并发调用顺序
        val preassignedLogicalId = if (isCreatingNew) {
            reserveChildConversationIdImmediate(parentConversationId, targetId)
        } else null

        var childPersistedOrExisting = !isCreatingNew
        try {
        val settings = settingsStore.awaitLoaded()
        val parentConversation = (getOrLoadConversation(parentConversationId)
            ?: getConversationFlow(parentConversationId).value).bindConfig(settings)
        val parentStoredAssistant = settings.getStoredAssistantOf(parentConversation)
        val parentEffectiveAssistant = settings.getAssistantOf(parentConversation)

        // 若传入了 targetConversationId（追问已有子代理），强制校验其必须属于当前主对话派生的子代理，严禁触碰普通用户对话
        if (targetConversationId != null) {
            val existingTarget = getOrLoadConversation(targetConversationId)
                ?: error("Sub-agent conversation not found: $targetConversationId")
            val isOwnedSubAgent = existingTarget.config?.parentConversationId == parentConversationId ||
                (targetConversationId in parentConversation.config?.childConversationIds.orEmpty() && existingTarget.config?.parentConversationId != null)
            require(isOwnedSubAgent) {
                "Permission denied: conversation $targetConversationId is not a sub-agent of the current conversation"
            }
        }

        // 解析子代理绑定的目标助手（按传入的 assistant_id 匹配已勾选绑定的子代理助手）
        if (targetConversationId == null && targetAssistantId != null) {
            val allowedIds = parentStoredAssistant.effectiveSubAgentIds
            require(allowedIds.isEmpty() || targetAssistantId in allowedIds || targetAssistantId == parentStoredAssistant.id) {
                "Permission denied: assistant $targetAssistantId is not bound as an authorized sub-agent of the current assistant"
            }
        }
        val resolvedSubAssistant = (targetAssistantId?.let { settings.getAssistantById(it) })
            ?: (parentStoredAssistant.effectiveSubAgentIds.firstOrNull { id -> settings.assistants.any { it.id == id } }
                ?.let { settings.getAssistantById(it) })
            ?: parentEffectiveAssistant
        val resolvedSubModel = settings.findModelById(resolvedSubAssistant.chatModelId ?: settings.chatModelId)
        val builtInSearch = resolvedSubModel != null && BuiltInTools.Search in resolvedSubModel.tools
        val parentWorkspaceId = parentConversation.config?.workspaceId ?: parentEffectiveAssistant.workspaceId
        val sharedWorkspaceId = if (parentStoredAssistant.subAgentShareWorkspace) {
            parentWorkspaceId ?: resolvedSubAssistant.workspaceId
        } else {
            resolvedSubAssistant.workspaceId
        }
        val sharedWorkspaceCwd = if (parentStoredAssistant.subAgentShareWorkspace && sharedWorkspaceId == parentWorkspaceId) {
            parentConversation.workspaceCwd
        } else {
            null
        }
        val subEnabledSkills = resolvedSubAssistant.enabledSkills

        // 并发上限：本条消息需要开新一轮（新建子代理，或目标既没在运行也没停在待审批）时先占名额，占不到直接拒绝。
        // 给运行中的子代理插话 / 打断改派不需要新名额；停在待审批的子代理消息只会排队，等审批处理完再说
        if (rejectWhenAtCapacity) {
            val existingSession = sessionManager.get(targetId)
            val alreadyBusy = existingSession?.getJob() != null || existingSession?.submittingMessage != null
            val blockedByApproval = !isCreatingNew &&
                getOrLoadConversation(targetId)?.currentMessages?.any { msg ->
                    msg.parts.any { it is UIMessagePart.Tool && it.isPending }
                } == true
            if (!alreadyBusy && !blockedByApproval) {
                val admission = subAgentConcurrencyPool.tryAdmit(
                    parentId = parentConversationId,
                    childId = targetId,
                    limit = parentStoredAssistant.subAgentMaxConcurrency,
                )
                if (!admission.admitted) {
                    throw SubAgentConcurrencyLimitException(admission.limit, admission.occupied)
                }
            }
        }

        val targetSession = sessionManager.getOrCreate(targetId)
        // 持有引用计数，防止 5 秒空闲定时器在排队或刚创建期间将子代理会话从内存卸载
        targetSession.acquire()
        var releaseHandledByReply = false

        try {
            // 将父子注册与子对话初始落库放在 NonCancellable 中原子完成，确保绝不会出现「已启动后台子代理但未落库 / 映射丢失」的幽灵态
            val logicalId = withContext(NonCancellable) {
                val resolvedLogicalId = registerChildConversation(parentConversationId, targetId, preassignedLogicalId)

                // 初始化或创建子对话
                targetSession.initialize {
                    loadConversation(targetId) ?: run {
                        val subConfig = me.rerere.rikkahub.data.model.ConversationConfig(
                            chatModelId = resolvedSubModel?.id ?: resolvedSubAssistant.chatModelId,
                            reasoningLevel = resolvedSubAssistant.reasoningLevel,
                            enableWebSearch = resolvedSubAssistant.enableWebSearch,
                            builtInSearch = builtInSearch,
                            mcpServers = resolvedSubAssistant.mcpServers,
                            workspaceId = sharedWorkspaceId,
                            enabledSkills = subEnabledSkills,
                            disabledWorkspaceTools = resolvedSubAssistant.disabledWorkspaceTools,
                            enableSecretKeyAlias = resolvedSubAssistant.enableSecretKeyAlias || parentEffectiveAssistant.enableSecretKeyAlias,
                            enableAskKeyTool = false,
                            childConversationIds = emptySet(),
                            parentConversationId = parentConversationId,
                            autoApproveTools = false,
                            subAgentMaxStepsOverride = maxStepsOverride,
                        )
                        val fallbackTitle = message.lineSequence().firstOrNull()?.trim()?.take(16)?.ifBlank { null }
                            ?: "子代理-$resolvedLogicalId"
                        Conversation(
                            id = targetId,
                            assistantId = resolvedSubAssistant.id,
                            title = (title?.trim()?.ifBlank { null } ?: fallbackTitle).let {
                                if (forkContext != null) it.withForkPrefix() else it
                            },
                            messageNodes = forkContext?.let { buildSelfForkNodes(parentConversation, it) } ?: emptyList(),
                            customSystemPrompt = if (resolvedSubAssistant.id == parentConversation.assistantId) {
                                parentConversation.customSystemPrompt
                            } else {
                                null
                            },
                            modeInjectionIds = resolvedSubAssistant.modeInjectionIds,
                            lorebookIds = resolvedSubAssistant.lorebookIds,
                            config = subConfig,
                            workspaceCwd = sharedWorkspaceCwd,
                            folderId = if (resolvedSubAssistant.id == parentConversation.assistantId) {
                                parentConversation.folderId
                            } else {
                                null
                            },
                        )
                    }
                }

                // 确保子对话配置了最新工具/步数限制状态，并立即落库防止成为未持久化空壳
                val existingChild = targetSession.state.value
                val updatedChildTitle = (title?.trim()?.takeIf { it.isNotEmpty() }
                    ?: existingChild.title.takeIf { it.isNotBlank() && !it.startsWith("Sub-", ignoreCase = true) }
                    ?: "子代理-$resolvedLogicalId").let {
                    if (forkContext != null) it.withForkPrefix() else it
                }
                val baseChildConfig = existingChild.config ?: me.rerere.rikkahub.data.model.ConversationConfig(
                    chatModelId = resolvedSubModel?.id ?: resolvedSubAssistant.chatModelId,
                    reasoningLevel = resolvedSubAssistant.reasoningLevel,
                    builtInSearch = builtInSearch,
                    enableAskKeyTool = false,
                )
                val updatedChildConfig = baseChildConfig.copy(
                    parentConversationId = existingChild.config?.parentConversationId ?: parentConversationId,
                    workspaceId = existingChild.config?.workspaceId ?: sharedWorkspaceId,
                    childConversationIds = emptySet(),
                    deletedChildConversationIds = emptySet(),
                    subAgentIdMap = emptyMap(),
                    disabledWorkspaceTools = resolvedSubAssistant.disabledWorkspaceTools,
                    enableSecretKeyAlias = resolvedSubAssistant.enableSecretKeyAlias || parentEffectiveAssistant.enableSecretKeyAlias,
                    mcpServers = resolvedSubAssistant.mcpServers,
                    enabledSkills = subEnabledSkills,
                    enableWebSearch = resolvedSubAssistant.enableWebSearch,
                    autoApproveTools = false,
                    subAgentMaxStepsOverride = maxStepsOverride,
                )
                val updatedChild = existingChild.copy(
                    assistantId = if (targetConversationId == null) resolvedSubAssistant.id else existingChild.assistantId,
                    title = updatedChildTitle,
                    config = updatedChildConfig,
                )
                if (
                    !conversationRepo.existsConversationById(targetId) ||
                    updatedChild != existingChild
                ) {
                    saveConversation(targetId, updatedChild)
                } else if (!targetSession.isInitialized) {
                    targetSession.initialize { updatedChild.copy(newConversation = false) }
                }
                childPersistedOrExisting = true
                if (forkContext != null) {
                    // 复制过来的历史在父对话里已经整理过，避免在子代理里被重复整理进同一个记忆库
                    runCatching { memoryConsolidationScheduler.onConversationForked(targetSession.state.value) }
                }
                resolvedLogicalId
            }

            val childAssistant = settings.getAssistantOf(targetSession.state.value)
            val childModel = settings.getChatModelOf(targetSession.state.value)
            val childAssistantName = childAssistant.name.ifBlank { context.getString(R.string.assistant_page_default_assistant) }
            val childModelName = childModel?.displayName

            // 开启新一轮消息前，清除该子代理上一轮可能残留的未消费后台通知
            markSubAgentResultConsumed(parentConversationId, targetId)
            subAgentTurnErrors.remove(targetId)
            subAgentStoppedByUser.remove(targetId)
            subAgentStoppedByAgent.remove(targetId)
            subAgentStepLimitHit.remove(targetId)

            // 打断只发取消信号，不等旧一轮退出；新消息会在旧一轮退出后作为新一轮发出
            val didInterrupt = interrupt && targetSession.isGenerating
            if (didInterrupt) {
                stopGenerationNow(targetId, suppressedByParentAgent = true)
            }

            val replyDeferred = CompletableDeferred<String?>()
            replyDeferred.invokeOnCompletion {
                subAgentConcurrencyPool.releaseReservation(parentConversationId, targetId)
                targetSession.release()
                Unit
            }
            releaseHandledByReply = true

            // 入队后立即尝试开新一轮。本条消息仍留在队列里，说明没能开成：
            // 目标正在运行（会在它下一个步骤边界作为插话并入）、停在待审批，或打断后旧一轮尚未退出
            val startedOwnTurn = synchronized(targetSession) {
                targetSession.messageQueue.resume()
                targetSession.messageQueue.enqueue(
                    parts = if (forkContext != null) {
                        // 只在派发自己那一次挂系统通知；后续追问走正常路径，不带
                        listOf(UIMessagePart.Text(SELF_FORK_SYSTEM_NOTE), UIMessagePart.Text(message))
                    } else {
                        listOf(UIMessagePart.Text(message))
                    },
                    answer = true,
                    reply = replyDeferred,
                )
                dispatchNextQueuedMessage(targetId)
                targetSession.messageQueue.state.value.messages.none { it.reply === replyDeferred }
            }

            // 本条消息没有（或尚未）作为独立一轮跑完时的返回：登记后台通知后立即带当前状态返回，不阻塞主代理
            fun backgroundResult(): SubConversationSendResult {
                val delivery = when {
                    // 打断后本条消息会开新一轮；旧一轮收尾前的瞬时状态（残留的待审批 / 已取消）不代表本条消息
                    didInterrupt -> null
                    isQueuedReplyBlockedByApproval(targetSession, replyDeferred) -> "blocked_by_approval"
                    targetSession.messageQueue.state.value.messages.any { it.reply === replyDeferred } -> "queued"
                    else -> null
                }
                registerBackgroundSubAgentWatch(
                    parentConversationId = parentConversationId,
                    targetId = targetId,
                    logicalId = logicalId,
                    replyDeferred = replyDeferred,
                    allowInspect = parentEffectiveAssistant.subAgentAllowInspect,
                    allowToolDetails = parentEffectiveAssistant.subAgentAllowInspect && !parentEffectiveAssistant.subAgentApproveInspect,
                )
                val (status, procStatus) = getConversationRuntimeStatus(targetId)
                return SubConversationSendResult(
                    conversationId = targetId,
                    logicalId = logicalId,
                    title = targetSession.state.value.title,
                    status = if (status == "idle" || didInterrupt) "running" else status,
                    timedOut = false,
                    reply = null,
                    pendingApprovalTools = extractPendingApprovalTools(targetSession.state.value, settings),
                    processingStatus = procStatus,
                    assistantId = childAssistant.id,
                    assistantName = childAssistantName,
                    modelName = childModelName,
                    delivery = delivery,
                )
            }

            // 等待几毫秒确保后台协程已将 USER 消息写入会话并落库，杜绝异步返回瞬间 total_messages == 0
            withTimeoutOrNull(1_500L) {
                while (
                    targetSession.state.value.messageNodes.isEmpty() &&
                    !replyDeferred.isCompleted &&
                    (targetSession.submittingMessage != null || targetSession.messageQueue.state.value.messages.isNotEmpty() || targetSession.isGenerating)
                ) {
                    delay(15)
                }
            }

            // 不等待；或本条消息没有开成新一轮（给运行中的子代理插话、停在待审批）：排上队就返回，绝不陪等。
            // 打断也一样立即返回：旧一轮退出后本条消息会作为新一轮在后台发出，完成后由后台通知主代理。
            if (!wait || !startedOwnTurn || didInterrupt) {
                return backgroundResult()
            }

            // 等待时长完全由模型给出的 timeout_sec 决定：没有默认值，宿主也不设上限
            val boundedTimeout = timeoutMs.coerceAtLeast(1_000L)
            var wasCancelled = false
            var turnError: String? = null
            val completedReply = withTimeoutOrNull(boundedTimeout) {
                try {
                    val firstPass = replyDeferred.await()
                    // 若停在「仅用户审批 (waiting_user_approval)」，继续在剩余超时时间内等待用户点击批准并执行完毕
                    while (true) {
                        val curPending = extractPendingApprovalTools(targetSession.state.value, settings)
                        val onlyUserApproval = curPending.isNotEmpty() && curPending.none { it.allowAgentApproval }
                        val isStillGen = targetSession.isGenerating || targetSession.submittingMessage != null
                        if (!onlyUserApproval && !isStillGen) break
                        delay(120)
                    }
                    targetSession.state.value.currentMessages
                        .lastOrNull { it.role == MessageRole.ASSISTANT }
                        ?.toText() ?: firstPass
                } catch (e: CancellationException) {
                    if (subAgentStoppedByUser.contains(targetId)) {
                        wasCancelled = true
                        null
                    } else {
                        throw e
                    }
                } catch (err: Throwable) {
                    turnError = err.message ?: err.javaClass.simpleName
                    null
                }
            }

            val latestChild = targetSession.state.value
            val (runtimeStatus, procStatus) = getConversationRuntimeStatus(targetId)
            val pendingApprovals = extractPendingApprovalTools(latestChild, settings)
            val realError = subAgentTurnErrors[targetId] ?: turnError
            val isRunningOrUserApprovalTimeout = completedReply == null &&
                realError == null &&
                !wasCancelled &&
                (targetSession.isGenerating || runtimeStatus == "running" || runtimeStatus == "waiting_user_approval")

            if (isRunningOrUserApprovalTimeout) {
                registerBackgroundSubAgentWatch(
                    parentConversationId = parentConversationId,
                    targetId = targetId,
                    logicalId = logicalId,
                    replyDeferred = replyDeferred,
                    allowInspect = parentEffectiveAssistant.subAgentAllowInspect,
                    allowToolDetails = parentEffectiveAssistant.subAgentAllowInspect && !parentEffectiveAssistant.subAgentApproveInspect,
                )
            }

            val finalStatus = when {
                isRunningOrUserApprovalTimeout -> runtimeStatus
                pendingApprovals.any { it.allowAgentApproval } -> "waiting_approval"
                pendingApprovals.isNotEmpty() -> "waiting_user_approval"
                realError != null || runtimeStatus == "failed" -> "failed"
                wasCancelled || runtimeStatus == "interrupted_by_user" -> "interrupted_by_user"
                runtimeStatus == "interrupted_by_agent" -> "interrupted_by_agent"
                runtimeStatus == "incomplete" -> "incomplete"
                else -> "completed"
            }

            val latestAssistantText = latestChild.currentMessages
                .lastOrNull { it.role == MessageRole.ASSISTANT }
                ?.toText()

            // 同一套状态说明套两份正文：整轮全部正文（插件接口沿用）与只含最后几段的（给主代理的 conversation_send）
            fun replyWith(text: String?, completedText: String?): String? = when (finalStatus) {
                "failed" -> text?.takeIf { it.isNotBlank() } ?: "⚠️ 子代理执行失败: ${realError ?: "未知错误"}"
                "interrupted_by_user" -> buildString {
                    appendLine("⚠️ 子代理已被用户手动中断停止。")
                    if (!text.isNullOrBlank()) {
                        appendLine("中断前已生成内容：")
                        append(text)
                    }
                }.trim()
                "incomplete" -> buildString {
                    appendLine("⚠️ 子代理已用完本轮工具调用步数上限，任务没有做完。")
                    appendLine("需要的话请追问它继续，或重新派发。")
                    if (!text.isNullOrBlank()) {
                        appendLine("停下来之前已生成内容：")
                        append(text)
                    }
                }.trim()
                "interrupted_by_agent" -> buildString {
                    appendLine("⚠️ 子代理已被你（主代理）主动停止。")
                    if (!text.isNullOrBlank()) {
                        appendLine("停止前已生成内容：")
                        append(text)
                    }
                }.trim()
                else -> completedText?.takeIf { it.isNotBlank() } ?: text
            }
            val digest = buildSubConversationTurnDigest(latestChild.currentMessages)
            val finalReply = replyWith(latestAssistantText, completedReply)
            val recentReply = replyWith(digest.text, digest.text ?: completedReply)

            pluginBridge.emit("subagent.status", buildJsonObject {
                put("conversationId", targetId.toString())
                put("parentConversationId", parentConversationId.toString())
                put("logicalId", logicalId)
                put("status", finalStatus)
                put("timedOut", isRunningOrUserApprovalTimeout)
            })

            return SubConversationSendResult(
                conversationId = targetId,
                logicalId = logicalId,
                title = latestChild.title,
                status = finalStatus,
                timedOut = isRunningOrUserApprovalTimeout,
                reply = finalReply,
                recentReply = recentReply,
                totalTextSegments = digest.totalTextSegments,
                includedTextSegments = digest.textSegments.size,
                toolCallCount = digest.toolCallCount,
                changedFiles = digest.changedFiles,
                notes = digest.notes,
                lastToolCall = digest.lastToolCall,
                pendingApprovalTools = pendingApprovals,
                processingStatus = procStatus,
                assistantId = childAssistant.id,
                assistantName = childAssistantName,
                modelName = childModelName,
            )
        } catch (t: Throwable) {
            if (!releaseHandledByReply) {
                targetSession.release()
            }
            throw t
        }
        } catch (t: Throwable) {
            // 这次发送没能走完：归还可能还没转为正式占用的预占名额（已经开跑的不受影响）
            subAgentConcurrencyPool.releaseReservation(parentConversationId, targetId)
            if (!childPersistedOrExisting && isCreatingNew) {
                rollbackReservedChildConversationId(parentConversationId, targetId)
            }
            throw t
        }
    }

    /**
     * 供主代理通过 `conversation_approve` 工具批准或拒绝子代理中开启了「主代理审批」的待执行工具。
     * 具备幂等保护：若人类用户已在 UI 上抢先批准或处理了该工具，直接返回 `already_handled` 状态而不报错。
     */
    suspend fun approveSubConversationTool(
        parentConversationId: Uuid,
        targetConversationId: Uuid,
        toolCallId: String? = null,
        approved: Boolean,
        reason: String = "",
        wait: Boolean = false,
        timeoutMs: Long = 60_000L,
    ): SubConversationApproveResult {
        val settings = settingsStore.awaitLoaded()
        val parentConv = getOrLoadConversation(parentConversationId)?.bindConfig(settings)
            ?: error("Parent conversation not found: $parentConversationId")
        val parentAssistant = settings.getAssistantOf(parentConv)
        val targetConv = getOrLoadConversation(targetConversationId)
            ?: error("Sub-agent conversation not found: $targetConversationId")

        val isOwnedSubAgent = targetConv.config?.parentConversationId == parentConversationId ||
            (targetConversationId in parentConv.config?.childConversationIds.orEmpty() && targetConv.config?.parentConversationId != null)
        require(isOwnedSubAgent) {
            "Permission denied: conversation $targetConversationId is not a sub-agent of the current conversation"
        }

        val logicalId = parentConv.resolveLogicalSubAgentId(targetConversationId) ?: targetConversationId.toString()
        val mcpServerNameToId = settings.mcpServers.associate { it.commonOptions.name to it.id }

        val session = sessionManager.getOrCreate(targetConversationId)
        session.acquire()

        val (earlyResult, handledIds) = try {
            session.approvalMutex.withLock {
                session.initialize {
                    loadConversation(targetConversationId) ?: targetConv
                }
                val currentConv = session.state.value
                    .takeIf { it.messageNodes.isNotEmpty() || it.config != null }
                    ?: targetConv
                val childAssistant = settings.getAssistantOf(currentConv)

                val allToolsInChild = currentConv.currentMessages
                    .flatMap { it.parts }
                    .filterIsInstance<UIMessagePart.Tool>()

                val targetTools = if (!toolCallId.isNullOrBlank()) {
                    allToolsInChild.filter { it.toolCallId == toolCallId }
                } else {
                    allToolsInChild.filter { it.isPending }
                }

                val pendingTools = targetTools.filter { it.isPending }
                if (pendingTools.isEmpty()) {
                    val (curStatus, _) = getConversationRuntimeStatus(targetConversationId)
                    val latestReply = currentConv.currentMessages.lastOrNull { it.role == MessageRole.ASSISTANT }?.toText()
                    SubConversationApproveResult(
                        conversationId = targetConversationId,
                        logicalId = logicalId,
                        status = "already_handled",
                        handledToolCallIds = targetTools.map { it.toolCallId },
                        subAgentStatus = curStatus,
                        message = "The specified tool call(s) were already approved/handled (e.g. by the user), no duplicate approval needed.",
                        reply = latestReply,
                        pendingApprovalTools = extractPendingApprovalTools(currentConv, settings),
                    ) to emptySet<String>()
                } else {
                    // 校验待审批工具是否开启了「主代理审批」权限
                    val unauthorizedTools = pendingTools.filterNot { tool ->
                        childAssistant.requiresSubAgentAgentApproval(tool, mcpServerNameToId)
                    }
                    if (unauthorizedTools.isNotEmpty()) {
                        val names = unauthorizedTools.joinToString(", ") { it.toolName }
                        error("Permission denied: Tool(s) [$names] on sub-agent '$logicalId' are configured for human user approval only.")
                    }

                    val ids = pendingTools.map { it.toolCallId }.toSet()
                    val newApprovalState = if (approved) ToolApprovalState.Approved else ToolApprovalState.Denied(reason)

                    val updatedNodes = currentConv.messageNodes.map { node ->
                        node.copy(
                            messages = node.messages.map { msg ->
                                msg.copy(
                                    parts = msg.parts.map { part ->
                                        if (part is UIMessagePart.Tool && part.toolCallId in ids && part.isPending) {
                                            part.copy(approvalState = newApprovalState)
                                        } else {
                                            part
                                        }
                                    }
                                )
                            }
                        )
                    }
                    val updatedConversation = currentConv.copy(messageNodes = updatedNodes)
                    saveConversation(targetConversationId, updatedConversation)

                    // 清除此前的 waiting_approval 待消费通知
                    markSubAgentResultConsumed(parentConversationId, targetConversationId)

                    val stillHasPending = updatedNodes.any { node ->
                        node.currentMessage.parts.any { it is UIMessagePart.Tool && it.isPending }
                    }

                    if (stillHasPending) {
                        val (curStatus, _) = getConversationRuntimeStatus(targetConversationId)
                        SubConversationApproveResult(
                            conversationId = targetConversationId,
                            logicalId = logicalId,
                            status = if (approved) "approved_partial" else "denied_partial",
                            handledToolCallIds = ids.toList(),
                            subAgentStatus = curStatus,
                            message = "Tool call(s) updated, but other pending tool approvals remain before execution can resume.",
                            pendingApprovalTools = extractPendingApprovalTools(updatedConversation, settings),
                        ) to ids
                    } else {
                        null to ids
                    }
                }
            }
        } catch (t: Throwable) {
            session.release()
            throw t
        }

        if (earlyResult != null) {
            session.release()
            return earlyResult
        }

        val completionDeferred = CompletableDeferred<String?>()
        completionDeferred.invokeOnCompletion {
            session.release()
            Unit
        }
        val previousJob = session.getJob()
        val job = launchGenerationJob(
            conversationId = targetConversationId,
            keepAliveInBackground = true,
        ) {
            try {
                afterPreviousGeneration(previousJob) {
                    handleMessageComplete(targetConversationId)
                    val realTurnError = subAgentTurnErrors[targetConversationId]
                    if (realTurnError != null) {
                        completionDeferred.completeExceptionally(IllegalStateException(realTurnError))
                    } else {
                        val text = session.state.value.currentMessages
                            .lastOrNull { it.role == MessageRole.ASSISTANT }
                            ?.toText()
                        completionDeferred.complete(text)
                    }
                    _generationDoneFlow.emit(targetConversationId)
                }
            } catch (e: Exception) {
                completionDeferred.completeExceptionally(e)
                if (e is CancellationException) throw e
                session.messageQueue.pause()
                addError(e, targetConversationId, title = context.getString(R.string.error_title_tool_approval))
            }
        }
        session.setJob(job, cancelPrevious = false)

        if (!wait) {
            registerBackgroundSubAgentWatch(
                parentConversationId = parentConversationId,
                targetId = targetConversationId,
                logicalId = logicalId,
                replyDeferred = completionDeferred,
                allowInspect = parentAssistant.subAgentAllowInspect,
                allowToolDetails = parentAssistant.subAgentAllowInspect && !parentAssistant.subAgentApproveInspect,
            )
            return SubConversationApproveResult(
                conversationId = targetConversationId,
                logicalId = logicalId,
                status = if (approved) "approved_and_resumed" else "denied_and_resumed",
                handledToolCallIds = handledIds.toList(),
                subAgentStatus = "running",
                message = "Sub-agent '$logicalId' resumed execution in the background. You will be notified when it completes or pauses again.",
            )
        }

        // 等待时长完全由模型给出的 timeout_sec 决定：没有默认值，宿主也不设上限
        val boundedTimeout = timeoutMs.coerceAtLeast(1_000L)
        val completedText = withTimeoutOrNull(boundedTimeout) {
            runCatching { completionDeferred.await() }.getOrNull()
        }
        val latestAfterWait = session.state.value
        val (afterStatus, _) = getConversationRuntimeStatus(targetConversationId)
        val timedOut = completedText == null && (session.isGenerating || afterStatus == "running")
        if (timedOut) {
            registerBackgroundSubAgentWatch(
                parentConversationId = parentConversationId,
                targetId = targetConversationId,
                logicalId = logicalId,
                replyDeferred = completionDeferred,
                allowInspect = parentAssistant.subAgentAllowInspect,
                allowToolDetails = parentAssistant.subAgentAllowInspect && !parentAssistant.subAgentApproveInspect,
            )
        }
        val finalReply = completedText ?: latestAfterWait.currentMessages
            .lastOrNull { it.role == MessageRole.ASSISTANT }
            ?.toText()

        return SubConversationApproveResult(
            conversationId = targetConversationId,
            logicalId = logicalId,
            status = if (timedOut) "running" else afterStatus.let { if (it == "idle") "completed" else it },
            handledToolCallIds = handledIds.toList(),
            subAgentStatus = if (timedOut) "running" else afterStatus,
            message = if (timedOut) "Sub-agent is still running in the background." else "Sub-agent finished current turn.",
            reply = finalReply,
            pendingApprovalTools = extractPendingApprovalTools(latestAfterWait, settings),
        )
    }

    /**
     * 批量等待多个子代理对话完成（或其中任意一个完成），供 `conversation_read` 批量汇聚结果使用。
     * 等待期间标记 [activeWaitingSubAgentReaders]，避免后台子代理完成瞬间抢先发通知消息。
     */
    suspend fun waitForSubConversations(
        targetIds: Collection<Uuid>,
        waitMs: Long,
        waitAll: Boolean = true,
    ) {
        if (waitMs <= 0L || targetIds.isEmpty()) return
        targetIds.forEach { id ->
            activeWaitingSubAgentReaders.getOrPut(id) { AtomicInteger(0) }.incrementAndGet()
        }
        val targetSet = targetIds.toHashSet()
        try {
            withTimeoutOrNull(waitMs.coerceIn(100L, 600_000L)) {
                while (true) {
                    val runningStates = targetIds.map { id ->
                        getConversationRuntimeStatus(id).first == "running"
                    }
                    val shouldContinue = if (waitAll) {
                        runningStates.any { it }
                    } else {
                        runningStates.all { it }
                    }
                    if (!shouldContinue) break
                    withTimeoutOrNull(1_000L) {
                        subAgentStateSignal.first { it in targetSet }
                    }
                }
            }
        } finally {
            targetIds.forEach { id ->
                val counter = activeWaitingSubAgentReaders[id]
                if (counter != null && counter.decrementAndGet() <= 0) {
                    activeWaitingSubAgentReaders.remove(id, counter)
                }
            }
        }
    }

    /**
     * 读取指定对话的实时状态、工具调用进度与消息内容；若正在运行且 [waitMs] > 0，可等待其完成或达到超时上限。
     * - 未传 [offset] 时默认返回末尾最近 [limit] 条（默认 5 条，保持时间正序）；显式传入 [offset] 时从该位置正向分页。
     * - 支持按 [roles] 过滤角色、按 [include] 精确控制字段以及按 [toolCallIds] 点查指定工具调用的完整入参/输出。
     */
    suspend fun readSubConversation(
        targetConversationId: Uuid,
        offset: Int? = null,
        limit: Int = 5,
        waitMs: Long = 0L,
        roles: Set<MessageRole>? = null,
        include: Set<String> = DEFAULT_SUB_CONVERSATION_READ_INCLUDE,
        toolCallIds: Set<String>? = null,
    ): SubConversationReadResult {
        if (waitMs > 0L) {
            waitForSubConversations(listOf(targetConversationId), waitMs, waitAll = true)
        }

        val conversation = getOrLoadConversation(targetConversationId)
            ?: error("Conversation not found: $targetConversationId")

        val settings = settingsStore.awaitLoaded()
        val childAssistant = settings.getAssistantOf(conversation)
        val childModel = settings.getChatModelOf(conversation)

        val (status, procStatus) = getConversationRuntimeStatus(targetConversationId, conversation)
        val dialogue = conversation.currentMessages.filter {
            it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT
        }
        val sliced = sliceSubConversationMessages(
            dialogue = dialogue,
            offset = offset,
            limit = limit,
            roles = roles,
            include = include,
            toolCallIds = toolCallIds,
        )

        return SubConversationReadResult(
            conversationId = conversation.id,
            title = conversation.title.ifBlank { "Untitled" },
            status = status,
            processingStatus = procStatus,
            totalMessages = dialogue.size,
            messages = sliced.snapshots,
            pendingApprovalTools = extractPendingApprovalTools(conversation, settings),
            assistantId = childAssistant.id,
            assistantName = childAssistant.name.ifBlank { context.getString(R.string.assistant_page_default_assistant) },
            modelName = childModel?.displayName,
            toolDetails = sliced.toolDetails,
            omittedEarlierMessages = sliced.omittedEarlierMessages,
            hasMoreAfter = sliced.hasMoreAfter,
        )
    }

    /**
     * 供 `conversation_wait` 工具等待一个或一批子代理，返回原因见 [subConversationWaitReturnReason]。
     * 无论因为什么返回，都给出每个子代理那一刻的状态与最后一步；[timeoutMs] 为 0 时只看一眼、不等待。
     */
    suspend fun waitForSubConversationProgress(
        targetIds: List<Uuid>,
        timeoutMs: Long,
        steps: Int? = null,
        allowToolDetails: Boolean = true,
        // 为真时：开始等待时还在运行的子代理里有一个停下就返回，不等其他的
        returnOnAny: Boolean = false,
    ): SubConversationWaitResult {
        val startedAt = System.currentTimeMillis()
        // 子代理停止生成约 5 秒后会被移出内存，这之后只能从数据库看它；定期重读，避免拿着过时的内容判断状态
        val persisted = HashMap<Uuid, Conversation?>()
        val persistedAt = HashMap<Uuid, Long>()
        suspend fun current(id: Uuid): Conversation? {
            sessionManager.get(id)?.takeIf { it.isInitialized }?.state?.value?.let { return it }
            val now = System.currentTimeMillis()
            if (id !in persistedAt || now - persistedAt.getValue(id) > 3_000L) {
                persisted[id] = getOrLoadConversation(id)
                persistedAt[id] = now
            }
            return persisted[id]
        }
        fun dialogueOf(conversation: Conversation?): List<UIMessage> = conversation?.currentMessages
            ?.filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
            .orEmpty()
        // 已结束的会话运行状态是 idle，对主代理来说就是这一轮跑完了
        fun statusOf(id: Uuid, conversation: Conversation?): Pair<String, String?> =
            getConversationRuntimeStatus(id, conversation).let { (status, proc) ->
                (if (status == "idle") "completed" else status) to proc
            }

        val baseline = HashMap<Uuid, Int>()
        val wasRunningAtStart = targetIds.map { id ->
            val conversation = current(id)
            baseline[id] = countFinishedToolCalls(dialogueOf(conversation))
            statusOf(id, conversation).first == "running"
        }

        val safeTimeout = timeoutMs.coerceAtLeast(0L)
        val targetSet = targetIds.toHashSet()
        var reason = "timeout"
        while (true) {
            val snapshots = targetIds.map { id -> id to current(id) }
            val elapsed = System.currentTimeMillis() - startedAt
            val decided = subConversationWaitReturnReason(
                statuses = snapshots.map { (id, conv) -> statusOf(id, conv).first },
                newToolCalls = snapshots.map { (id, conv) ->
                    countFinishedToolCalls(dialogueOf(conv)) - baseline.getValue(id)
                },
                steps = steps,
                timedOut = elapsed >= safeTimeout,
                returnOnAny = returnOnAny,
                wasRunningAtStart = wasRunningAtStart,
            )
            if (decided != null) {
                reason = decided
                break
            }
            val sleepMs = (safeTimeout - elapsed).coerceIn(1L, 1_000L)
            withTimeoutOrNull(sleepMs) {
                subAgentStateSignal.first { it in targetSet }
            }
        }

        val settings = settingsStore.awaitLoaded()
        val outcomes = targetIds.mapNotNull { id ->
            // 返回前重新取一次最新内容，不用等待期间的缓存
            val conversation = getOrLoadConversation(id) ?: return@mapNotNull null
            val dialogue = dialogueOf(conversation)
            // 仅对最近一条用户消息之后的本轮助手消息展开完整 Step，历史轮次仅做 O(1) 步数计数
            val lastUserIdx = dialogue.indexOfLast { it.role == MessageRole.USER }
            var priorStepCount = 0
            for (i in 0..lastUserIdx) {
                priorStepCount += countSubConversationStepsInMessage(dialogue[i])
            }
            val turnSteps = ArrayList<SubConversationStep>()
            var runningBase = priorStepCount
            for (i in (lastUserIdx + 1) until dialogue.size) {
                val before = turnSteps.size
                appendSubConversationStepsForMessage(turnSteps, i, runningBase, dialogue[i])
                runningBase += (turnSteps.size - before)
            }
            val totalStepCount = runningBase
            val pickedLastStep = (if (allowToolDetails) {
                turnSteps.lastOrNull { it.type == "text" || it.type == "tool" }
            } else {
                turnSteps.lastOrNull { it.type == "text" }
            })?.copy(reasoning = null, attachments = emptyList(), usage = null)

            val (status, procStatus) = statusOf(id, conversation)
            SubConversationOutcome(
                conversationId = id,
                title = conversation.title.ifBlank { "Untitled" },
                status = status,
                processingStatus = procStatus,
                totalSteps = totalStepCount,
                newToolCalls = (countFinishedToolCalls(dialogue) - baseline.getValue(id)).coerceAtLeast(0),
                lastStep = pickedLastStep,
                notes = currentTurnSubConversationNotes(dialogue),
                pendingApprovalTools = extractPendingApprovalTools(conversation, settings),
                assistantName = settings.getAssistantOf(conversation).name.ifBlank {
                    context.getString(R.string.assistant_page_default_assistant)
                },
                modelName = settings.getChatModelOf(conversation)?.displayName,
            )
        }
        return SubConversationWaitResult(
            reason = reason,
            elapsedMs = System.currentTimeMillis() - startedAt,
            outcomes = outcomes,
        )
    }

    /**
     * 供 `conversation_read` 工具按「步」读取子代理当前的状态与内容，立即返回、不等待子代理。
     * 取哪一段见 [sliceSubConversationSteps]。
     */
    suspend fun readSubConversationSteps(
        targetConversationId: Uuid,
        offset: Int? = null,
        limit: Int = 5,
        roles: Set<MessageRole>? = null,
        include: Set<String> = emptySet(),
        toolCallIds: Set<String>? = null,
    ): SubConversationStepReadResult {
        val conversation = getOrLoadConversation(targetConversationId)
            ?: error("Conversation not found: $targetConversationId")

        val settings = settingsStore.awaitLoaded()
        val childAssistant = settings.getAssistantOf(conversation)
        val childModel = settings.getChatModelOf(conversation)
        val (status, procStatus) = getConversationRuntimeStatus(targetConversationId, conversation)
        val dialogue = conversation.currentMessages.filter {
            it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT
        }
        val sliced = sliceSubConversationSteps(
            dialogue = dialogue,
            offset = offset,
            limit = limit,
            roles = roles,
            include = include,
            toolCallIds = toolCallIds,
        )

        return SubConversationStepReadResult(
            conversationId = conversation.id,
            title = conversation.title.ifBlank { "Untitled" },
            status = status,
            processingStatus = procStatus,
            totalMessages = dialogue.size,
            totalSteps = sliced.totalSteps,
            steps = sliced.steps,
            prevOffset = sliced.prevOffset,
            nextOffset = sliced.nextOffset,
            pendingApprovalTools = extractPendingApprovalTools(conversation, settings),
            assistantId = childAssistant.id,
            assistantName = childAssistant.name.ifBlank { context.getString(R.string.assistant_page_default_assistant) },
            modelName = childModel?.displayName,
            notes = if (offset == null && toolCallIds.isNullOrEmpty()) {
                currentTurnSubConversationNotes(dialogue)
            } else {
                emptyList()
            },
        )
    }

    /**
     * 为 `conversation_read_json` 兜底工具拉取子代理的完整对话区对象与实时状态快照（立即返回、不等待子代理）。
     */
    suspend fun loadSubConversationJsonSnapshot(
        targetConversationId: Uuid,
    ): SubConversationJsonSnapshot {
        val conversation = getOrLoadConversation(targetConversationId)
            ?: error("Conversation not found: $targetConversationId")
        val settings = settingsStore.awaitLoaded()
        val childAssistant = settings.getAssistantOf(conversation)
        val childModel = settings.getChatModelOf(conversation)
        val (status, procStatus) = getConversationRuntimeStatus(targetConversationId, conversation)

        return SubConversationJsonSnapshot(
            conversation = conversation,
            status = status,
            processingStatus = procStatus,
            assistantName = childAssistant.name.ifBlank { context.getString(R.string.assistant_page_default_assistant) },
            modelName = childModel?.displayName,
            pendingApprovalTools = extractPendingApprovalTools(conversation, settings),
        )
    }

    /**
     * 在内存中同步为新建子代理预订 `sub_N` 局部编号（无挂起点），
     * 配合 `GenerationLoop` 的 `CoroutineStart.UNDISPATCHED` 确保同一轮并发调用多个 `conversation_send` 时，
     * 100% 严格按照模型生成的工具调用顺序分配 `sub_1`、`sub_2`。
     */
    fun reserveChildConversationIdImmediate(parentId: Uuid, childId: Uuid): String? {
        if (parentId == childId) return null
        synchronized(subAgentNotificationLock) {
            val parentSession = sessionManager.get(parentId)?.takeIf { it.isInitialized } ?: return null
            val settings = settingsStore.settingsFlow.value
            var assignedLogicalId: String? = null
            parentSession.updateConversation { latest ->
                val boundParent = latest.bindConfig(settings)
                val oldConfig = boundParent.config ?: return@updateConversation latest

                val existing = oldConfig.subAgentIdMap.entries
                    .firstOrNull { (k, v) -> v == childId && k.startsWith("sub_") }
                    ?.key
                if (existing != null) {
                    assignedLogicalId = existing
                    return@updateConversation latest
                }

                val maxIdxInMap = oldConfig.subAgentIdMap.keys
                    .mapNotNull { k -> k.removePrefix("sub_").toIntOrNull() }
                    .maxOrNull() ?: 0
                val maxIdx = maxOf(maxIdxInMap, oldConfig.nextSubAgentIndex, oldConfig.childConversationIds.size)
                var candidateIdx = maxIdx + 1
                while ("sub_$candidateIdx" in oldConfig.subAgentIdMap) {
                    candidateIdx++
                }
                val logicalId = "sub_$candidateIdx"
                assignedLogicalId = logicalId
                val newConfig = oldConfig.copy(
                    childConversationIds = oldConfig.childConversationIds + childId,
                    deletedChildConversationIds = oldConfig.deletedChildConversationIds - childId,
                    subAgentIdMap = oldConfig.subAgentIdMap + (logicalId to childId),
                    nextSubAgentIndex = maxOf(oldConfig.nextSubAgentIndex, candidateIdx),
                )
                boundParent.copy(config = newConfig)
            }
            return assignedLogicalId
        }
    }

    /** 若新建子代理在真正落库前因校验失败或取消而中止，回滚内存中预订的 `sub_N` 映射，避免残留空壳幽灵 ID。 */
    private fun rollbackReservedChildConversationId(parentId: Uuid, childId: Uuid) {
        synchronized(subAgentNotificationLock) {
            val parentSession = sessionManager.get(parentId) ?: return
            parentSession.updateConversation { latest ->
                val oldConfig = latest.config ?: return@updateConversation latest
                if (childId !in oldConfig.childConversationIds && childId !in oldConfig.subAgentIdMap.values) {
                    return@updateConversation latest
                }
                latest.copy(
                    config = oldConfig.copy(
                        childConversationIds = oldConfig.childConversationIds - childId,
                        subAgentIdMap = oldConfig.subAgentIdMap.filterValues { it != childId },
                    )
                )
            }
        }
    }

    private suspend fun registerChildConversation(
        parentId: Uuid,
        childId: Uuid,
        preassignedLogicalId: String? = null,
    ): String {
        if (parentId == childId) return childId.toString()
        return subAgentRegistrationMutex.withLock {
            val rawParentSession = sessionManager.get(parentId)
            if (rawParentSession != null && !rawParentSession.isInitialized) {
                ensureConversationLoaded(parentId)
            }
            val parentSession = rawParentSession?.takeIf { it.isInitialized }
            val parentConv = parentSession?.state?.value ?: conversationRepo.getConversationById(parentId)
                ?: return@withLock preassignedLogicalId ?: childId.toString()
            val settings = settingsStore.awaitLoaded()
            val boundParent = parentConv.bindConfig(settings)
            val oldConfig = boundParent.config ?: return@withLock preassignedLogicalId ?: childId.toString()

            val existingLogicalId = oldConfig.subAgentIdMap.entries
                .firstOrNull { (k, v) -> v == childId && k.startsWith("sub_") }
                ?.key
                ?: preassignedLogicalId

            val logicalId = existingLogicalId ?: synchronized(subAgentNotificationLock) {
                val latestCfg = parentSession?.state?.value?.bindConfig(settings)?.config ?: oldConfig
                val maxIdxInMap = latestCfg.subAgentIdMap.keys
                    .mapNotNull { k -> k.removePrefix("sub_").toIntOrNull() }
                    .maxOrNull() ?: 0
                val maxIdx = maxOf(maxIdxInMap, latestCfg.nextSubAgentIndex, latestCfg.childConversationIds.size)
                var candidateIdx = maxIdx + 1
                while ("sub_$candidateIdx" in latestCfg.subAgentIdMap) {
                    candidateIdx++
                }
                "sub_$candidateIdx"
            }

            val assignedIdx = logicalId.removePrefix("sub_").toIntOrNull() ?: 0
            val updatedParent = synchronized(subAgentNotificationLock) {
                if (parentSession != null) {
                    parentSession.updateConversation { latest ->
                        val bound = latest.bindConfig(settings)
                        val latestCfg = bound.config ?: oldConfig
                        val newCfg = latestCfg.copy(
                            childConversationIds = latestCfg.childConversationIds + childId,
                            deletedChildConversationIds = latestCfg.deletedChildConversationIds - childId,
                            subAgentIdMap = latestCfg.subAgentIdMap + (logicalId to childId),
                            nextSubAgentIndex = maxOf(latestCfg.nextSubAgentIndex, assignedIdx),
                        )
                        bound.copy(config = newCfg)
                    }
                } else {
                    val newCfg = oldConfig.copy(
                        childConversationIds = oldConfig.childConversationIds + childId,
                        deletedChildConversationIds = oldConfig.deletedChildConversationIds - childId,
                        subAgentIdMap = oldConfig.subAgentIdMap + (logicalId to childId),
                        nextSubAgentIndex = maxOf(oldConfig.nextSubAgentIndex, assignedIdx),
                    )
                    boundParent.copy(config = newCfg)
                }
            }
            if (conversationRepo.existsConversationById(parentId)) {
                conversationRepo.updateConversationConfig(updatedParent)
            } else if (updatedParent.title.isNotBlank() || updatedParent.messageNodes.isNotEmpty()) {
                conversationRepo.upsertConversation(updatedParent)
                parentSession?.persistedNodes = updatedParent.messageNodes
            }
            logicalId
        }
    }

    /**
     * 兜底发现并修复归属于 [parentId] 的所有子代理对话：
     * 合并主对话 `config`、内存中活跃的 session 以及数据库中 `parentConversationId == parentId` 的记录，
     * 剔除已删除项；若发现曾因异常走失而未写入 `parent.config.subAgentIdMap` 的子代理，自动补录映射并持久化。
     */
    suspend fun discoverAllChildConversationIds(parentId: Uuid): List<Uuid> = withContext(Dispatchers.Default) {
        val parentConv = getOrLoadConversation(parentId)
        val deleted = parentConv?.config?.deletedChildConversationIds.orEmpty()
        val discovered = LinkedHashSet<Uuid>()

        parentConv?.allChildConversationIds?.forEach { cid ->
            if (cid != parentId && cid !in deleted) discovered.add(cid)
        }

        // 1. 扫描内存中所有正在运行或仍驻留的子代理 session
        sessionManager.snapshot().forEach { s ->
            val conv = s.state.value
            if (conv.id != parentId && conv.config?.parentConversationId == parentId && conv.id !in deleted) {
                discovered.add(conv.id)
            }
        }

        // 2. 反查数据库中 parentConversationId == parentId 的子代理行
        runCatching {
            conversationRepo.getSubConversationsOfParent(parentId).forEach { child ->
                if (child.id != parentId && child.id !in deleted) {
                    discovered.add(child.id)
                }
            }
        }

        // 3. 若有子代理缺失于主对话 config.subAgentIdMap / childConversationIds 中，自动补录回主对话配置
        val currentKnown = parentConv?.config?.let { it.childConversationIds + it.subAgentIdMap.values }.orEmpty()
        val missing = discovered.filter { it !in currentKnown }
        if (missing.isNotEmpty()) {
            missing.forEach { childId ->
                runCatching { registerChildConversation(parentId, childId) }
            }
        }

        discovered.toList()
    }

    /**
     * 标记某个后台子代理的完成结果已被主代理（通过 `conversation_read` 或新一轮 `conversation_send`）消费，
     * 撤回其待发送的后台完成通知，避免重复通知。
     */
    fun markSubAgentResultConsumed(parentId: Uuid, childId: Uuid) {
        synchronized(subAgentNotificationLock) {
            pendingBackgroundSubAgents[parentId]?.remove(childId)
            unconsumedCompletedSubAgents[parentId]?.remove(childId)
            subAgentWatchJobs.remove(childId)?.cancel()
        }
    }

    /**
     * 该会话自己派发的子代理（对它的上一级来说就是嵌套子代理）是否还有正在运行的。
     * 嵌套最多到父子孙三层，所以只看一层后代即可。
     */
    private suspend fun hasRunningDescendantConversations(conversationId: Uuid): Boolean {
        val conv = getOrLoadConversation(conversationId) ?: return false
        val childIds = conv.allChildConversationIds - conv.config?.deletedChildConversationIds.orEmpty()
        if (childIds.isEmpty()) return false
        return childIds.any { getConversationRuntimeStatus(it).first == "running" }
    }

    private fun registerBackgroundSubAgentWatch(
        parentConversationId: Uuid,
        targetId: Uuid,
        logicalId: String,
        replyDeferred: CompletableDeferred<String?>,
        allowInspect: Boolean,
        // 通知里能否带工具调用的入参与返回（本轮没有正文时的最后一次工具调用）
        allowToolDetails: Boolean,
    ) {
        synchronized(subAgentNotificationLock) {
            pendingBackgroundSubAgents.getOrPut(parentConversationId) { linkedSetOf() }.add(targetId)
            subAgentWatchJobs.remove(targetId)?.cancel()
        }
        val watchJob = appScope.launch {
            var completedReply: String? = null
            var wasCancelled = false
            var turnError: String? = null

            while (true) {
                currentCoroutineContext().ensureActive()
                if (!replyDeferred.isCompleted) {
                    try {
                        completedReply = replyDeferred.await()
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        wasCancelled = true
                    } catch (t: Throwable) {
                        turnError = t.message ?: t.javaClass.simpleName
                    }
                }

                // 确保底层会话当前活跃的生成 Job 也已结束
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val s = sessionManager.get(targetId)
                    val activeJob = s?.getJob()
                    if (activeJob != null && activeJob.isActive) {
                        try {
                            activeJob.join()
                        } catch (_: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            wasCancelled = true
                        }
                    } else if (s?.isGenerating == true || s?.submittingMessage != null) {
                        delay(50)
                    } else {
                        break
                    }
                }

                // 若在等待期间已被主代理主动取消/消费，直接退出
                val stillWatched = synchronized(subAgentNotificationLock) {
                    pendingBackgroundSubAgents[parentConversationId]?.contains(targetId) == true
                }
                if (!stillWatched) return@launch

                // B：子代理「回合结束」不等于这一支干完了 —— 它自己派发的子代理（嵌套子代理）可能还在跑。
                // 有后代在跑时先不出完成报告、不通知；正常情况下后代跑完会唤醒它、它再结束回合时重新注册 watch。
                // 这里只在「后代全部停下、且它自己也没被唤醒开新一轮」时才继续出报告，避免在唤醒窗口里抢跑。
                if (hasRunningDescendantConversations(targetId)) {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val watchedNow = synchronized(subAgentNotificationLock) {
                            pendingBackgroundSubAgents[parentConversationId]?.contains(targetId) == true
                        }
                        if (!watchedNow) return@launch
                        if (!hasRunningDescendantConversations(targetId)) {
                            // 后代刚停下：留出唤醒窗口（嵌套子代理的完成通知会唤醒它开新一轮），被唤醒就交给新一轮的 watch
                            delay(SUB_AGENT_DESCENDANT_QUIET_GRACE_MS)
                            if (getConversationRuntimeStatus(targetId).first == "running") return@launch
                            break
                        }
                        delay(300)
                    }
                }

                val latestChild = getOrLoadConversation(targetId) ?: return@launch
                val settings = settingsStore.awaitLoaded()
                val pendingApprovalTools = extractPendingApprovalTools(latestChild, settings)

                // 若停在「仅用户审批 (waiting_user_approval)」且没有任何工具开启主代理审批，
                // 不发通知打扰主代理，挂起等待人类用户在 UI 上完成审批或停止子代理
                if (pendingApprovalTools.isNotEmpty() && pendingApprovalTools.none { it.allowAgentApproval }) {
                    while (true) {
                        delay(150)
                        val watchedNow = synchronized(subAgentNotificationLock) {
                            pendingBackgroundSubAgents[parentConversationId]?.contains(targetId) == true
                        }
                        if (!watchedNow) return@launch
                        val curConv = getOrLoadConversation(targetId) ?: return@launch
                        val curSession = sessionManager.get(targetId)
                        val curPending = extractPendingApprovalTools(curConv, settingsStore.awaitLoaded())
                        val onlyUserPending = curPending.isNotEmpty() && curPending.none { it.allowAgentApproval }
                        val nowGenerating = curSession?.isGenerating == true ||
                            curSession?.submittingMessage != null ||
                            curSession?.getJob()?.isActive == true
                        if (!onlyUserPending || nowGenerating) {
                            break
                        }
                    }
                    wasCancelled = false
                    turnError = null
                    continue
                }

                val childAssistant = settings.getAssistantOf(latestChild)
                val childModel = settings.getChatModelOf(latestChild)
                val latestAssistantMsg = latestChild.currentMessages.lastOrNull { it.role == MessageRole.ASSISTANT }
                val latestAssistantText = latestAssistantMsg?.toText()?.trim()
                val recordedError = subAgentTurnErrors.remove(targetId) ?: turnError
                val stoppedByUserFlag = subAgentStoppedByUser.remove(targetId)
                val hasCancelledToolOutput = latestAssistantMsg?.getTools()?.any { tool ->
                    tool.output.any { part -> part is UIMessagePart.Text && part.text.contains("\"status\":\"cancelled\"") }
                } == true

                val reportStatus = when {
                    pendingApprovalTools.any { it.allowAgentApproval } -> "waiting_approval"
                    recordedError != null || (latestAssistantText?.startsWith("⚠️ 子代理执行失败:") == true) -> "failed"
                    stoppedByUserFlag || wasCancelled || hasCancelledToolOutput -> "interrupted_by_user"
                    // 步数耗尽看起来是正常结束，但活没干完：不能报 completed，否则主代理不会补派
                    subAgentStepLimitHit.contains(targetId) -> "incomplete"
                    subAgentStoppedByAgent.contains(targetId) -> "interrupted_by_agent"
                    else -> "completed"
                }

                // 通知里只带本轮最后几段正文；中途的过渡话、工具调用过程由主代理按需用 conversation_read 看
                val digest = buildSubConversationTurnDigest(latestChild.currentMessages)
                val recentText = digest.text
                val finalReply = when (reportStatus) {
                    "waiting_approval" -> recentText ?: "(子代理正在等待主代理审批工具调用)"
                    "failed" -> recentText ?: "⚠️ 子代理执行失败: ${recordedError ?: "未知错误"}"
                    "interrupted_by_user" -> buildString {
                        appendLine("⚠️ 子代理运行已被人类用户手动中断停止。")
                        if (recentText != null) {
                            appendLine("中断前已生成内容：")
                            append(recentText)
                        }
                    }.trim()
                    "incomplete" -> buildString {
                        appendLine("⚠️ 子代理已用完本轮工具调用步数上限，任务没有做完。")
                        appendLine("需要的话请用 conversation_send 追问它继续，或重新派发。")
                        if (recentText != null) {
                            appendLine("停下来之前已生成内容：")
                            append(recentText)
                        }
                    }.trim()
                    "interrupted_by_agent" -> buildString {
                        appendLine("⚠️ 子代理已被你（主代理）主动停止。")
                        if (recentText != null) {
                            appendLine("停止前已生成内容：")
                            append(recentText)
                        }
                    }.trim()
                    else -> {
                        recentText
                            ?: completedReply?.takeIf { it.isNotBlank() }
                            ?: "(无文本回复)"
                    }
                }

                val currentParent = getOrLoadConversation(parentConversationId)
                val resolvedLogicalId = currentParent?.resolveLogicalSubAgentId(targetId) ?: logicalId

                pluginBridge.emit("subagent.status", buildJsonObject {
                    put("conversationId", targetId.toString())
                    put("parentConversationId", parentConversationId.toString())
                    put("logicalId", resolvedLogicalId)
                    put("status", reportStatus)
                })

                val report = CompletedSubAgentReport(
                    childId = targetId,
                    logicalId = resolvedLogicalId,
                    title = latestChild.title.ifBlank { null } ?: resolvedLogicalId,
                    assistantName = childAssistant.name.ifBlank { null },
                    modelName = childModel?.displayName,
                    status = reportStatus,
                    reply = finalReply,
                    totalTextSegments = digest.totalTextSegments,
                    includedTextSegments = digest.textSegments.size,
                    toolCallCount = digest.toolCallCount,
                    changedFiles = digest.changedFiles,
                    notes = digest.notes,
                    lastToolCall = digest.lastToolCall,
                    pendingApprovalTools = pendingApprovalTools,
                    allowInspect = allowInspect,
                    allowToolDetails = allowToolDetails,
                )

                val shouldSchedule = synchronized(subAgentNotificationLock) {
                    val wasPending = pendingBackgroundSubAgents[parentConversationId]?.remove(targetId) == true
                    if (wasPending) {
                        unconsumedCompletedSubAgents
                            .getOrPut(parentConversationId) { LinkedHashMap() }[targetId] = report
                        true
                    } else {
                        false
                    }
                }

                if (shouldSchedule) {
                    scheduleParentSubAgentNotification(parentConversationId)
                }
                break
            }
        }
        synchronized(subAgentNotificationLock) {
            subAgentWatchJobs[targetId] = watchJob
        }
    }

    private fun drainCompletedSubAgentNotificationText(parentId: Uuid): String? {
        val reports: List<CompletedSubAgentReport> = synchronized(subAgentNotificationLock) {
            val map = unconsumedCompletedSubAgents[parentId] ?: return null
            if (map.isEmpty()) return null
            // 若其中有子代理正在被 waitForSubConversations 同步阻塞等待读取，暂不抢先消费
            val anyBeingWaitedByRead = map.keys.any { cid ->
                (activeWaitingSubAgentReaders[cid]?.get() ?: 0) > 0
            }
            if (anyBeingWaitedByRead) return null
            val list = map.values.toList()
            map.clear()
            list
        }
        if (reports.isEmpty()) return null

        return formatSubAgentNotification(reports)
    }

    private fun scheduleParentSubAgentNotification(parentId: Uuid) {
        synchronized(subAgentNotificationLock) {
            parentSubAgentNotifyJobs[parentId]?.cancel()
            parentSubAgentNotifyJobs[parentId] = appScope.launch {
                // 留出 350ms 窗口，供正在退出 waitForSubConversations 的 conversation_read 直接消费，并合并同时完成的并发子代理
                delay(350)

                while (true) {
                    val (hasUnconsumed, hasUrgentInterrupt) = synchronized(subAgentNotificationLock) {
                        val map = unconsumedCompletedSubAgents[parentId]
                        val nonEmpty = !map.isNullOrEmpty()
                        val urgent = map?.values?.any { it.status != "completed" } == true
                        nonEmpty to urgent
                    }
                    if (!hasUnconsumed) return@launch

                    val parentSession = sessionManager.get(parentId)
                    val isParentGenerating = parentSession?.isGenerating == true ||
                        parentSession?.submittingMessage != null

                    val remainingPendingIds = synchronized(subAgentNotificationLock) {
                        pendingBackgroundSubAgents[parentId]?.toList().orEmpty()
                    }
                    val anyOtherSubAgentStillRunning = remainingPendingIds.any { childId ->
                        getConversationRuntimeStatus(childId).first == "running"
                    }

                    val anyActiveReaderWaiting = synchronized(subAgentNotificationLock) {
                        unconsumedCompletedSubAgents[parentId]?.keys?.any { cid ->
                            (activeWaitingSubAgentReaders[cid]?.get() ?: 0) > 0
                        } == true
                    }

                    // 若存在需要主代理立即介入的中断态（如 waiting_approval / failed / interrupted_by_user），
                    // 只要主代理当前空闲，无需死等其他后台子代理跑完即可立即唤醒主代理处理
                    if (!isParentGenerating && (!anyOtherSubAgentStillRunning || hasUrgentInterrupt) && !anyActiveReaderWaiting) {
                        break
                    }
                    val watchIds = remainingPendingIds.toHashSet().apply { add(parentId) }
                    withTimeoutOrNull(1_000L) {
                        subAgentStateSignal.first { it in watchIds }
                    }
                }

                // 先把主对话真身静默回填到内存 session（不切换 UI 当前助手、也不被当前助手污染）。
                // 不在内存时这里是整段读库，也是这条链路上唯一会被取消打断的挂起点，所以必须放在
                // 「取走待发报告」之前：报告一旦被 drain 取走，文本就只存在于本任务的局部变量里，
                // 这时若被下一个完成的子代理取消（scheduleParentSubAgentNotification 会 cancel 上一个任务），
                // 这批通知就跟着任务一起没了 —— 待发表已经空了，新任务也补不回来。
                ensureConversationLoaded(parentId)
                val parentConv = getOrLoadConversation(parentId) ?: return@launch
                val hasPendingApproval = parentConv.currentMessages.any { msg ->
                    msg.pendingToolsCached().isNotEmpty()
                }
                if (hasPendingApproval) return@launch

                // 取走与发送紧挨着：drain 与 sendMessage 之间没有任何挂起点，任务被取消也来不及丢
                val notificationText = drainCompletedSubAgentNotificationText(parentId) ?: return@launch
                sendMessage(
                    conversationId = parentId,
                    content = listOf(UIMessagePart.Text(notificationText)),
                    answer = true,
                )
            }
        }
    }

    /**
     * 彻底删除指定的子代理对话（供主代理 `conversation_delete` 工具及人类用户 UI 手动删除共用）：
     * 1. 若该子代理正在生成，先立即停止；
     * 2. 从主对话的 `childConversationIds` 与 `subAgentIdMap` 移除并记入 `deletedChildConversationIds`，使其从顶栏胶囊和侧边栏树立即消失；
     * 3. 从数据库删除该子对话。
     */
    suspend fun deleteSubConversation(
        parentConversationId: Uuid?,
        targetConversationId: Uuid,
        // 为空表示一直等到该子代理真正停止（UI 手动删除，行为不变）；
        // 非空时超时就不删并返回 false，避免删库后旧轮的收尾又把会话写回来变成幽灵会话。
        stopTimeoutMs: Long? = null,
    ): Boolean {
        require(targetConversationId != parentConversationId) {
            "Cannot delete the current parent conversation itself"
        }
        if (!stopGenerationAndWait(targetConversationId, suppressedByParentAgent = true, timeoutMs = stopTimeoutMs)) {
            Log.w(TAG, "deleteSubConversation: $targetConversationId still finishing its cancelled turn, skipping delete")
            return false
        }

        val targetConv = getOrLoadConversation(targetConversationId)
        val effectiveParentId = parentConversationId ?: targetConv?.config?.parentConversationId
        if (effectiveParentId != null) {
            markSubAgentResultConsumed(effectiveParentId, targetConversationId)
        }

        if (effectiveParentId != null && effectiveParentId != targetConversationId) {
            subAgentRegistrationMutex.withLock {
                val rawParentSession = sessionManager.get(effectiveParentId)
                if (rawParentSession != null && !rawParentSession.isInitialized) {
                    ensureConversationLoaded(effectiveParentId)
                }
                val parentSession = rawParentSession?.takeIf { it.isInitialized }
                val parentConv = parentSession?.state?.value ?: conversationRepo.getConversationById(effectiveParentId)
                if (parentConv != null) {
                    val settings = settingsStore.awaitLoaded()
                    val boundParent = parentConv.bindConfig(settings)
                    val oldConfig = boundParent.config
                    if (oldConfig != null) {
                        val cleanedIdMap = oldConfig.subAgentIdMap.filterValues { it != targetConversationId }
                        val newConfig = oldConfig.copy(
                            childConversationIds = oldConfig.childConversationIds - targetConversationId,
                            deletedChildConversationIds = oldConfig.deletedChildConversationIds + targetConversationId,
                            subAgentIdMap = cleanedIdMap,
                        )
                        val updatedParent = boundParent.copy(config = newConfig)
                        parentSession?.updateConversation(updatedParent)
                        if (conversationRepo.existsConversationById(effectiveParentId)) {
                            conversationRepo.updateConversationConfig(updatedParent)
                        }
                    }
                }
            }
        }

        if (targetConv != null) {
            conversationRepo.deleteConversation(targetConv)
        }
        sessionManager.get(targetConversationId)?.updateConversation(
            Conversation.ofId(targetConversationId, newConversation = true)
        )
        return true
    }

}

/**
 * 子对话是否算「正在运行」。排队中的消息只有真的能被发出时才算：
 * 队列已暂停（被停止 / 报错后）或会话停在待审批工具上时，排队消息发不出去，不能让状态一直显示 running。
 */
internal fun isSubConversationBusy(
    isGenerating: Boolean,
    isSubmitting: Boolean,
    queuedCount: Int,
    queuePaused: Boolean,
    hasPendingApproval: Boolean,
): Boolean = isGenerating || isSubmitting || (queuedCount > 0 && !queuePaused && !hasPendingApproval)

const val SUB_AGENT_NOTIFICATION_HEADER = "[System Notification: Background Sub-Agent Completed]"
const val SUB_AGENT_INTERRUPT_NOTIFICATION_HEADER = "[System Notification: Background Sub-Agent Interrupted]"

/**
 * 单调合并父子代理注册字段（`childConversationIds` / `deletedChildConversationIds` / `subAgentIdMap` / `nextSubAgentIndex` / `parentConversationId`），
 * 避免任意并发的旧快照 `saveConversation` 把刚注册的子代理映射抹掉，同时绝不复活已删除的子代理。
 */
internal fun preservePersistedConversationIfPlaceholder(
    incoming: Conversation,
    persisted: Conversation?,
): Conversation {
    if (!incoming.newConversation) return incoming
    if (persisted == null) return incoming.copy(newConversation = false)
    val existingNodeIds = persisted.messageNodes.mapTo(HashSet()) { it.id }
    val appendedNodes = incoming.messageNodes.filter { it.id !in existingNodeIds }
    return persisted.copy(
        messageNodes = persisted.messageNodes + appendedNodes,
        config = mergeSubAgentRegistrationConfig(persisted.config, incoming.config),
        updateAt = incoming.updateAt,
        newConversation = false,
    )
}

internal fun mergeSubAgentRegistrationConfig(
    incoming: me.rerere.rikkahub.data.model.ConversationConfig?,
    live: me.rerere.rikkahub.data.model.ConversationConfig?,
): me.rerere.rikkahub.data.model.ConversationConfig? {
    if (incoming == null) return live
    if (live == null) return incoming
    val mergedDeleted = incoming.deletedChildConversationIds + live.deletedChildConversationIds
    val mergedChildren = (incoming.childConversationIds + live.childConversationIds) - mergedDeleted
    val mergedMap = LinkedHashMap<String, Uuid>().apply {
        putAll(incoming.subAgentIdMap)
        live.subAgentIdMap.forEach { (k, v) ->
            if (v !in mergedDeleted) putIfAbsent(k, v)
        }
        entries.removeAll { (_, v) -> v in mergedDeleted }
    }
    val mergedNextIdx = maxOf(incoming.nextSubAgentIndex, live.nextSubAgentIndex)
    return incoming.copy(
        parentConversationId = incoming.parentConversationId ?: live.parentConversationId,
        childConversationIds = mergedChildren,
        deletedChildConversationIds = mergedDeleted,
        subAgentIdMap = mergedMap,
        nextSubAgentIndex = mergedNextIdx,
    )
}

