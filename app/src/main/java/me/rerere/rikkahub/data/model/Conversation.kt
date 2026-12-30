package me.rerere.rikkahub.data.model

import android.net.Uri
import androidx.core.net.toUri
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.ModelSnapshot
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.InstantSerializer
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.datastore.Settings
import java.time.Instant
import kotlin.uuid.Uuid

@Serializable
data class Conversation(
    val id: Uuid = Uuid.random(),
    val assistantId: Uuid,
    val title: String = "",
    val messageNodes: List<MessageNode>,
    val chatSuggestions: List<String> = emptyList(),
    val isPinned: Boolean = false,
    @Serializable(with = InstantSerializer::class)
    val createAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class)
    val updateAt: Instant = Instant.now(),
    val customSystemPrompt: String? = null,
    val modeInjectionIds: Set<Uuid> = emptySet(),
    val lorebookIds: Set<Uuid> = emptySet(),
    // 会话开始后固定的配置，null 表示尚未开始、跟随助手
    val config: ConversationConfig? = null,
    // Absolute path inside the workspace rootfs
    val workspaceCwd: String? = null,
    // 所属文件夹（助手内分组），null 表示未归入任何文件夹
    val folderId: Uuid? = null,
    @Transient
    val newConversation: Boolean = false
) {
    val files: List<Uri>
        get() = messageNodes
            .flatMap { node -> node.messages.flatMap { it.parts } }
            .localFileUrls()
            .map { it.toUri() }

    /**
     *  当前选中的 message
     */
    val currentMessages
        get(): List<UIMessage> {
            return messageNodes.map { node -> node.messages[node.selectIndex] }
        }

    /** 等待用户审批的工具调用 */
    val pendingToolCalls: List<UIMessagePart.Tool>
        get() = currentMessages.flatMap { message -> message.getTools().filter { it.isPending } }

    fun getMessageNodeByMessage(message: UIMessage): MessageNode? {
        return messageNodes.firstOrNull { node -> node.messages.contains(message) }
    }

    fun getMessageNodeByMessageId(messageId: Uuid): MessageNode? {
        return messageNodes.firstOrNull { node -> node.messages.any { it.id == messageId } }
    }

    fun updateCurrentMessages(messages: List<UIMessage>): Conversation {
        if (messages.isEmpty()) return this
        var newNodes: MutableList<MessageNode>? = null

        messages.forEachIndexed { index, message ->
            if (index <= this.messageNodes.lastIndex) {
                val node = (newNodes ?: this.messageNodes)[index]
                if (node.selectIndex in node.messages.indices && node.messages[node.selectIndex] === message) {
                    return@forEachIndexed
                }
                val existingIdx = node.messages.indexOfFirst { it.id == message.id }
                if (existingIdx >= 0 && node.messages[existingIdx] === message) {
                    return@forEachIndexed
                }

                val newMessages = ArrayList<UIMessage>(node.messages.size + if (existingIdx >= 0) 0 else 1)
                newMessages.addAll(node.messages)
                val newMessageIndex = if (existingIdx >= 0) {
                    newMessages[existingIdx] = message
                    node.selectIndex
                } else {
                    newMessages.add(message)
                    newMessages.lastIndex
                }

                val targetNodes = newNodes ?: ArrayList<MessageNode>(maxOf(this.messageNodes.size, messages.size)).also {
                    it.addAll(this.messageNodes)
                    newNodes = it
                }
                targetNodes[index] = node.copy(
                    messages = newMessages,
                    selectIndex = newMessageIndex
                )
            } else {
                val targetNodes = newNodes ?: ArrayList<MessageNode>(messages.size).also {
                    it.addAll(this.messageNodes)
                    newNodes = it
                }
                targetNodes.add(message.toMessageNode())
            }
        }

        val updatedNodes = newNodes ?: return this
        return this.copy(
            messageNodes = updatedNodes
        )
    }

    companion object {
        fun ofId(
            id: Uuid,
            assistantId: Uuid = DEFAULT_ASSISTANT_ID,
            messages: List<MessageNode> = emptyList(),
            newConversation: Boolean = false
        ) = Conversation(
            id = id,
            assistantId = assistantId,
            messageNodes = messages,
            newConversation = newConversation,
        )
    }
}

@Serializable
data class MessageNode(
    val id: Uuid = Uuid.random(),
    val messages: List<UIMessage>,
    val selectIndex: Int = 0,
    @Transient
    val isFavorite: Boolean = false,
) {
    val currentMessage get() = if (messages.isEmpty() || selectIndex !in messages.indices) {
        throw IllegalStateException("MessageNode has no valid current message: messages.size=${messages.size}, selectIndex=$selectIndex")
    } else {
        messages[selectIndex]
    }

    val role get() = messages.firstOrNull()?.role ?: MessageRole.USER

    companion object {
        fun of(message: UIMessage) = MessageNode(
            messages = listOf(message),
            selectIndex = 0
        )
    }
}

fun UIMessage.toMessageNode(): MessageNode {
    return MessageNode(
        messages = listOf(this),
        selectIndex = 0
    )
}

/**
 * 给还没有模型快照的消息补上快照，没有可补的消息时原样返回。
 *
 * 在保存会话时调用：新生成的消息由此带上快照，引入快照之前的旧消息也在会话下次保存时补齐。
 * 模型已经被删除的旧消息无从补起，保持原样。
 */
fun Conversation.fillModelSnapshots(settings: Settings): Conversation =
    fillModelSnapshots(settings = settings, fromNodeIndex = 0)

internal fun Conversation.fillModelSnapshots(settings: Settings, fromNodeIndex: Int): Conversation {
    if (messageNodes.isEmpty()) return this
    val safeStart = fromNodeIndex.coerceIn(0, messageNodes.size)
    var needsSnapshot = false
    for (i in safeStart until messageNodes.size) {
        val msgs = messageNodes[i].messages
        for (j in msgs.indices) {
            val m = msgs[j]
            if (m.modelSnapshot == null && m.modelId != null) {
                needsSnapshot = true
                break
            }
        }
        if (needsSnapshot) break
    }
    if (!needsSnapshot) return this

    val models = settings.providers.flatMap { it.models }.associateBy { it.id }
    if (models.isEmpty()) return this

    var updatedNodes: MutableList<MessageNode>? = null
    for (i in safeStart until messageNodes.size) {
        val node = messageNodes[i]
        var updatedMessages: MutableList<UIMessage>? = null
        for (j in node.messages.indices) {
            val msg = node.messages[j]
            val filled = msg.fillModelSnapshot(models)
            if (filled !== msg) {
                val targetMsgs = updatedMessages ?: ArrayList<UIMessage>(node.messages.size).also {
                    it.addAll(node.messages)
                    updatedMessages = it
                }
                targetMsgs[j] = filled
            }
        }
        if (updatedMessages != null) {
            val targetNodes = updatedNodes ?: ArrayList<MessageNode>(messageNodes.size).also {
                it.addAll(messageNodes)
                updatedNodes = it
            }
            targetNodes[i] = node.copy(messages = updatedMessages)
        }
    }
    return updatedNodes?.let { copy(messageNodes = it) } ?: this
}

private fun UIMessage.fillModelSnapshot(models: Map<Uuid, Model>): UIMessage {
    if (modelSnapshot != null) return this
    val model = modelId?.let(models::get) ?: return this
    return copy(modelSnapshot = ModelSnapshot(modelId = model.modelId, displayName = model.displayName))
}

/** 本地附件引用，包含工具结果中的嵌套附件。 */
internal fun List<UIMessagePart>.localFileUrls(): Set<String> = buildSet {
    this@localFileUrls.forEach { part ->
        val url = when (part) {
            is UIMessagePart.Image -> part.url
            is UIMessagePart.Document -> part.url
            is UIMessagePart.Video -> part.url
            is UIMessagePart.Audio -> part.url
            is UIMessagePart.Tool -> {
                addAll(part.output.localFileUrls())
                null
            }

            else -> null
        }
        if (url?.startsWith("file://") == true) add(url)
    }
}

private val SUB_CONVERSATION_TOOL_NAMES = setOf("conversation_send")
private val CONVERSATION_ID_JSON_REGEX = Regex(""""conversation_id"\s*:\s*"([^"]+)"""")
private val SUB_AGENT_INDEX_REGEX = Regex("""^(?:sub[_-]?|#)?(\d+)$""", RegexOption.IGNORE_CASE)

/**
 * 将主代理传入的局部子代理代号（如 `"sub_1"`、`"#1"`、`"1"` 或 Fork 映射前的旧 UUID 字符串）
 * 解析为当前主对话名下对应的真实子对话 [Uuid]。
 */
fun Conversation.resolveRealSubAgentId(rawId: String): Uuid? {
    val token = rawId.trim()
    if (token.isEmpty()) return null
    val deleted = config?.deletedChildConversationIds.orEmpty()
    val idMap = config?.subAgentIdMap.orEmpty()

    // 1. 直接命中映射表（含 "sub_1" 或 Fork 后的旧 UUID 字符串映射）
    idMap[token]?.takeIf { it != id && it !in deleted }?.let { return it }

    // 2. 归一化匹配（例如传入 "1"、"#1"、"sub-1" 均可匹配 "sub_1"，仅认准 subAgentIdMap，不做列表下标兜底以防删除后错位）
    val indexMatch = SUB_AGENT_INDEX_REGEX.matchEntire(token)
    if (indexMatch != null) {
        val normalizedKey = "sub_${indexMatch.groupValues[1]}"
        idMap[normalizedKey]?.takeIf { it != id && it !in deleted }?.let { return it }
        return null
    }

    // 3. 兼容未映射的旧对话真实 UUID
    val parsedUuid = runCatching { Uuid.parse(token) }.getOrNull() ?: return null
    if (parsedUuid == id || parsedUuid in deleted) return null
    if (parsedUuid in allChildConversationIds) return parsedUuid
    return null
}

/**
 * 获取当前主对话下某个真实子对话 [realChildId] 对主代理暴露的局部代号（如 `"sub_1"`、`"sub_2"`）。
 */
fun Conversation.resolveLogicalSubAgentId(realChildId: Uuid): String {
    val idMap = config?.subAgentIdMap.orEmpty()
    idMap.entries.firstOrNull { (k, v) -> v == realChildId && k.startsWith("sub_") }?.key?.let { return it }
    return realChildId.toString()
}

/**
 * 从根对话视角拼出层级编号，避免不同父会话下的局部编号撞名：
 * - 子代理（父会话就是根对话）：`parentLabel` 为空 → `"sub_1"`
 * - 嵌套子代理（父会话本身是子代理）：`parentLabel = "sub_1"`、局部编号 `"sub_1"` → `"sub_1.1"`
 *
 * [localLabel] 是父会话视角下的局部编号（[resolveLogicalSubAgentId] 的结果）。
 */
fun hierarchicalSubAgentLabel(parentLabel: String?, localLabel: String): String =
    if (parentLabel.isNullOrBlank()) localLabel else "$parentLabel.${localLabel.removePrefix("sub_")}"

/**
 * 提取当前主对话所关联/操控的所有真实子对话 UUID：
 * - 包含 [ConversationConfig.childConversationIds] 与 [ConversationConfig.subAgentIdMap] 中的真实子对话 ID；
 * - 仅扫描消息树中 `conversation_send` 成功执行后的 `tool.output`（不扫描不可信的 `tool.input`，防止入参伪造污染归属集合）。
 */
val Conversation.allChildConversationIds: Set<Uuid>
    get() = buildSet {
        val idMap = config?.subAgentIdMap.orEmpty()
        config?.childConversationIds?.let(::addAll)
        addAll(idMap.values)
        // 直接遍历 parts：原来每条消息都 getTools() / filterIsInstance() 各 new 一个 List，长会话里是几百次无用分配
        for (node in messageNodes) {
            for (message in node.messages) {
                for (part in message.parts) {
                    if (part !is UIMessagePart.Tool || part.toolName !in SUB_CONVERSATION_TOOL_NAMES) continue
                    for (outputPart in part.output) {
                        if (outputPart !is UIMessagePart.Text) continue
                        val text = outputPart.text
                        // 先做廉价的子串预检再跑正则：正则要求出现 conversation_id，没有就不可能命中
                        if (text.contains("\"error\"") || !text.contains("conversation_id")) continue
                        CONVERSATION_ID_JSON_REGEX.findAll(text).forEach { match ->
                            val rawToken = match.groupValues[1].trim()
                            val mapped = idMap[rawToken]
                            if (mapped != null) {
                                add(mapped)
                            } else if (rawToken !in idMap.keys) {
                                runCatching { Uuid.parse(rawToken) }.getOrNull()?.let(::add)
                            }
                        }
                    }
                }
            }
        }
        remove(id)
        config?.deletedChildConversationIds?.let(::removeAll)
    }


/**
 * 逐个按引用比较两个节点列表，返回开头「完全是同一个对象」的长度。
 *
 * [MessageNode] 是不可变 data class：保存 / 检查点只会 `copy` 出新对象，所以引用相同就等于
 * 内容与库里那份一致，可以跳过不写。用于增量落库时算出「从哪个下标开始需要重写」。
 * [previous] 为 null（不知道库里是什么）时返回 0，即整段都要写。
 */
internal fun commonUnchangedNodePrefix(previous: List<MessageNode>?, next: List<MessageNode>): Int {
    if (previous == null) return 0
    val limit = minOf(previous.size, next.size)
    var i = 0
    while (i < limit && previous[i] === next[i]) i++
    return i
}
