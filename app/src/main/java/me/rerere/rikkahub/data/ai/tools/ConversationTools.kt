package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.db.fts.MessageSearchResult
import me.rerere.rikkahub.data.db.fts.MessageSearchSort
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.allChildConversationIds
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.hierarchicalSubAgentLabel
import me.rerere.rikkahub.data.model.resolveLogicalSubAgentId
import me.rerere.rikkahub.data.model.resolveRealSubAgentId
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.SUB_AGENT_DIGEST_MAX_FILES
import me.rerere.rikkahub.service.SUB_AGENT_REPORT_TOOL_NAME
import me.rerere.rikkahub.service.SubConversationNote
import me.rerere.rikkahub.service.SubAgentState
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.toLocalDate
import kotlin.uuid.Uuid

/**
 * `conversation_delete` 等待子代理真正停止的最长时间。超时就不删：删库后旧轮的收尾仍可能把会话写回来，
 * 变成幽灵会话。UI 手动删除不传这个值，行为不变（一直等到它真的停）。
 */
private const val SUB_AGENT_DELETE_STOP_TIMEOUT_MS = 5_000L

/**
 * Tools that let the main assistant query past conversations AND spawn/communicate with bound sub-agent
 * assistants.
 * - Only the bound sub-agent names and `assistant_id`s are included in the tool prompt so the model can
 *   distinguish and call them cleanly without exposing or depending on model names in the prompt.
 * - Full sub-agent assistant status (including current model, provider, tools, etc.) and sub-agent conversation
 *   runtime status can be inspected on demand via `conversation_read` or `recent_chats`.
 */
fun createConversationTools(
    conversationRepo: ConversationRepository,
    assistantId: Uuid,
    currentConversationId: Uuid? = null,
    chatService: ChatService? = null,
    isSubConversation: Boolean = false,
    // 是否允许本会话作为「父」挂载子代理控制工具（主对话恒为 true；被主代理授权「再派发」的子代理为 true；嵌套子代理恒为 false）。
    // 默认沿用旧行为：不是子代理就允许
    canActAsParent: Boolean = !isSubConversation,
    enableSubAgent: Boolean = false,
    boundSubAgentIds: Set<Uuid> = emptySet(),
    settings: Settings? = null,
    assistant: me.rerere.rikkahub.data.model.Assistant? = null,
    // TODO: 幽灵参数，目前没有任何地方使用（原先只用于在总览里拼每个子代理助手的可用工具列表，该列表已移除）。
    //  暂时保留以免改动调用方，后续清理时连同 ChatToolFactory 的传参一起删掉。
    @Suppress("UNUSED_PARAMETER")
    workspaceRepository: WorkspaceRepository? = null,
): List<Tool> = buildList {
    val boundSubAssistants = settings?.assistants?.filter { it.id in boundSubAgentIds }.orEmpty()
    val tagMap = settings?.assistantTags?.associateBy { it.id }.orEmpty()
    val enableRecentChats = assistant?.enableRecentChatsReference == true

    val allowInspect = assistant?.subAgentAllowInspect ?: true
    val allowMultiTurnAndAsync = assistant?.subAgentAllowMultiTurnAndAsync ?: true
    val allowInterruptAndStop = assistant?.subAgentAllowInterruptAndStop ?: true
    val allowDelete = assistant?.subAgentAllowDelete ?: false
    // 压缩子代理对话是独立权限：平时很少用，默认关闭，不跟「打断与停止」共用
    val allowCompress = assistant?.subAgentAllowCompress ?: false
    // fork（复制自己为子代理）只属于主对话：子代理即使被授权再派发也不允许 fork，避免自复制回路
    val allowSelfFork = assistant?.subAgentAllowSelfFork == true && !isSubConversation
    // 是否存在被本会话授权「再派发」的子代理：只有开了这个功能，本会话才可能出现嵌套子代理，
    // 才把 include_nested_sub_agents 参数与相关说明暴露给模型；没开就完全按原样（看不到嵌套子代理）
    val nestingGranted = assistant != null && boundSubAssistants.any { it.id in assistant.subAgentNestingIds }

    val approveSpawn = assistant?.subAgentApproveSpawn ?: false
    val approveFollowUp = assistant?.subAgentApproveFollowUp ?: false
    val approveInspect = assistant?.subAgentApproveInspect ?: false
    val approveInterruptAndStop = assistant?.subAgentApproveInterruptAndStop ?: false
    val approveDelete = assistant?.subAgentApproveDelete ?: true
    val approveCompress = assistant?.subAgentApproveCompress ?: false

    fun me.rerere.rikkahub.data.model.Assistant.resolveTagDescriptions(): List<String> =
        tags.mapNotNull { id -> tagMap[id]?.name?.trim()?.takeIf { it.isNotEmpty() } }

    suspend fun resolveTargetConversation(targetId: Uuid): Conversation? =
        chatService?.getOrLoadConversation(targetId)
            ?: conversationRepo.getConversationById(targetId)

    suspend fun getParentConversation(): Conversation? =
        currentConversationId?.let { cid -> resolveTargetConversation(cid) }

    suspend fun resolveSubAgentRealId(rawId: String): Uuid? {
        getParentConversation()?.resolveRealSubAgentId(rawId)?.let { return it }
        if (chatService != null && currentConversationId != null) {
            chatService.discoverAllChildConversationIds(currentConversationId)
            getParentConversation()?.resolveRealSubAgentId(rawId)?.let { return it }
        }
        return null
    }

    suspend fun toLogicalSubAgentId(realId: Uuid): String =
        getParentConversation()?.resolveLogicalSubAgentId(realId) ?: realId.toString()

    suspend fun isOwnedSubAgentConversation(targetId: Uuid): Boolean {
        val parentId = currentConversationId ?: return false
        if (targetId == parentId) return false
        val targetConv = resolveTargetConversation(targetId) ?: return false
        if (targetConv.config?.parentConversationId == parentId) return true
        val parentConfig = getParentConversation()?.config ?: return false
        val deleted = parentConfig.deletedChildConversationIds
        if (targetId in deleted) return false
        return (targetId in parentConfig.childConversationIds || targetId in parentConfig.subAgentIdMap.values) &&
            targetConv.config?.parentConversationId != null
    }

    suspend fun requireOwnedSubAgentConversation(targetId: Uuid) {
        require(targetId != currentConversationId) { "Cannot target the current parent conversation itself" }
        require(isOwnedSubAgentConversation(targetId)) {
            "Permission denied: conversation $targetId is not a sub-agent of the current conversation"
        }
    }

    /** 目标是否为本会话的后代：直接子代理，或嵌套子代理（它的父会话本身是本会话的子代理）。嵌套最多到父子孙三层。 */
    suspend fun isDescendantSubAgentConversation(targetId: Uuid): Boolean {
        if (isOwnedSubAgentConversation(targetId)) return true
        val targetConv = resolveTargetConversation(targetId) ?: return false
        val targetParentId = targetConv.config?.parentConversationId ?: return false
        return isOwnedSubAgentConversation(targetParentId)
    }

    suspend fun requireDescendantSubAgentConversation(targetId: Uuid) {
        require(targetId != currentConversationId) { "Cannot target the current conversation itself" }
        require(isDescendantSubAgentConversation(targetId)) {
            "Permission denied: conversation $targetId is neither a sub-agent nor a nested sub-agent of the current conversation"
        }
    }

    /**
     * 解析带层级的代号：直接子代理 `sub_1`；嵌套子代理 `sub_1.1`（父代号 + 孙在父会话下的局部代号）。
     * 只在 `include_nested_sub_agents=true` 时用于越过一层寻址。
     */
    suspend fun resolveDescendantRealId(rawId: String): Uuid? {
        val token = rawId.trim()
        if (token.isEmpty()) return null
        if (!token.contains('.')) return resolveSubAgentRealId(token)
        val head = token.substringBefore('.').trim()
        val tail = token.substringAfter('.').trim()
        if (head.isEmpty() || tail.isEmpty()) return null
        val childId = resolveSubAgentRealId(head) ?: return null
        val childConv = resolveTargetConversation(childId) ?: return null
        childConv.resolveRealSubAgentId(tail)?.let { return it }
        // 映射丢失时按 parentConversationId 反查兜底（与 resolveSubAgentRealId 的兜底一致）
        if (chatService != null) {
            chatService.discoverAllChildConversationIds(childId)
            resolveTargetConversation(childId)?.resolveRealSubAgentId(tail)?.let { return it }
        }
        return null
    }

    /**
     * 跳板 + 跳一层：返回该子代理的全部嵌套子代理（已删除的排除）。
     */
    suspend fun resolveNestedChildRealIds(springboardId: Uuid): List<Uuid> {
        val conv = resolveTargetConversation(springboardId) ?: return emptyList()
        return (conv.allChildConversationIds - conv.config?.deletedChildConversationIds.orEmpty())
            .filter { it != springboardId }
            .toList()
    }

    /**
     * 统一的工具目标解析（所有 conversation_* 工具共用）：
     * - 不跳层：目标就是 `rawId` 指定的那一个；本会话授权过「再派发」时支持显式 `sub_1.1`；
     * - 跳一层（`include_nested_sub_agents=true`）：把 `rawId` 当跳板，目标 = 它的全部嵌套子代理。
     */
    suspend fun resolveToolTargets(rawId: String, nested: Boolean): List<Uuid> {
        if (nested) {
            val springboard = resolveSubAgentRealId(rawId)
                ?: error("Sub-agent '$rawId' not found in the current conversation")
            requireOwnedSubAgentConversation(springboard)
            return resolveNestedChildRealIds(springboard)
        }
        val id = (if (nestingGranted) resolveDescendantRealId(rawId) else null)
            ?: resolveSubAgentRealId(rawId)
            ?: error("Sub-agent '$rawId' not found in the current conversation")
        if (nestingGranted) {
            requireDescendantSubAgentConversation(id)
        } else {
            requireOwnedSubAgentConversation(id)
        }
        return listOf(id)
    }

    /**
     * 某个子代理的嵌套子代理清单（编号 + 标题 + 状态），不含步骤。
     * 读某个子代理时顺带返回，模型据此决定要不要再往下读。
     */
    suspend fun buildNestedSubAgentsJson(springboardId: Uuid): kotlinx.serialization.json.JsonArray {
        val springboardConv = resolveTargetConversation(springboardId) ?: return buildJsonArray { }
        val nestedIds = (springboardConv.allChildConversationIds -
            springboardConv.config?.deletedChildConversationIds.orEmpty())
            .filter { it != springboardId }
        if (nestedIds.isEmpty() || chatService == null) return buildJsonArray { }
        val summaries = chatService.getSubConversationSummaries(nestedIds)
        val parentLabel = toLogicalSubAgentId(springboardId)
        return buildJsonArray {
            nestedIds.forEach { nestedId ->
                val conv = summaries[nestedId]
                // 局部编号要按跳板（父）的映射表解析，不能用嵌套子代理自己的
                val localLabel = springboardConv.resolveLogicalSubAgentId(nestedId)
                val status = chatService.getConversationRuntimeStatus(nestedId, conv).first
                add(buildJsonObject {
                    put("conversation_id", hierarchicalSubAgentLabel(parentLabel, localLabel))
                    put("title", conv?.title?.ifBlank { "Untitled" } ?: "Untitled")
                    put("status", status)
                    put("state", chatService.subAgentState(nestedId, conv).name.lowercase())
                })
            }
        }
    }

    /** 目标从本会话视角看的层级编号：直接子代理 `sub_1`，嵌套子代理 `sub_1.1` */
    suspend fun toHierarchicalLabel(targetId: Uuid): String {
        val me = currentConversationId
        val targetParentId = resolveTargetConversation(targetId)?.config?.parentConversationId
        if (me != null && targetParentId != null && targetParentId != me) {
            val parentConv = resolveTargetConversation(targetParentId)
            val parentLabel = getParentConversation()?.resolveLogicalSubAgentId(targetParentId)
            val localLabel = parentConv?.resolveLogicalSubAgentId(targetId) ?: targetId.toString()
            return hierarchicalSubAgentLabel(parentLabel, localLabel)
        }
        return toLogicalSubAgentId(targetId)
    }

    suspend fun buildBoundSubAgentsStatusJson() = buildJsonArray {
        val parentConv = getParentConversation()
        val shareWorkspace = assistant?.subAgentShareWorkspace ?: true
        val parentWorkspaceId = parentConv?.config?.workspaceId ?: assistant?.workspaceId

        boundSubAssistants.forEach { subAssistant ->
            val model = settings?.findModelById(subAssistant.chatModelId ?: settings.chatModelId)
            val provider = model?.let { m -> settings?.providers?.let { m.findProvider(it, checkOverwrite = false) } }
            val tagDescs = subAssistant.resolveTagDescriptions()
            val effectiveWorkspaceId = if (shareWorkspace) {
                parentWorkspaceId ?: subAssistant.workspaceId
            } else {
                subAssistant.workspaceId
            }
            val activeMcpServerNames = settings?.mcpServers
                ?.filter { it.commonOptions.enable && it.id in subAssistant.mcpServers }
                ?.map { it.commonOptions.name }
                .orEmpty()

            add(buildJsonObject {
                put("assistant_id", subAssistant.id.toString())
                put("name", subAssistant.name.ifBlank { "Default Assistant" })
                if (tagDescs.isNotEmpty()) {
                    put("tags", buildJsonArray {
                        tagDescs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                    put("description", tagDescs.joinToString("; "))
                }
                put("model", model?.displayName ?: "unselected")
                if (provider != null) {
                    put("provider", provider.name)
                }
                put("reasoning_level", subAssistant.reasoningLevel.name)
                put("enable_web_search", subAssistant.enableWebSearch)
                put("default_max_steps", subAssistant.subAgentMaxSteps.coerceAtLeast(0))
                put("share_workspace", shareWorkspace && effectiveWorkspaceId != null)
                if (subAssistant.enabledSkills.isNotEmpty()) {
                    put("skills", buildJsonArray {
                        subAssistant.enabledSkills.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                }
                if (activeMcpServerNames.isNotEmpty()) {
                    put("mcp_servers", buildJsonArray {
                        activeMcpServerNames.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                    })
                }
                // 仅当主代理授权了它「再派发」时才给这个字段：没授权时它运行时不会派发，给了反而让主代理误判
                if (assistant?.subAgentNestingIds?.contains(subAssistant.id) == true) {
                    put("has_sub_agents", subAssistant.isSubAgentEnabled)
                }
            })
        }
    }

    // 仅当用户在「记忆 -> 参考最近对话」中显式开启了 enableRecentChatsReference 时，才暴露 recent_chats 与 conversation_search
    if (enableRecentChats) {
        add(
            Tool(
                name = "recent_chats",
                description = """
                    List recent user conversations of this assistant to recall past context.
                """.trimIndent().replace("\n", " "),
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("limit", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Maximum number of recent conversations to return (default: 15, max: 30)"
                                )
                            })
                        }
                    )
                },
                execute = {
                    val limit = (it.jsonObject["limit"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 30)
                    val childIds = currentConversationId?.let { cid ->
                        chatService?.getConversationFlow(cid)?.value?.allChildConversationIds
                    }.orEmpty()
                    val recent = conversationRepo.getRecentConversations(
                        assistantId = assistantId,
                        limit = limit,
                    )
                        .filter { conv ->
                            conv.id != currentConversationId &&
                                conv.id !in childIds &&
                                conversationRepo.getConversationById(conv.id)?.config?.parentConversationId == null
                        }
                        .take(limit)

                    val conversationsArray = buildJsonArray {
                        recent.forEach { conversation ->
                            add(buildJsonObject {
                                put("conversation_id", conversation.id.toString())
                                put("title", conversation.title.ifBlank { "Untitled" })
                                put("last_chat", conversation.updateAt.toLocalDate())
                            })
                        }
                    }
                    listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(conversationsArray)))
                }
            )
        )

        add(conversationSearchTool { query -> conversationRepo.searchMessages(query, MessageSearchSort.RELEVANCE) })
    }

    // 仅在允许窥屏读取子代理状态 (enableSubAgent && allowInspect) 或开启了历史对话引用 (enableRecentChats) 时暴露 conversation_read
    if ((enableSubAgent && allowInspect && canActAsParent) || enableRecentChats) {
        add(
            Tool(
                name = "conversation_read",
                description = buildString {
                    if (enableRecentChats) {
                        append("Inspect sub-agent status or read a conversation/sub-agent by `conversation_id`. ")
                    } else {
                        append("Inspect bound sub-agent assistants and sub-agent conversations spawned by the current chat. ")
                    }
                    append("Always returns immediately with the current state; it never waits for a sub-agent. ")
                    append("- Omit `conversation_id` (and `conversation_ids`) to get an overview of all bound sub-agent assistants and all spawned sub-agent conversations. ")
                    append("- Pass `conversation_id` or `conversation_ids` to read sub-agents as a timeline of steps: each user message, each assistant text segment and each tool call (with its full input and output) is one step, numbered from the start of the conversation with fixed numbers. ")
                    append("- By default the latest $SUB_AGENT_READ_DEFAULT_LIMIT steps are returned. To page backwards pass the returned `prev_offset` as `offset`; to page forwards pass `next_offset`. A negative `offset` counts from the end (e.g. `offset=-20, limit=20`). ")
                    append("- Narrow down with `roles`, add `reasoning` / `attachments` / `usage` via `include`, or fetch specific tool calls with `tool_call_ids`.")
                    if (nestingGranted) {
                        append("- Everything is scoped by a sub-agent: omit `conversation_id` to list YOUR sub-agents; pass `conversation_id` (e.g. `sub_1`) to read that sub-agent, and its own nested sub-agents are listed in `nested_sub_agents` (ids like `sub_1.1`, title, status — no steps). ")
                        append("- To go one level deeper, use that sub-agent as a springboard: `include_nested_sub_agents=true` makes the target ALL of its nested sub-agents (all of their steps are returned). To read just one of them, pass its id directly (`sub_1.1`).")
                    }
                    append("- The overview lists only sub-agents that still need you: running, waiting for approval, or failed/interrupted/incomplete (`state` is `active` or `failed`). Cleanly finished ones are counted in `inactive_count` and not listed; pass `include_inactive=true` to list them too.")
                },
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("conversation_id", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    if (enableRecentChats) {
                                        "ID of the target conversation or sub-agent. Omit to get the overview of bound sub-agent assistants and spawned sub-agent conversations."
                                    } else {
                                        "ID of the target sub-agent conversation spawned by this chat. Omit to get the overview of bound sub-agent assistants and spawned sub-agent conversations."
                                    }
                                )
                            })
                            put("conversation_ids", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                                put(
                                    "description",
                                    "Optional list of multiple sub-agent conversation IDs to read in a single batch call."
                                )
                            })
                            put("offset", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    if (enableRecentChats) {
                                        "For sub-agents: fixed step number to start from (use the returned `prev_offset` / `next_offset`), or a negative number to count from the end; omit to get the latest `limit` steps. For past chats: 0-based message position (default: 0)."
                                    } else {
                                        "Fixed step number to start from (use the returned `prev_offset` / `next_offset`), or a negative number to count from the end. Omit to get the latest `limit` steps."
                                    }
                                )
                            })
                            put("limit", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    if (enableRecentChats) {
                                        "For sub-agents: number of steps to return (default: $SUB_AGENT_READ_DEFAULT_LIMIT, no maximum). For past chats: number of messages (default: $READ_DEFAULT_LIMIT, max: $READ_MAX_LIMIT)."
                                    } else {
                                        "Number of steps to return (default: $SUB_AGENT_READ_DEFAULT_LIMIT, no maximum)."
                                    }
                                )
                            })
                            put("roles", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                                put(
                                    "description",
                                    "Optional role filter for sub-agent steps: subset of [\"USER\", \"ASSISTANT\"]. Pass [\"ASSISTANT\"] to skip your own USER prompts. Step numbers stay unchanged."
                                )
                            })
                            put("include", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                                put(
                                    "description",
                                    "Optional extras for sub-agent steps, off by default: any subset of [\"reasoning\", \"attachments\", \"usage\"]. Text and full tool inputs/outputs are always included."
                                )
                            })
                            put("tool_call_ids", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                                put(
                                    "description",
                                    "Optional list of tool_call_id values: returns exactly the steps of those tool calls (`offset` / `limit` are ignored)."
                                )
                            })
                            if (nestingGranted) {
                                put("include_nested_sub_agents", buildJsonObject {
                                    put("type", "boolean")
                                    put(
                                        "description",
                                        "Use `conversation_id` as a springboard and read ALL of its nested sub-agents (all of their steps are returned) instead of the sub-agent itself. Without `conversation_id` it lists every nested sub-agent. Defaults to false."
                                    )
                                })
                            }
                            put("include_inactive", buildJsonObject {
                                put("type", "boolean")
                                put(
                                    "description",
                                    "Also list sub-agents that finished cleanly (they are only counted in `inactive_count` by default). Defaults to false. Only pass it when you need to review or clean up finished sub-agents."
                                )
                            })
                        },
                    )
                },
                needsApproval = { enableSubAgent && approveInspect },
                execute = {
                val args = it.jsonObject
                val rawOffset = args["offset"]?.jsonPrimitive?.intOrNull
                val subAgentLimit = (args["limit"]?.jsonPrimitive?.intOrNull ?: SUB_AGENT_READ_DEFAULT_LIMIT)
                    .coerceAtLeast(1)
                val historyOffset = (rawOffset ?: 0).coerceAtLeast(0)
                val historyLimit = (args["limit"]?.jsonPrimitive?.intOrNull ?: READ_DEFAULT_LIMIT)
                    .coerceIn(1, READ_MAX_LIMIT)
                val rolesFilter = args["roles"]
                    ?.let { elem -> runCatching { elem.jsonArray }.getOrNull() }
                    ?.mapNotNull { elem ->
                        when (elem.jsonPrimitive.contentOrNull?.trim()?.uppercase()) {
                            "USER" -> MessageRole.USER
                            "ASSISTANT" -> MessageRole.ASSISTANT
                            else -> null
                        }
                    }
                    ?.toSet()
                    ?.takeIf { s -> s.isNotEmpty() }
                val includeFields = args["include"]
                    ?.let { elem -> runCatching { elem.jsonArray }.getOrNull() }
                    ?.mapNotNull { elem -> elem.jsonPrimitive.contentOrNull?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() } }
                    ?.toSet()
                    .orEmpty()
                val toolCallIdsFilter = args["tool_call_ids"]
                    ?.let { elem -> runCatching { elem.jsonArray }.getOrNull() }
                    ?.mapNotNull { elem -> elem.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    ?.toSet()
                    ?.takeIf { s -> s.isNotEmpty() }
                val rawId = args["conversation_id"]?.jsonPrimitive?.contentOrNull?.trim()
                val rawIds = args["conversation_ids"]
                    ?.let { elem -> runCatching { elem.jsonArray }.getOrNull() }
                    ?.mapNotNull { elem -> elem.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    .orEmpty()
                // 嵌套子代理默认不参与：只有显式传 include_nested_sub_agents=true 才越过一层（且本会话确实授权过某个子代理「再派发」）
                val includeNestedSubAgents = nestingGranted &&
                    args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                // 已正常结束的子代理默认只给计数，不列条目
                val includeInactive = args["include_inactive"]?.jsonPrimitive?.booleanOrNull == true

                if (rawIds.isNotEmpty()) {
                    // 跳一层：每个 id 当跳板，展开成它的全部嵌套子代理；不跳：就是它自己（授权过再派发时支持显式 sub_1.1）
                    val targetIds = rawIds.flatMap { idStr -> resolveToolTargets(idStr, includeNestedSubAgents) }.distinct()
                    val batchPayload = buildJsonObject {
                        put("conversations", buildJsonArray {
                            for (tid in targetIds) {
                                if (chatService != null) {
                                    val result = chatService.readSubConversationSteps(
                                        targetConversationId = tid,
                                        offset = rawOffset,
                                        limit = subAgentLimit,
                                        roles = rolesFilter,
                                        include = includeFields,
                                        toolCallIds = toolCallIdsFilter,
                                    )
                                    // 仅当读取结束时子代理确实已完成或停在需主代理介入的状态（非 running 且非 waiting_user_approval），才标记为已消费；
                                    // 嵌套子代理的「已消费」由它的直接父（子代理）负责，这里不越级标记，避免取消子代理侧的等待通知
                                    if (isOwnedSubAgentConversation(tid) &&
                                        result.status !in setOf("running", "waiting_user_approval") &&
                                        currentConversationId != null
                                    ) {
                                        chatService.markSubAgentResultConsumed(currentConversationId, tid)
                                    }
                                    val logicalId = toHierarchicalLabel(result.conversationId)
                                    add(
                                        buildSubConversationReadPayload(
                                            logicalId = logicalId,
                                            result = result,
                                            nestedSubAgents = buildNestedSubAgentsJson(tid),
                                        )
                                    )
                                }
                            }
                        })
                    }
                    return@Tool listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(batchPayload)))
                }

                if (rawId.isNullOrBlank()) {
                    val parentConv = getParentConversation()
                    val directChildIds = if (chatService != null && currentConversationId != null) {
                        chatService.discoverAllChildConversationIds(currentConversationId)
                    } else {
                        parentConv?.allChildConversationIds.orEmpty().toList()
                    }
                    // 默认只看直接子代理；显式 include_nested_sub_agents=true 才把嵌套子代理也列进总览
                    val childIds = if (includeNestedSubAgents) {
                        buildList {
                            addAll(directChildIds)
                            directChildIds.forEach { childId ->
                                val childConv = resolveTargetConversation(childId) ?: return@forEach
                                childConv.allChildConversationIds
                                    .minus(childConv.config?.deletedChildConversationIds.orEmpty())
                                    .forEach { nestedSubId -> if (nestedSubId !in this) add(nestedSubId) }
                            }
                        }
                    } else {
                        directChildIds
                    }
                    val childConversations = childIds.mapNotNull { childId ->
                        // childIds 本身已由父子映射决定，这里只兜底「确实是个子代理会话」
                        resolveTargetConversation(childId)?.takeIf { conv ->
                            conv.config?.parentConversationId != null
                        }
                    }
                    // 仅统计被主代理授权「再派发」的子代理的嵌套子代理；没授权的一律不给这些字段，避免主代理误判它会往下派
                    val nestingGrantedIds = childConversations.mapNotNull { conv ->
                        val convAssistantId = settings?.getAssistantOf(conv)?.id
                        conv.id.takeIf { assistant?.subAgentNestingIds?.contains(convAssistantId) == true }
                    }.toSet()
                    val nestedSubSummaries = if (nestingGrantedIds.isEmpty() || chatService == null) {
                        emptyMap()
                    } else {
                        val nestedSubIds = childConversations
                            .filter { it.id in nestingGrantedIds }
                            .flatMap { conv ->
                                conv.allChildConversationIds - conv.config?.deletedChildConversationIds.orEmpty()
                            }
                            .distinct()
                        if (nestedSubIds.isEmpty()) emptyMap() else chatService.getSubConversationSummaries(nestedSubIds)
                    }
                    val overview = buildJsonObject {
                        put("bound_sub_agents", buildBoundSubAgentsStatusJson())
                        // 需要主代理关注的（活跃 + 失败）与已正常结束的分开收集。
                        // 「标记已消费」必须对全部子代理都做，但默认只把前者列出来，结束的那些只给计数。
                        val activeEntries = mutableListOf<JsonObject>()
                        val inactiveEntries = mutableListOf<JsonObject>()
                        childConversations.forEach { conv ->
                            val (status, procStatus) = chatService?.getConversationRuntimeStatus(conv.id, conv)
                                ?: ("idle" to null)
                            val convAssistant = settings?.getAssistantOf(conv)
                            val convModel = settings?.getChatModelOf(conv)
                            val dialogue = conv.currentMessages.filter {
                                it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT
                            }
                            val latestReply = dialogue.lastOrNull { it.role == MessageRole.ASSISTANT }
                                ?.toText()
                            val pendingTools = chatService?.extractPendingApprovalTools(conv).orEmpty()
                            // 仅当子代理已结束或停在主代理可审批状态时，才标记通知已消费；waiting_user_approval 与 running 不标记。
                            // 嵌套子代理由它的直接父（子代理）负责标记，这里不越级，避免取消子代理侧的等待通知
                            val isDirectChild = conv.config?.parentConversationId == currentConversationId
                            if (isDirectChild &&
                                status !in setOf("running", "waiting_user_approval") &&
                                (!latestReply.isNullOrBlank() || pendingTools.isNotEmpty()) &&
                                currentConversationId != null
                            ) {
                                chatService?.markSubAgentResultConsumed(currentConversationId, conv.id)
                            }
                            val logicalId = toHierarchicalLabel(conv.id)
                            // 统一判据（含后代 rollup）：它自己派发的嵌套子代理还在跑 / 有失败，这一支就不算干完
                            val treeState = chatService?.subAgentTreeState(
                                conv.id,
                                conv,
                                nestedSubSummaries,
                            ) ?: SubAgentState.Done
                            val entry = buildJsonObject {
                                put("conversation_id", logicalId)
                                put("title", conv.title.ifBlank { "Untitled" })
                                put("status", status)
                                put("state", treeState.name.lowercase())
                                // 仅当主代理授权了它「再派发」才给：它自己是否在跑 + 它的子代理（嵌套子代理）有几个在跑
                                if (conv.id in nestingGrantedIds) {
                                    put("running", treeState == SubAgentState.Active)
                                    val runningNestedSubs = (
                                        conv.allChildConversationIds -
                                            conv.config?.deletedChildConversationIds.orEmpty()
                                        ).count { nestedSubId ->
                                        chatService?.subAgentState(
                                            nestedSubId,
                                            nestedSubSummaries[nestedSubId],
                                        ) == SubAgentState.Active
                                    }
                                    put("sub_agents_running", runningNestedSubs)
                                }
                                put("total_messages", dialogue.size)
                                if (!procStatus.isNullOrBlank()) put("processing_status", procStatus)
                                if (convAssistant != null) {
                                    put("assistant_id", convAssistant.id.toString())
                                    put("assistant_name", convAssistant.name.ifBlank { "Default Assistant" })
                                }
                                if (convModel != null) {
                                    put("model", convModel.displayName)
                                }
                                if (pendingTools.isNotEmpty()) {
                                    put("pending_approval_tools", buildJsonArray {
                                        pendingTools.forEach { pt ->
                                            add(buildJsonObject {
                                                put("tool_call_id", pt.toolCallId)
                                                put("tool", pt.toolName)
                                                put("input", pt.input)
                                                put("allow_agent_approval", pt.allowAgentApproval)
                                                put("allow_user_approval", pt.allowUserApproval)
                                            })
                                        }
                                    })
                                }
                                if (!latestReply.isNullOrBlank()) {
                                    put("latest_reply", latestReply)
                                }
                            }
                            if (treeState == SubAgentState.Done) {
                                inactiveEntries += entry
                            } else {
                                activeEntries += entry
                            }
                        }
                        put("active_sub_conversations", buildJsonArray {
                            activeEntries.forEach { add(it) }
                        })
                        put("inactive_count", inactiveEntries.size)
                        if (includeInactive) {
                            put("inactive_sub_conversations", buildJsonArray {
                                inactiveEntries.forEach { add(it) }
                            })
                        }
                    }
                    return@Tool listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(overview)))
                }

                // 跳一层：把 rawId 当跳板，目标 = 它的全部嵌套子代理（一次全读）；
                // 不跳：目标就是它自己（授权过再派发时支持显式 sub_1.1）
                val targets: List<Uuid> = if (includeNestedSubAgents) {
                    resolveToolTargets(rawId, nested = true)
                } else {
                    val single = (if (nestingGranted) resolveDescendantRealId(rawId) else null)
                        ?: resolveSubAgentRealId(rawId)
                        ?: (if (enableRecentChats) runCatching { Uuid.parse(rawId) }.getOrNull() else null)
                        ?: error("Sub-agent or conversation '$rawId' not found in current conversation")
                    listOf(single)
                }
                suspend fun isSubAgentTarget(tid: Uuid): Boolean =
                    if (nestingGranted) isDescendantSubAgentConversation(tid) else isOwnedSubAgentConversation(tid)

                if (targets.isEmpty()) {
                    return@Tool listOf(
                        UIMessagePart.Text(
                            JsonInstantPretty.encodeToString(
                                buildJsonObject {
                                    put("conversations", buildJsonArray { })
                                    put("note", "This sub-agent has no nested sub-agents.")
                                }
                            )
                        )
                    )
                }

                if (!enableRecentChats) {
                    // 未开启「参考最近对话」时，严格限制只能读取当前主对话派生的子代理（授权过再派发才允许嵌套子代理）
                    targets.forEach { tid ->
                        if (nestingGranted) {
                            requireDescendantSubAgentConversation(tid)
                        } else {
                            requireOwnedSubAgentConversation(tid)
                        }
                    }
                } else {
                    // 即使开启了「参考最近对话」，也不允许跨主对话读取其他主对话派发的私有子代理
                    targets.forEach { tid ->
                        val targetConv = resolveTargetConversation(tid)
                            ?: error("Conversation not found: $rawId")
                        if (targetConv.config?.parentConversationId != null && !isSubAgentTarget(tid)) {
                            error("Permission denied: conversation $rawId belongs to another parent conversation")
                        }
                    }
                }

                if (chatService != null && targets.all { isSubAgentTarget(it) }) {
                    val payloads = targets.map { tid ->
                        val result = chatService.readSubConversationSteps(
                            targetConversationId = tid,
                            offset = rawOffset,
                            limit = subAgentLimit,
                            roles = rolesFilter,
                            include = includeFields,
                            toolCallIds = toolCallIdsFilter,
                        )
                        // 仅当读取结束时子代理确实已完成或停在主代理可审批态（非 running 且非 waiting_user_approval），才标记为已消费；
                        // 嵌套子代理由它的直接父（子代理）负责标记，这里不越级
                        if (isOwnedSubAgentConversation(tid) &&
                            result.status !in setOf("running", "waiting_user_approval") &&
                            currentConversationId != null
                        ) {
                            chatService.markSubAgentResultConsumed(currentConversationId, tid)
                        }
                        val logicalId = toHierarchicalLabel(result.conversationId)
                        buildSubConversationReadPayload(
                            logicalId = logicalId,
                            result = result,
                            nestedSubAgents = buildNestedSubAgentsJson(tid),
                        )
                    }
                    val text = if (payloads.size == 1) {
                        JsonInstantPretty.encodeToString(payloads.first())
                    } else {
                        JsonInstantPretty.encodeToString(
                            buildJsonObject {
                                put("conversations", buildJsonArray { payloads.forEach(::add) })
                            }
                        )
                    }
                    listOf(UIMessagePart.Text(text))
                } else {
                    val targetId = targets.first()
                    val conversation = conversationRepo.getConversationById(targetId)
                        ?: error("conversation not found: $targetId")
                    val messages = conversation.dialogueMessages()
                    val payload = buildJsonObject {
                        put("conversation_id", conversation.id.toString())
                        put("title", conversation.title.ifBlank { "Untitled" })
                        put("total_messages", messages.size)
                        put("messages", buildJsonArray {
                            messages.drop(historyOffset).take(historyLimit).forEachIndexed { index, message ->
                                add(buildJsonObject {
                                    put("position", historyOffset + index)
                                    put("role", message.role.name)
                                    put("date", message.createdAt.date.toString())
                                    put("text", message.toText())
                                })
                            }
                        })
                    }
                    listOf(UIMessagePart.Text(payload.toString()))
                }
            }
        )
    )
    }

    // 大型兜底：把子代理对话区底层存储视作虚拟格式化 JSON 文件按行 / 路径 / 搜索阅读（一般不建议日常轮询使用）
    if (enableSubAgent && allowInspect && canActAsParent && chatService != null && currentConversationId != null) {
        add(
            Tool(
                name = "conversation_read_json",
                description = buildString {
                    append(
                        """
                        Fallback virtual JSON file reader for a sub-agent conversation's underlying dialogue storage (messages, full reasoning, full tool inputs/outputs, usage, annotations; excludes presets, tool schemas, and opaque provider signatures).
                        NOT recommended for routine polling — prefer `conversation_read` first and only use this fallback when you need low-level storage inspection.
                        Reads the formatted JSON like a file by line range (`start_line` / `line_count`, negative `start_line` counts from the end), `json_path` (e.g. `messages[-1].parts[1]`), or keyword `query`.
                        Nothing is truncated: you control the amount read with `line_count`. When `json_path` points to a string (e.g. `messages[-1].parts[1].output[0].text`), it is shown as plain text lines (`value_type="text"`). Lines longer than $JSON_VIEW_WRAP_CHARS chars are wrapped onto following numbered lines marked `N+` instead of `N:`.
                        """.trimIndent().replace("\n", " ")
                    )
                    if (nestingGranted) {
                        append(" Use `conversation_id` as a springboard with `include_nested_sub_agents=true` to read the underlying storage of ALL of its nested sub-agents; to read just one of them, pass its id directly (`sub_1.1`).")
                    }
                },
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("conversation_id", buildJsonObject {
                                put("type", "string")
                                put("description", "Sub-agent local ID spawned by this chat (e.g. 'sub_1').")
                            })
                            if (nestingGranted) {
                                put("include_nested_sub_agents", buildJsonObject {
                                    put("type", "boolean")
                                    put(
                                        "description",
                                        "Use `conversation_id` as a springboard and read the underlying storage of ALL of its nested sub-agents instead of the sub-agent itself. Defaults to false."
                                    )
                                })
                            }
                            put("json_path", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "Optional JSON path to slice before reading as lines (e.g. 'messages[-1]', 'messages[1].parts[2]', 'pending_approval_tools'). Omit to read from root."
                                )
                            })
                            put("start_line", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "1-based starting line number (default: 1). Supports negative values to read from the end of the JSON file (e.g. -120 reads the last 120 lines)."
                                )
                            })
                            put("line_count", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Number of lines to return (default: $JSON_VIEW_DEFAULT_LINES, max: $JSON_VIEW_MAX_LINES)."
                                )
                            })
                            put("query", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "Optional case-insensitive keyword to search across the formatted JSON lines (like grep -n). When set, returns matching line numbers and surrounding context instead of a sequential slice."
                                )
                            })
                            put("context_lines", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Optional context lines before/after each search match when `query` is set (default: $JSON_VIEW_DEFAULT_CONTEXT_LINES, max: $JSON_VIEW_MAX_CONTEXT_LINES)."
                                )
                            })
                            put("max_matches", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Optional maximum number of search matches to show when `query` is set (default: $JSON_VIEW_DEFAULT_MAX_MATCHES, max: $JSON_VIEW_MAX_MATCHES)."
                                )
                            })
                        },
                        required = listOf("conversation_id"),
                    )
                },
                needsApproval = { approveInspect },
                execute = {
                    val args = it.jsonObject
                    val rawId = args["conversation_id"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?: error("conversation_id is required")
                    val includeNestedSubAgents = nestingGranted &&
                        args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                    // 跳一层：把 rawId 当跳板，目标 = 它的全部嵌套子代理；不跳：就是它自己（授权过再派发时支持显式 sub_1.1）
                    val targets = resolveToolTargets(rawId, includeNestedSubAgents)

                    val jsonPath = args["json_path"]?.jsonPrimitive?.contentOrNull
                    val startLine = args["start_line"]?.jsonPrimitive?.intOrNull ?: 1
                    val lineCount = args["line_count"]?.jsonPrimitive?.intOrNull ?: JSON_VIEW_DEFAULT_LINES
                    val query = args["query"]?.jsonPrimitive?.contentOrNull
                    val contextLines = args["context_lines"]?.jsonPrimitive?.intOrNull ?: JSON_VIEW_DEFAULT_CONTEXT_LINES
                    val maxMatches = args["max_matches"]?.jsonPrimitive?.intOrNull ?: JSON_VIEW_DEFAULT_MAX_MATCHES

                    val responses = targets.map { targetId ->
                        val snapshot = chatService.loadSubConversationJsonSnapshot(
                            targetConversationId = targetId,
                        )
                        if (isOwnedSubAgentConversation(targetId) && snapshot.status !in setOf("running", "waiting_user_approval")) {
                            chatService.markSubAgentResultConsumed(currentConversationId, targetId)
                        }
                        val logicalId = toHierarchicalLabel(targetId)
                        val storageJson = buildSubConversationStorageJson(
                            logicalId = logicalId,
                            conversation = snapshot.conversation,
                            status = snapshot.status,
                            processingStatus = snapshot.processingStatus,
                            assistantName = snapshot.assistantName,
                            modelName = snapshot.modelName,
                            pendingApprovalTools = snapshot.pendingApprovalTools,
                        )
                        val view = readVirtualJsonFile(
                            root = storageJson,
                            jsonPath = jsonPath,
                            startLine = startLine,
                            lineCount = lineCount,
                            query = query,
                            contextLines = contextLines,
                            maxMatches = maxMatches,
                        )
                        buildJsonObject {
                            put("conversation_id", logicalId)
                            put("title", snapshot.conversation.title.ifBlank { "Untitled" })
                            put("status", snapshot.status)
                            view.forEach { (k, v) -> put(k, v) }
                        }
                    }
                    val text = if (responses.size == 1) {
                        JsonInstantPretty.encodeToString(responses.first())
                    } else {
                        JsonInstantPretty.encodeToString(
                            buildJsonObject {
                                put("conversations", buildJsonArray { responses.forEach(::add) })
                            }
                        )
                    }
                    listOf(UIMessagePart.Text(text))
                }
            )
        )
    }

    // 主对话专属：仅在已启用且勾选绑定了至少一个子代理助手时暴露子代理控制工具
    // 根据主代理对子代理的 4 项权限开关动态裁剪参数、输出与工具列表
    // 额外：开启「允许把自己作为子代理派发」后，即使没有绑定任何子代理助手也暴露（只能复制自己）
    if ((enableSubAgent && boundSubAssistants.isNotEmpty() || allowSelfFork) &&
        canActAsParent && chatService != null && currentConversationId != null
    ) {
        val boundListPrompt = boundSubAssistants.joinToString("; ") { sub ->
            val name = sub.name.ifBlank { "Sub-Agent" }
            val tagDescs = sub.resolveTagDescriptions()
            if (tagDescs.isNotEmpty()) {
                val joinedTags = tagDescs.joinToString(" | ") { it.replace("\n", " ").trim() }
                "\"$name\" (assistant_id=\"${sub.id}\", tags/description=\"$joinedTags\")"
            } else {
                "\"$name\" (assistant_id=\"${sub.id}\")"
            }
        }

        add(
            Tool(
                name = "conversation_send",
                description = buildString {
                    append("Spawn a sub-agent conversation")
                    if (allowMultiTurnAndAsync) {
                        append(" or send a follow-up instruction to an existing sub-agent conversation")
                    }
                    append(". Bound sub-agents available to call: [$boundListPrompt]. ")
                    append("- Each bound sub-agent includes its name, `assistant_id`, and optional `tags/description` describing its role or capabilities. ")
                    append("- To create a new sub-agent conversation: pass `assistant_id` (chosen from the bound sub-agents list above), `title`, and `message`. ")
                    if (allowMultiTurnAndAsync) {
                        append("- To message an existing sub-agent conversation: pass its `conversation_id` and `message`. ")
                        append("- Set `wait=true` (default) to wait for the sub-agent's reply, or `wait=false` to run it asynchronously in the background and immediately get its `conversation_id`. ")
                        append("With `wait=true` you must also pass `timeout_sec`: there is no default and no upper limit, you decide how long to wait. ")
                        append("- If the target sub-agent is already running, your `message` is queued and injected into its current turn at its next step boundary; the call returns immediately (`delivery=\"queued\"`) regardless of `wait`. ")
                    }
                    if (allowInterruptAndStop) {
                        append("- Set `interrupt=true` to cancel the sub-agent's currently running turn and immediately redirect it with your new `message`; the call returns immediately and the sub-agent keeps running in the background. ")
                    }
                    append("- The number of sub-agents running at the same time is limited. When the limit is reached, a call that would start a new sub-agent turn is rejected (`status=\"rejected\"`): nothing is sent or queued, so wait for a running sub-agent to finish and send again. ")
                    append("- Use `conversation_wait` to wait for sub-agents and check on their progress. ")
                    if (allowSelfFork) {
                        append("- Pass `fork_context` to spawn a copy of YOURSELF as the sub-agent: it starts with a copy of this conversation's context (same assistant, model, tools, skills and workspace) and then receives your `message`. ")
                        append("`fork_context=\"task\"` (default) copies everything up to the last user message before this turn; `fork_context=\"full\"` also keeps what you already did in this turn. ")
                        append("Use it when the work needs the full background but should run in parallel or be interruptible; it costs the whole context again. ")
                    }
                    append("- `reply` holds the last few text segments of the sub-agent's turn; `notes`, when present, are things the sub-agent explicitly recorded for you during the turn.")
                }.trim(),
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("assistant_id", buildJsonObject {
                                put("type", "string")
                                put("description", "Bound sub-agent assistant ID (from [$boundListPrompt]). Pass this when creating a new sub-agent conversation.")
                            })
                            if (allowMultiTurnAndAsync) {
                                put("conversation_id", buildJsonObject {
                                    put("type", "string")
                                    put("description", "Existing sub-agent local ID to message (e.g. 'sub_1', 'sub_2'). Omit when creating a new sub-agent conversation.")
                                })
                                if (nestingGranted) {
                                    put("include_nested_sub_agents", buildJsonObject {
                                        put("type", "boolean")
                                        put(
                                            "description",
                                            "Use `conversation_id` as a springboard and send the same message to ALL of its nested sub-agents instead of the sub-agent itself. Defaults to false."
                                        )
                                    })
                                }
                            }
                            put("title", buildJsonObject {
                                put("type", "string")
                                put("description", "Name/title for the sub-agent conversation (e.g., '[Sub] Fix login bug').")
                            })
                            put("message", buildJsonObject {
                                put("type", "string")
                                put("description", "The user instruction, task description, or follow-up reply to send into the sub-agent conversation.")
                            })
                            if (allowMultiTurnAndAsync) {
                                put("wait", buildJsonObject {
                                    put("type", "boolean")
                                    put("description", "Whether to wait for the sub-agent to finish its turn and return its reply directly. Defaults to true. When true you MUST also pass `timeout_sec`. Set false for async parallel execution.")
                                })
                                put("timeout_sec", buildJsonObject {
                                    put("type", "integer")
                                    put("description", "Required when `wait=true`. How many seconds to wait for the sub-agent's reply. No default and no upper limit: you decide how long you are willing to wait.")
                                })
                            }
                            if (allowInterruptAndStop) {
                                put("interrupt", buildJsonObject {
                                    put("type", "boolean")
                                    put("description", "When true and the target sub-agent is currently running, immediately stop its current turn and start a new turn with `message`. Defaults to false.")
                                })
                            }
                            put("max_steps", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Optional max tool-calling steps allowed for the sub-agent in this turn (0 = unlimited, >0 = max tool steps before forcing final response; omit to use the sub-agent's configured default)."
                                )
                            })
                            if (allowSelfFork) {
                                put("fork_context", buildJsonObject {
                                    put("type", "string")
                                    put("enum", buildJsonArray {
                                        add(kotlinx.serialization.json.JsonPrimitive("task"))
                                        add(kotlinx.serialization.json.JsonPrimitive("full"))
                                    })
                                    put(
                                        "description",
                                        "Spawn a copy of yourself as the sub-agent, seeded with a copy of this conversation's context. " +
                                            "\"task\" (default): copy everything up to the last user message before this turn. " +
                                            "\"full\": also keep what you already did in this turn (unfinished tool calls are dropped). " +
                                            "Only valid when creating a new sub-agent (no `conversation_id`)."
                                    )
                                })
                            }
                        },
                        required = listOf("message")
                    )
                },
                needsApproval = { args ->
                    val obj = runCatching { args.jsonObject }.getOrNull()
                    val hasTargetId = allowMultiTurnAndAsync &&
                        !obj?.get("conversation_id")?.jsonPrimitive?.contentOrNull?.trim().isNullOrEmpty()
                    val isInterrupt = allowInterruptAndStop &&
                        obj?.get("interrupt")?.jsonPrimitive?.booleanOrNull == true
                    when {
                        isInterrupt && approveInterruptAndStop -> true
                        hasTargetId -> approveFollowUp
                        else -> approveSpawn
                    }
                },
                execute = {
                    val args = it.jsonObject
                    val rawTargetId = if (allowMultiTurnAndAsync) {
                        args["conversation_id"]?.jsonPrimitive?.contentOrNull?.trim()
                    } else null
                    val includeNestedSubAgents = nestingGranted && allowMultiTurnAndAsync &&
                        args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                    val rawAssistantId = args["assistant_id"]?.jsonPrimitive?.contentOrNull?.trim()
                    val targetAssistantId = if (!rawAssistantId.isNullOrBlank()) {
                        runCatching { Uuid.parse(rawAssistantId) }.getOrNull()
                            ?: error("Invalid assistant_id UUID: $rawAssistantId")
                    } else null
                    val title = args["title"]?.jsonPrimitive?.contentOrNull
                    val message = args["message"]?.jsonPrimitive?.contentOrNull
                        ?: error("message is required")
                    val wait = if (allowMultiTurnAndAsync) {
                        args["wait"]?.jsonPrimitive?.booleanOrNull ?: true
                    } else true
                    val interrupt = if (allowInterruptAndStop) {
                        args["interrupt"]?.jsonPrimitive?.booleanOrNull ?: false
                    } else false
                    // wait=true 必须由模型自己给出等待时长：没有默认值、宿主也不设上限，但绝不无下限干等。
                    // interrupt=true 现在也立即返回（打断后的新一轮在后台跑），所以不需要等待时长。
                    val timeoutSec = args["timeout_sec"]?.jsonPrimitive?.intOrNull
                    if (wait && !interrupt && timeoutSec == null) {
                        error(
                            "timeout_sec is required when wait=true: tell me how many seconds to wait " +
                                "(there is no default and no upper limit). Use wait=false to run it in the background instead."
                        )
                    }
                    val maxStepsOverride = args["max_steps"]?.jsonPrimitive?.intOrNull?.coerceAtLeast(0)

                    // 复制自己为子代理：只能在新建时用，目标助手强制为主代理自己；子代理一律不可用
                    if (isSubConversation && args.containsKey("fork_context")) {
                        error("fork_context is not available to sub-agents: only the main conversation can spawn a copy of itself.")
                    }
                    val forkContext = if (allowSelfFork) {
                        args["fork_context"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                    } else null
                    if (forkContext != null) {
                        require(forkContext == "task" || forkContext == "full") {
                            "Invalid fork_context '$forkContext': use \"task\" or \"full\"."
                        }
                        require(rawTargetId.isNullOrBlank()) {
                            "fork_context can only be used when creating a new sub-agent (omit `conversation_id`)."
                        }
                    }

                    // 当创建新子代理 (rawTargetId 为空) 时，在任何挂起操作前同步预订 sub_N 编号，
                    // 配合 GenerationLoop 的 CoroutineStart.UNDISPATCHED 确保同一批并发调用严格按顺序分配 sub_1, sub_2
                    val preallocatedNewTargetId = if (rawTargetId.isNullOrBlank()) {
                        Uuid.random().also { newChildId ->
                            chatService.reserveChildConversationIdImmediate(currentConversationId, newChildId)
                        }
                    } else null

                    val targetIds: List<Uuid?> = if (!rawTargetId.isNullOrBlank()) {
                        // 跳一层：把 conversation_id 当跳板，发给它的全部嵌套子代理；不跳：就是它自己
                        resolveToolTargets(rawTargetId, includeNestedSubAgents)
                    } else listOf(null)

                    val payloads = mutableListOf<kotlinx.serialization.json.JsonObject>()
                    for (targetId in targetIds) {
                        val result = try {
                            chatService.sendToSubConversation(
                                parentConversationId = currentConversationId,
                                targetConversationId = targetId,
                                preallocatedNewTargetId = preallocatedNewTargetId,
                                targetAssistantId = if (forkContext != null) assistant?.id else targetAssistantId,
                                title = title,
                                message = message,
                                wait = wait,
                                timeoutMs = (timeoutSec ?: 0).coerceAtLeast(1) * 1_000L,
                                interrupt = interrupt,
                                maxStepsOverride = maxStepsOverride,
                                forkContext = forkContext,
                                rejectWhenAtCapacity = true,
                            )
                        } catch (e: me.rerere.rikkahub.service.SubAgentConcurrencyLimitException) {
                            // 名额已满：消息没有发送也没有排队。返回结构化结果而不是抛错，避免把堆栈丢给模型
                            val rejected = buildJsonObject {
                                put("status", "rejected")
                                put("error", "concurrency_limit_reached")
                                put("limit", e.limit)
                                put("running", buildJsonArray {
                                    e.occupied.forEach { id ->
                                        add(kotlinx.serialization.json.JsonPrimitive(toLogicalSubAgentId(id)))
                                    }
                                })
                                put(
                                    "hint",
                                    buildString {
                                        append("The concurrent sub-agent limit (${e.limit}) is reached. Your message was NOT sent and NOT queued. ")
                                        append("Wait for one of the running sub-agents to finish (e.g. with `conversation_wait`)")
                                        if (allowInterruptAndStop) append(", or stop one with `conversation_stop`,")
                                        append(" then call `conversation_send` again.")
                                    }
                                )
                            }
                            return@Tool listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(rejected)))
                        }

                        val payload = buildJsonObject {
                            put("conversation_id", result.logicalId)
                            put("title", result.title)
                            put("status", result.status)
                            put("timed_out", result.timedOut)
                            result.assistantId?.let { id -> put("assistant_id", id.toString()) }
                            result.assistantName?.let { name -> put("assistant_name", name) }
                            if (allowInspect) {
                                result.modelName?.let { model -> put("model", model) }
                                if (!result.processingStatus.isNullOrBlank()) {
                                    put("processing_status", result.processingStatus)
                                }
                            }
                            // reply 只带本轮最后几段正文；中途的过渡话与工具调用过程用 conversation_read 看
                            val replyText = (result.recentReply ?: result.reply)?.takeIf { text -> text.isNotBlank() }
                            if (replyText != null) {
                                put("reply", replyText)
                                if (result.includedTextSegments in 1 until result.totalTextSegments) {
                                    put(
                                        "reply_note",
                                        "Last ${result.includedTextSegments} of ${result.totalTextSegments} text segments from this turn."
                                    )
                                }
                            }
                            if (result.pendingApprovalTools.isNotEmpty()) {
                                put("pending_approval_tools", buildJsonArray {
                                    result.pendingApprovalTools.forEach { pt ->
                                        add(buildJsonObject {
                                            put("tool_call_id", pt.toolCallId)
                                            put("tool", pt.toolName)
                                            put("input", pt.input)
                                            put("allow_agent_approval", pt.allowAgentApproval)
                                            put("allow_user_approval", pt.allowUserApproval)
                                        })
                                    }
                                })
                            }
                            // 本轮一段正文都没有：带上最后一次工具调用（完整入参与返回），让主代理知道停在哪。
                            // 等审批时 pending_approval_tools 已经列出，不重复；工具细节需要免审批的「查看状态」权限
                            if (result.includedTextSegments == 0 &&
                                result.status !in setOf("waiting_approval", "waiting_user_approval") &&
                                allowInspect && !approveInspect
                            ) {
                                result.lastToolCall?.let { step -> put("last_tool_call", subConversationStepJson(step)) }
                            }
                            // 子代理用 conversation_report 留给主代理的记录，与正文一样始终带上
                            if (result.notes.isNotEmpty()) {
                                put("notes", subConversationNotesJson(result.notes))
                            }
                            // 仅当开启了「查看状态」权限时才带工具调用总数与改过的文件；最低权限下只返回 reply。
                            // 不再逐条列出工具调用：过程用 conversation_read 按步看
                            if (allowInspect) {
                                result.toolCallCount?.let { count -> put("tool_calls", count) }
                                if (result.changedFiles.isNotEmpty()) {
                                    put("files_changed", buildJsonArray {
                                        result.changedFiles.take(SUB_AGENT_DIGEST_MAX_FILES).forEach { path ->
                                            add(kotlinx.serialization.json.JsonPrimitive(path))
                                        }
                                    })
                                    val more = result.changedFiles.size - SUB_AGENT_DIGEST_MAX_FILES
                                    if (more > 0) put("files_changed_more", more)
                                }
                            }
                            result.delivery?.let { d -> put("delivery", d) }
                            val deliveryHint = when (result.delivery) {
                                "queued" -> "The sub-agent is running: your message is queued and will be injected into its current turn at its next step boundary."
                                "blocked_by_approval" -> "Your message is queued but NOT delivered yet: it will only be delivered after the pending tool approval(s) are resolved."
                                else -> null
                            }
                            val statusHint = when (result.status) {
                                "running" -> "Sub-agent '${result.logicalId}' is running in the background. You will be automatically notified when it finishes or pauses. To check on it earlier, call `conversation_wait` (wait up to a time or step budget and get its status and last step) or `conversation_read` (browse its steps)."
                                "waiting_approval" -> "Sub-agent '${result.logicalId}' is paused waiting for tool approval. Inspect `pending_approval_tools` and call `conversation_approve` with conversation_id='${result.logicalId}' and approved=true/false."
                                "waiting_user_approval" -> "Sub-agent '${result.logicalId}' is paused waiting for the human user to approve its tool call in the UI. You will be automatically notified once it finishes."
                                else -> null
                            }
                            listOfNotNull(deliveryHint, statusHint).takeIf { h -> h.isNotEmpty() }?.let { h ->
                                put("hint", h.joinToString(" "))
                            }
                        }
                        payloads += payload
                    }
                    val text = if (payloads.size == 1) {
                        JsonInstantPretty.encodeToString(payloads.first())
                    } else {
                        JsonInstantPretty.encodeToString(
                            buildJsonObject {
                                put("conversations", buildJsonArray { payloads.forEach(::add) })
                            }
                        )
                    }
                    listOf(UIMessagePart.Text(text))
                }
            )
        )

        add(
            Tool(
                name = "conversation_wait",
                description = buildString {
                    append("Wait for sub-agents and get the current status and last step of each. ")
                    append("This is optional: you are notified automatically when a background sub-agent finishes or pauses. Use it when you want to check on progress, or need the results before you can continue. ")
                    append("- Returns as soon as ONE of these happens: all the sub-agents you wait for have stopped running; one of them needs you (waiting for your approval, failed, or interrupted by the user); `timeout_sec` has passed; if `steps` is set, any one of them has finished that many new tool calls since the wait began; or, if `return_on_first` is true, any one of them has stopped running. ")
                    append("- Whatever the reason (see `reason`), every sub-agent is reported with its status at that moment and its last step: for a running sub-agent that is usually the tool call it is executing right now, for a finished one its final text. `notes`, when present, are things the sub-agent explicitly recorded for you during its current turn. ")
                    append("- `step` numbers are the same as in `conversation_read`, so you can page back from there. Do not call this in the same step as `conversation_send`: sub-agents started in that step may not be running yet.")
                },
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("conversation_ids", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                                put(
                                    "description",
                                    "Sub-agent local IDs to wait for (e.g. [\"sub_1\"] or [\"sub_1\", \"sub_2\"]). Omit to wait for all sub-agents that are running right now."
                                )
                            })
                            put("timeout_sec", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Required. Maximum seconds to wait. 0 returns the current status and last step immediately without waiting."
                                )
                            })
                            put("steps", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Optional. Also return once any one of the sub-agents has finished this many new tool calls since the wait began (parallel tool calls count individually)."
                                )
                            })
                            put("return_on_first", buildJsonObject {
                                put("type", "boolean")
                                put(
                                    "description",
                                    "Optional, defaults to false (wait until all of them have stopped). When true, return as soon as any one sub-agent that was running when the wait began has stopped running, without waiting for the others. Call again to wait for the rest."
                                )
                            })
                            if (nestingGranted) {
                                put("include_nested_sub_agents", buildJsonObject {
                                    put("type", "boolean")
                                    put(
                                        "description",
                                        "Use each `conversation_ids` entry as a springboard and wait for ALL of its nested sub-agents instead of the sub-agent itself. Defaults to false."
                                    )
                                })
                            }
                        },
                        required = listOf("timeout_sec")
                    )
                },
                needsApproval = { false },
                execute = {
                    val args = it.jsonObject
                    val timeoutSec = args["timeout_sec"]?.jsonPrimitive?.intOrNull
                        ?: error("timeout_sec is required: maximum seconds to wait (0 = return the current state without waiting)")
                    val steps = args["steps"]?.jsonPrimitive?.intOrNull?.takeIf { n -> n > 0 }
                    val returnOnFirst = args["return_on_first"]?.jsonPrimitive?.booleanOrNull ?: false
                    val includeNestedSubAgents = nestingGranted &&
                        args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                    // 等一个就是只有一个成员的一批；模型顺手传单数形式的 conversation_id 也认
                    val rawIds = buildList {
                        args["conversation_ids"]
                            ?.let { elem -> runCatching { elem.jsonArray }.getOrNull() }
                            ?.forEach { elem -> elem.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() }?.let(::add) }
                        args["conversation_id"]
                            ?.let { elem -> runCatching { elem.jsonPrimitive.contentOrNull }.getOrNull() }
                            ?.trim()?.takeIf { s -> s.isNotEmpty() }?.let(::add)
                    }
                    val targetIds = if (rawIds.isNotEmpty()) {
                        // 跳一层：每个 id 当跳板，展开成它的全部嵌套子代理
                        rawIds.flatMap { idStr -> resolveToolTargets(idStr, includeNestedSubAgents) }.distinct()
                    } else {
                        chatService.discoverAllChildConversationIds(currentConversationId).filter { cid ->
                            chatService.getConversationRuntimeStatus(cid).first == "running"
                        }
                    }
                    if (targetIds.isEmpty()) {
                        return@Tool listOf(
                            UIMessagePart.Text(
                                JsonInstantPretty.encodeToString(buildJsonObject {
                                    put("reason", "no_running_sub_agents")
                                    put("elapsed_sec", 0)
                                    put("conversations", buildJsonArray { })
                                    put(
                                        "hint",
                                        "No sub-agent of this conversation is running right now. Pass `conversation_ids` to get the status and last step of specific sub-agents, or call `conversation_read` without arguments for an overview."
                                    )
                                })
                            )
                        )
                    }

                    val result = chatService.waitForSubConversationProgress(
                        targetIds = targetIds,
                        timeoutMs = timeoutSec.coerceAtLeast(0) * 1_000L,
                        steps = steps,
                        // 工具调用的细节属于「查看状态」权限；未开启、或查看需要用户审批时只给最后一段正文
                        allowToolDetails = allowInspect && !approveInspect,
                        returnOnAny = returnOnFirst,
                    )
                    val parentConv = getParentConversation()
                    val payload = buildJsonObject {
                        put("reason", result.reason)
                        put("elapsed_sec", result.elapsedMs / 1_000L)
                        put("conversations", buildJsonArray {
                            result.outcomes.forEach { outcome ->
                                // 与 conversation_read 相同：已经停下的子代理（非 running、非等用户审批）视为结果已送达，不再另发完成通知
                                if (outcome.status !in setOf("running", "waiting_user_approval")) {
                                    chatService.markSubAgentResultConsumed(currentConversationId, outcome.conversationId)
                                }
                                add(buildJsonObject {
                                    put(
                                        "conversation_id",
                                        parentConv?.resolveLogicalSubAgentId(outcome.conversationId)
                                            ?: outcome.conversationId.toString()
                                    )
                                    put("title", outcome.title)
                                    put("status", outcome.status)
                                    if (!outcome.processingStatus.isNullOrBlank()) {
                                        put("processing_status", outcome.processingStatus)
                                    }
                                    outcome.assistantName?.let { name -> put("assistant_name", name) }
                                    if (allowInspect) {
                                        outcome.modelName?.let { model -> put("model", model) }
                                    }
                                    put("total_steps", outcome.totalSteps)
                                    put("new_tool_calls", outcome.newToolCalls)
                                    if (outcome.pendingApprovalTools.isNotEmpty()) {
                                        put("pending_approval_tools", buildJsonArray {
                                            outcome.pendingApprovalTools.forEach { pt ->
                                                add(buildJsonObject {
                                                    put("tool_call_id", pt.toolCallId)
                                                    put("tool", pt.toolName)
                                                    put("input", pt.input)
                                                    put("allow_agent_approval", pt.allowAgentApproval)
                                                    put("allow_user_approval", pt.allowUserApproval)
                                                })
                                            }
                                        })
                                    }
                                    outcome.lastStep?.let { step -> put("last_step", subConversationStepJson(step)) }
                                    if (outcome.notes.isNotEmpty()) {
                                        put("notes", subConversationNotesJson(outcome.notes))
                                    }
                                })
                            }
                        })
                    }
                    listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(payload)))
                }
            )
        )

        add(
            Tool(
                name = "conversation_approve",
                description = """
                    Approve or deny pending tool call(s) on a sub-agent conversation (e.g. 'sub_1', 'sub_2') when the sub-agent pauses in 'waiting_approval' state for tools configured with main-agent approval.
                    Idempotent: if the user already approved or handled the tool call in the UI, returns 'already_handled' cleanly without error.
                """.trimIndent().replace("\n", " "),
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("conversation_id", buildJsonObject {
                                put("type", "string")
                                put("description", "ID of the sub-agent conversation waiting for approval (e.g. 'sub_1', 'sub_2').")
                            })
                            put("approved", buildJsonObject {
                                put("type", "boolean")
                                put("description", "true to approve and execute the tool call(s), false to deny.")
                            })
                            put("tool_call_id", buildJsonObject {
                                put("type", "string")
                                put("description", "Optional specific tool_call_id to approve/deny. Omit to handle all currently pending agent-approvable tool calls on that sub-agent.")
                            })
                            put("reason", buildJsonObject {
                                put("type", "string")
                                put("description", "Optional reason when denying the tool call (passed back to the sub-agent).")
                            })
                            put("wait", buildJsonObject {
                                put("type", "boolean")
                                put("description", "Whether to wait synchronously for the sub-agent to finish its resumed turn (default: false; when false, it resumes in the background and notifies you automatically upon completion). When true you MUST also pass `timeout_sec`.")
                            })
                            put("timeout_sec", buildJsonObject {
                                put("type", "integer")
                                put("description", "Required when `wait=true`. How many seconds to wait for the resumed turn. No default and no upper limit: you decide how long you are willing to wait.")
                            })
                            if (nestingGranted) {
                                put("include_nested_sub_agents", buildJsonObject {
                                    put("type", "boolean")
                                    put(
                                        "description",
                                        "Use `conversation_id` as a springboard and approve/deny on ALL of its nested sub-agents instead of the sub-agent itself. Defaults to false."
                                    )
                                })
                            }
                        },
                        required = listOf("conversation_id", "approved")
                    )
                },
                needsApproval = { false },
                execute = {
                    val args = it.jsonObject
                    val rawId = args["conversation_id"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?: error("conversation_id is required")
                    val includeNestedSubAgents = nestingGranted &&
                        args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                    // 跳一层：把 rawId 当跳板，目标 = 它的全部嵌套子代理；不跳：就是它自己
                    val targets = resolveToolTargets(rawId, includeNestedSubAgents)
                    val approved = args["approved"]?.jsonPrimitive?.booleanOrNull
                        ?: error("approved (boolean) is required")
                    val toolCallId = args["tool_call_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() }
                    val reason = args["reason"]?.jsonPrimitive?.contentOrNull ?: ""
                    val wait = args["wait"]?.jsonPrimitive?.booleanOrNull ?: false
                    // wait=true 必须由模型自己给出等待时长：没有默认值、宿主也不设上限
                    val timeoutSec = args["timeout_sec"]?.jsonPrimitive?.intOrNull
                    if (wait && timeoutSec == null) {
                        error(
                            "timeout_sec is required when wait=true: tell me how many seconds to wait " +
                                "(there is no default and no upper limit). Use wait=false to resume it in the background instead."
                        )
                    }

                    val payloads = targets.map { targetId ->
                        val result = chatService.approveSubConversationTool(
                            parentConversationId = currentConversationId,
                            targetConversationId = targetId,
                            toolCallId = toolCallId,
                            approved = approved,
                            reason = reason,
                            wait = wait,
                            timeoutMs = (timeoutSec ?: 0).coerceAtLeast(1) * 1_000L,
                        )

                        buildJsonObject {
                            put("conversation_id", result.logicalId)
                            put("status", result.status)
                            put("sub_agent_status", result.subAgentStatus)
                            put("handled_tool_call_ids", buildJsonArray {
                                result.handledToolCallIds.forEach { id -> add(kotlinx.serialization.json.JsonPrimitive(id)) }
                            })
                            put("message", result.message)
                            if (result.reply != null) {
                                put("reply", result.reply)
                            }
                            if (result.pendingApprovalTools.isNotEmpty()) {
                                put("pending_approval_tools", buildJsonArray {
                                    result.pendingApprovalTools.forEach { pt ->
                                        add(buildJsonObject {
                                            put("tool_call_id", pt.toolCallId)
                                            put("tool", pt.toolName)
                                            put("input", pt.input)
                                            put("allow_agent_approval", pt.allowAgentApproval)
                                            put("allow_user_approval", pt.allowUserApproval)
                                        })
                                    }
                                })
                            }
                        }
                    }
                    val text = if (payloads.size == 1) {
                        JsonInstantPretty.encodeToString(payloads.first())
                    } else {
                        JsonInstantPretty.encodeToString(
                            buildJsonObject {
                                put("conversations", buildJsonArray { payloads.forEach(::add) })
                            }
                        )
                    }
                    listOf(UIMessagePart.Text(text))
                }
            )
        )

        if (allowInterruptAndStop) {
            add(
                Tool(
                    name = "conversation_stop",
                    description = """
                        Immediately stop/cancel a running sub-agent conversation by `conversation_id` (e.g. 'sub_1', 'sub_2').
                    """.trimIndent().replace("\n", " "),
                    parameters = {
                        InputSchema.Obj(
                            properties = buildJsonObject {
                                put("conversation_id", buildJsonObject {
                                    put("type", "string")
                                    put("description", "ID of the running sub-agent conversation to stop (e.g. 'sub_1', 'sub_2')")
                                })
                                if (nestingGranted) {
                                    put("include_nested_sub_agents", buildJsonObject {
                                        put("type", "boolean")
                                        put(
                                            "description",
                                            "Use `conversation_id` as a springboard and stop ALL of its nested sub-agents instead of the sub-agent itself. Defaults to false."
                                        )
                                    })
                                }
                            },
                            required = listOf("conversation_id")
                        )
                    },
                    needsApproval = { approveInterruptAndStop },
                    execute = {
                        val args = it.jsonObject
                        val rawId = args["conversation_id"]?.jsonPrimitive?.contentOrNull?.trim()
                            ?: error("conversation_id is required")
                        val includeNestedSubAgents = nestingGranted &&
                            args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                        // 跳一层：把 rawId 当跳板，目标 = 它的全部嵌套子代理；不跳：就是它自己
                        val targets = resolveToolTargets(rawId, includeNestedSubAgents)
                        val payloads = targets.map { targetId ->
                            val logicalId = toHierarchicalLabel(targetId)
                            chatService.markSubAgentResultConsumed(currentConversationId, targetId)
                            chatService.stopGenerationNow(targetId, suppressedByParentAgent = true)
                            buildJsonObject {
                                put("conversation_id", logicalId)
                                put("status", "stopped")
                            }
                        }
                        val text = if (payloads.size == 1) {
                            payloads.first().toString()
                        } else {
                            buildJsonObject {
                                put("conversations", buildJsonArray { payloads.forEach(::add) })
                            }.toString()
                        }
                        listOf(UIMessagePart.Text(text))
                    }
                )
            )
        }

        if (allowCompress) {
            add(
                Tool(
                    name = "conversation_compress",
                    description = """
                        Compress a sub-agent conversation's history into a summary checkpoint, exactly like the human's manual "Compress History" button.
                        The sub-agent keeps running; its older messages stop being sent to the model and are replaced by the checkpoint summary (the original messages are kept for the user to read).
                        It uses the compression mode configured in the app's compression settings. If that sub-agent is generating, it finishes its current tool calls, pauses before its next request, compresses, then continues.
                    """.trimIndent().replace("\n", " "),
                    parameters = {
                        InputSchema.Obj(
                            properties = buildJsonObject {
                                put("conversation_id", buildJsonObject {
                                    put("type", "string")
                                    put("description", "ID of the sub-agent conversation to compress (e.g. 'sub_1', 'sub_2').")
                                })
                                if (nestingGranted) {
                                    put("include_nested_sub_agents", buildJsonObject {
                                        put("type", "boolean")
                                        put(
                                            "description",
                                            "Use `conversation_id` as a springboard and compress ALL of its nested sub-agents instead of the sub-agent itself. Defaults to false."
                                        )
                                    })
                                }
                                put("keep_recent_messages", buildJsonObject {
                                    put("type", "integer")
                                    put("description", "How many of the most recent messages to keep uncompressed. Omit to use that sub-agent's own setting.")
                                })
                                put("additional_prompt", buildJsonObject {
                                    put("type", "string")
                                    put("description", "Optional extra instructions for the compression (what to preserve or focus on).")
                                })
                            },
                            required = listOf("conversation_id"),
                        )
                    },
                    needsApproval = { approveCompress },
                    execute = {
                        val args = it.jsonObject
                        val rawId = args["conversation_id"]?.jsonPrimitive?.contentOrNull?.trim()
                            ?: error("conversation_id is required")
                        val includeNestedSubAgents = nestingGranted &&
                            args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                        val additionalPrompt = args["additional_prompt"]?.jsonPrimitive?.contentOrNull ?: ""
                        val explicitKeepRecent = args["keep_recent_messages"]?.jsonPrimitive?.intOrNull
                        // 跳一层：把 rawId 当跳板，目标 = 它的全部嵌套子代理；不跳：就是它自己
                        val targets = resolveToolTargets(rawId, includeNestedSubAgents)
                        val payloads = targets.map { targetId ->
                            val targetConv = resolveTargetConversation(targetId)
                                ?: error("Sub-agent '$rawId' not found in the current conversation")
                            val keepRecent = explicitKeepRecent
                                ?: settings?.getAssistantOf(targetConv)?.autoCompressKeepRecent
                                ?: 32
                            val result = chatService.compressConversation(
                                conversationId = targetId,
                                additionalPrompt = additionalPrompt,
                                keepRecentMessages = keepRecent,
                            )
                            buildJsonObject {
                                put("conversation_id", toHierarchicalLabel(targetId))
                                result.fold(
                                    onSuccess = { put("status", "compressed") },
                                    onFailure = { error ->
                                        put("status", "failed")
                                        put("error", error.message ?: error::class.simpleName ?: "unknown")
                                    },
                                )
                            }
                        }
                        val text = if (payloads.size == 1) {
                            payloads.first().toString()
                        } else {
                            buildJsonObject {
                                put("conversations", buildJsonArray { payloads.forEach(::add) })
                            }.toString()
                        }
                        listOf(UIMessagePart.Text(text))
                    }
                )
            )
        }

        if (allowDelete) {
            add(
                Tool(
                    name = "conversation_delete",
                    description = """
                        Permanently delete and remove a spawned sub-agent conversation by `conversation_id` (e.g. 'sub_1', 'sub_2').
                        Only sub-agent conversations belonging to the current chat can be deleted.
                    """.trimIndent().replace("\n", " "),
                    parameters = {
                        InputSchema.Obj(
                            properties = buildJsonObject {
                                put("conversation_id", buildJsonObject {
                                    put("type", "string")
                                    put("description", "ID of the sub-agent conversation to delete (e.g. 'sub_1', 'sub_2')")
                                })
                                if (nestingGranted) {
                                    put("include_nested_sub_agents", buildJsonObject {
                                        put("type", "boolean")
                                        put(
                                            "description",
                                            "Use `conversation_id` as a springboard and delete ALL of its nested sub-agents instead of the sub-agent itself. Defaults to false."
                                        )
                                    })
                                }
                            },
                            required = listOf("conversation_id")
                        )
                    },
                    needsApproval = { approveDelete },
                    execute = {
                        val args = it.jsonObject
                        val rawId = args["conversation_id"]?.jsonPrimitive?.contentOrNull?.trim()
                            ?: error("conversation_id is required")
                        val includeNestedSubAgents = nestingGranted &&
                            args["include_nested_sub_agents"]?.jsonPrimitive?.booleanOrNull == true
                        // 跳一层：把 rawId 当跳板，目标 = 它的全部嵌套子代理；不跳：就是它自己
                        val targets = resolveToolTargets(rawId, includeNestedSubAgents)
                        val payloads = targets.map { targetId ->
                            val logicalId = toHierarchicalLabel(targetId)
                            val deleted = chatService.deleteSubConversation(
                                // 嵌套子代理从它自己的父会话里摘除；直接子代理沿用当前会话
                                parentConversationId = if (isOwnedSubAgentConversation(targetId)) currentConversationId else null,
                                targetConversationId = targetId,
                                stopTimeoutMs = SUB_AGENT_DELETE_STOP_TIMEOUT_MS,
                            )
                            buildJsonObject {
                                put("conversation_id", logicalId)
                                if (deleted) {
                                    put("status", "deleted")
                                } else {
                                    put("status", "not_deleted")
                                    put(
                                        "error",
                                        "The sub-agent is still finishing its cancelled turn (waited ${SUB_AGENT_DELETE_STOP_TIMEOUT_MS / 1000}s). " +
                                            "Nothing was deleted, so the late save cannot write the conversation back. Retry later, or check that it has stopped."
                                    )
                                }
                            }
                        }
                        val text = if (payloads.size == 1) {
                            payloads.first().toString()
                        } else {
                            buildJsonObject {
                                put("conversations", buildJsonArray { payloads.forEach(::add) })
                            }.toString()
                        }
                        listOf(UIMessagePart.Text(text))
                    }
                )
            )
        }
    }
}

private fun conversationSearchTool(search: suspend (query: String) -> List<MessageSearchResult>) = Tool(
    name = "conversation_search",
    description = """
        Full-text search across the user's past conversations to recall specific information they mentioned before.
        Use focused keywords. Run multiple searches with different keywords if needed.
        Each result includes the conversation title, a snippet with matched keywords wrapped in [brackets], and the date.
    """.trimIndent(),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "Keywords to search for in past conversation messages")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put(
                        "description",
                        "Maximum number of results to return (default: 15, max: 50)"
                    )
                })
            },
            required = listOf("query")
        )
    },
    execute = {
        val query = it.jsonObject["query"]?.jsonPrimitive?.contentOrNull
            ?: error("query is required")
        val limit = (it.jsonObject["limit"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 50)
        val results = search(query).take(limit)
        val payload = buildJsonArray {
            results.forEach { result ->
                add(buildJsonObject {
                    put("conversation_id", result.conversationId)
                    put("title", result.title.ifBlank { "Untitled" })
                    put("snippet", result.snippet)
                    put("date", result.updateAt.toLocalDate())
                })
            }
        }
        listOf(UIMessagePart.Text(JsonInstantPretty.encodeToString(payload)))
    }
)

private const val SUB_AGENT_READ_DEFAULT_LIMIT = 5
private const val READ_DEFAULT_LIMIT = 20
private const val READ_MAX_LIMIT = 40
private const val READ_MESSAGE_LENGTH = 12_000

private fun buildSubConversationReadPayload(
    logicalId: String,
    result: me.rerere.rikkahub.service.SubConversationStepReadResult,
    nestedSubAgents: kotlinx.serialization.json.JsonArray? = null,
): kotlinx.serialization.json.JsonObject = buildJsonObject {
    put("conversation_id", logicalId)
    put("title", result.title)
    put("status", result.status)
    result.assistantId?.let { id -> put("assistant_id", id.toString()) }
    result.assistantName?.let { name -> put("assistant_name", name) }
    result.modelName?.let { model -> put("model", model) }
    if (!result.processingStatus.isNullOrBlank()) {
        put("processing_status", result.processingStatus)
    }
    if (result.pendingApprovalTools.isNotEmpty()) {
        put("pending_approval_tools", buildJsonArray {
            result.pendingApprovalTools.forEach { pt ->
                add(buildJsonObject {
                    put("tool_call_id", pt.toolCallId)
                    put("tool", pt.toolName)
                    put("input", pt.input)
                    put("allow_agent_approval", pt.allowAgentApproval)
                    put("allow_user_approval", pt.allowUserApproval)
                })
            }
        })
    }
    put("total_messages", result.totalMessages)
    put("total_steps", result.totalSteps)
    put("returned_steps", result.steps.size)
    result.steps.firstOrNull()?.let { put("first_step", it.step) }
    result.steps.lastOrNull()?.let { put("last_step", it.step) }
    result.prevOffset?.let { put("prev_offset", it) }
    result.nextOffset?.let { put("next_offset", it) }
    put("steps", buildJsonArray {
        result.steps.forEach { step -> add(subConversationStepJson(step)) }
    })
    // 该子代理自己派发的嵌套子代理清单（编号 + 标题 + 状态，不含步骤）：想看某一个再用它的编号读，或加跳一层全读
    if (nestedSubAgents != null && nestedSubAgents.isNotEmpty()) {
        put("nested_sub_agents", nestedSubAgents)
    }
    if (result.notes.isNotEmpty()) {
        put("notes", subConversationNotesJson(result.notes))
    }
}

/** 子代理用 `conversation_report` 留给主代理的记录；`step` 与 `conversation_read` 的步骤编号一致。 */
private fun subConversationNotesJson(notes: List<SubConversationNote>) = buildJsonArray {
    notes.forEach { note ->
        add(buildJsonObject {
            put("step", note.step)
            put("message", note.text)
        })
    }
}

/**
 * 只挂在子代理会话里的留言工具，见 [SUB_AGENT_REPORT_TOOL_NAME]。
 * 子代理并不知道自己是被另一个代理派来的，所以说明里把这层关系讲清楚。
 */
fun createSubAgentReportTool(): Tool = Tool(
    name = SUB_AGENT_REPORT_TOOL_NAME,
    description = buildString {
        append("Use this tool to mark something important so it is not lost. ")
        append("The user reading this conversation — and whoever continues after you — normally sees only your final answer, ")
        append("so anything important you say mid-turn can be lost unless you mark it here. ")
        append("Good uses: a decision that deviates from the instructions and why; an important finding or problem; ")
        append("an assumption you had to make; something the user needs to verify or do themselves. ")
        append("The mark is delivered together with your result and whenever your progress is checked. ")
        append("It does not interrupt anyone and you will not get an answer, so continue your work after calling it. ")
        append("Do not use it for routine progress updates, and still finish with your normal final answer as text.")
    },
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("message", buildJsonObject {
                    put("type", "string")
                    put("description", "The note. Write it so the user can understand it on its own.")
                })
            },
            required = listOf("message"),
        )
    },
    needsApproval = { false },
    execute = {
        val message = it.jsonObject["message"]?.jsonPrimitive?.contentOrNull
        require(!message.isNullOrBlank()) { "message is required" }
        listOf(UIMessagePart.Text(buildJsonObject { put("recorded", true) }.toString()))
    },
)

/** 时间线上的一步，`conversation_read` 与 `conversation_wait` 用同一种格式。 */
private fun subConversationStepJson(
    step: me.rerere.rikkahub.service.SubConversationStep,
): kotlinx.serialization.json.JsonObject = buildJsonObject {
    put("step", step.step)
    put("message", step.messagePosition)
    put("role", step.role)
    put("type", step.type)
    step.reasoning?.let { put("reasoning", it) }
    step.text?.let { put("text", it) }
    if (step.type == "tool") {
        step.toolCallId?.takeIf { it.isNotEmpty() }?.let { put("tool_call_id", it) }
        put("tool", step.toolName.orEmpty())
        put("input", parseJsonOrSanitizedString(step.toolInput.orEmpty()))
        step.toolOutput?.let { put("output", it) }
        step.approvalState?.let { put("approval_state", it) }
        put("executed", step.isExecuted == true)
        if (step.isPendingApproval) put("pending_approval", true)
        // 区分「没启动」/「启动了但结果没落地」/「被取消收尾过」
        step.startedAt?.let { put("started_at", it) }
        step.finishedAt?.let { put("finished_at", it) }
    }
    if (step.attachments.isNotEmpty()) {
        put("attachments", buildJsonArray {
            step.attachments.forEach { att ->
                add(buildJsonObject {
                    put("type", att.type)
                    att.name?.let { put("name", it) }
                    att.url?.let { put("url", it) }
                })
            }
        })
    }
    step.usage?.let { u ->
        put("usage", buildJsonObject {
            put("prompt_tokens", u.promptTokens)
            put("completion_tokens", u.completionTokens)
            put("cached_tokens", u.cachedTokens)
            put("total_tokens", u.totalTokens)
        })
    }
}

/**
 * 给后台记忆整理用的对话查询工具，只能看到 [assistantIds] 这些助手的对话：
 * 独立记忆库的助手不该读到别的助手的对话内容。
 */
fun createMemoryConversationTools(
    conversationRepo: ConversationRepository,
    assistantIds: Set<Uuid>,
): List<Tool> = listOf(
    conversationSearchTool { query -> conversationRepo.searchMessagesOfAssistants(query, assistantIds) },
    Tool(
        name = "conversation_read",
        description = """
            Read the messages of one conversation in full, by position.
            Use it when a message you were given was cut off, or a search snippet needs its surrounding context.
            Positions are the #numbers shown next to each message.
        """.trimIndent(),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("conversation_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Id of the conversation")
                    })
                    put("offset", buildJsonObject {
                        put("type", "integer")
                        put("description", "Position of the first message to return (default: 0)")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put(
                            "description",
                            "Maximum number of messages to return (default: $READ_DEFAULT_LIMIT, max: $READ_MAX_LIMIT)"
                        )
                    })
                },
                required = listOf("conversation_id")
            )
        },
        execute = {
            val args = it.jsonObject
            val conversation = args["conversation_id"]?.jsonPrimitive?.contentOrNull
                ?.let { id -> runCatching { Uuid.parse(id) }.getOrNull() }
                ?.let { id -> conversationRepo.getConversationById(id) }
                ?.takeIf { conversation -> conversation.assistantId in assistantIds }
                ?: error("conversation not found")
            val offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
            val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: READ_DEFAULT_LIMIT).coerceIn(1, READ_MAX_LIMIT)
            val messages = conversation.dialogueMessages()
            val payload = buildJsonObject {
                put("title", conversation.title.ifBlank { "Untitled" })
                put("total", messages.size)
                put("messages", buildJsonArray {
                    messages.drop(offset).take(limit).forEachIndexed { index, message ->
                        add(buildJsonObject {
                            put("position", offset + index)
                            put("role", message.role.name)
                            put("date", message.createdAt.date.toString())
                            put("text", message.toText().take(READ_MESSAGE_LENGTH))
                        })
                    }
                })
            }
            listOf(UIMessagePart.Text(payload.toString()))
        }
    ),
)

/** 当前分支上用户和助手的消息，位置编号以这个列表为准 */
internal fun Conversation.dialogueMessages(): List<UIMessage> =
    currentMessages.filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
