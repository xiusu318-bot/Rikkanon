package me.rerere.rikkahub.data.repository

import android.database.sqlite.SQLiteBlobTooBigException
import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.map
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.fts.MessageFtsManager
import me.rerere.rikkahub.data.db.fts.MessageSearchSort
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.FavoriteDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import java.time.Instant
import kotlin.uuid.Uuid

private const val TAG = "ConversationRepository"

// 节点写入分批大小：控制序列化时的瞬时字符串内存
private const val NODE_WRITE_BATCH_SIZE = 32

/** 增量写节点的计划：从哪个下标开始写，以及尾部结构（主键 / 位置）是否变了。 */
private data class NodeWritePlan(val writeFrom: Int, val tailStructureChanged: Boolean)

class ConversationRepository(
    private val conversationDAO: ConversationDAO,
    private val messageNodeDAO: MessageNodeDAO,
    private val favoriteDAO: FavoriteDAO,
    private val database: AppDatabase,
    private val filesManager: FilesManager,
    private val messageFtsManager: MessageFtsManager,
) {
    companion object {
        private const val PAGE_SIZE = 20
        private const val INITIAL_LOAD_SIZE = 40
    }

    suspend fun hasFileReference(fileUrl: String): Boolean =
        messageNodeDAO.hasFileReference(JsonInstant.encodeToString(fileUrl))

    suspend fun getRecentConversations(assistantId: Uuid, limit: Int = 10): List<Conversation> {
        return conversationDAO.getRecentConversationsOfAssistant(
            assistantId = assistantId.toString(),
            limit = limit
        ).map { entity ->
            val nodes = loadMessageNodes(entity.id)
            conversationEntityToConversation(entity, nodes)
        }
    }

    fun getConversationsOfAssistant(assistantId: Uuid): Flow<List<Conversation>> {
        return conversationDAO
            .getConversationsOfAssistant(assistantId.toString())
            .map { flow ->
                flow.map { entity ->
                    // 列表视图不需要完整的 nodes，使用空列表
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    /**
     * 监听一批父会话 ID 当前在数据库中是否仍存在及其所属助手（仅返回仍存在的：parentId -> parentAssistantId）。
     * 只查 id / assistant_id 两列并按 500 个一批分片；distinctUntilChanged 保证其它会话写库不会触发无意义发射。
     */
    fun observeExistingParentAssistants(parentIds: Collection<Uuid>): Flow<Map<Uuid, Uuid>> {
        val idStrings = parentIds.map { it.toString() }.distinct()
        if (idStrings.isEmpty()) return flowOf(emptyMap())
        val chunkFlows = idStrings.chunked(500).map { chunk ->
            conversationDAO.observeIdAssistantRefsByIds(chunk)
                .map { rows ->
                    buildMap {
                        rows.forEach { row ->
                            val id = runCatching { Uuid.parse(row.id) }.getOrNull() ?: return@forEach
                            val assistantId = runCatching { Uuid.parse(row.assistantId) }.getOrNull() ?: return@forEach
                            put(id, assistantId)
                        }
                    }
                }
                .distinctUntilChanged()
        }
        return combine(chunkFlows) { chunkMaps ->
            buildMap {
                chunkMaps.forEach { putAll(it) }
            }
        }.distinctUntilChanged()
    }

    fun getConversationsOfAssistantPaging(assistantId: Uuid): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.getConversationsOfAssistantPaging(assistantId.toString()) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun getUnfiledConversationsOfAssistantPaging(
        assistantId: Uuid,
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = {
            AbsoluteOffsetRefreshPagingSource(
                conversationDAO.getUnfiledConversationsOfAssistantPaging(
                    assistantId = assistantId.toString(),
                    sortByCreateTime = sortOrder == ConversationSortOrder.CREATE_TIME,
                )
            )
        }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun getConversationsOfFolderPaging(
        folderId: Uuid,
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = {
            AbsoluteOffsetRefreshPagingSource(
                conversationDAO.getConversationsOfFolderPaging(
                    folderId = folderId.toString(),
                    sortByCreateTime = sortOrder == ConversationSortOrder.CREATE_TIME,
                )
            )
        }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    suspend fun getConversationsOfAssistantPage(
        assistantId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        val pagingSource = conversationDAO.getConversationsOfAssistantPaging(assistantId.toString())
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    suspend fun searchConversationsOfAssistantPage(
        assistantId: Uuid,
        titleKeyword: String,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        val pagingSource = conversationDAO.searchConversationsOfAssistantPaging(
            assistantId = assistantId.toString(),
            searchText = titleKeyword
        )
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    suspend fun getUnfiledConversationsOfAssistantPage(
        assistantId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult = loadConversationPage(
        conversationDAO.getUnfiledConversationsOfAssistantPaging(assistantId.toString(), sortByCreateTime = false),
        offset,
        limit,
    )

    suspend fun getConversationsOfFolderPage(
        folderId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult = loadConversationPage(
        conversationDAO.getConversationsOfFolderPaging(folderId.toString(), sortByCreateTime = false),
        offset,
        limit,
    )

    private suspend fun loadConversationPage(
        pagingSource: PagingSource<Int, LightConversationEntity>,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    fun searchConversations(titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversations(titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    fun searchConversationsPaging(titleKeyword: String): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.searchConversationsPaging(titleKeyword) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun searchConversationsOfAssistant(assistantId: Uuid, titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversationsOfAssistant(assistantId.toString(), titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    fun searchConversationsOfAssistantPaging(assistantId: Uuid, titleKeyword: String): Flow<PagingData<Conversation>> =
        Pager(
            config = PagingConfig(
                pageSize = PAGE_SIZE,
                initialLoadSize = INITIAL_LOAD_SIZE,
                enablePlaceholders = false
            ),
            pagingSourceFactory = {
                conversationDAO.searchConversationsOfAssistantPaging(
                    assistantId.toString(),
                    titleKeyword
                )
            }
        ).flow.map { pagingData ->
            pagingData.map { entity ->
                conversationSummaryToConversation(entity)
            }
        }

    suspend fun getConversationById(uuid: Uuid): Conversation? {
        val entity = conversationDAO.getConversationById(uuid.toString())
        return if (entity != null) {
            val nodes = loadMessageNodes(entity.id)
            conversationEntityToConversation(entity, nodes)
        } else null
    }

    suspend fun existsConversationById(uuid: Uuid): Boolean {
        return conversationDAO.existsById(uuid.toString())
    }

    /** 某个助手下所有会话的标题（只查标题列），fork 算「标题(N)」去重用。 */
    suspend fun getTitlesOfAssistant(assistantId: Uuid): Set<String> =
        conversationDAO.getTitlesOfAssistant(assistantId.toString()).toSet()

    /**
     * 整段克隆一个会话的数据库行：只换主键 / 标题 / 配置，消息正文一个字节都不解析。
     *
     * fork 克隆子代理时用。原来是「整段读出来解析成对象 → 再序列化写回」，长会话里这两步白过两遍；
     * 这里直接搬行，正文、节点顺序、分支下标原样保留，语义与原来一致。
     * 调用方保证源会话不在内存里有未落库的改动（有的话先走内存克隆）。
     */
    suspend fun cloneConversationRows(
        sourceId: Uuid,
        newId: Uuid,
        title: String,
        config: String?,
    ) {
        val srcId = sourceId.toString()
        val dstId = newId.toString()
        database.withTransaction {
            val source = conversationDAO.getConversationById(srcId) ?: return@withTransaction
            val now = System.currentTimeMillis()
            conversationDAO.insert(
                source.copy(
                    id = dstId,
                    title = title,
                    nodes = "[]",
                    createAt = now,
                    updateAt = now,
                    chatSuggestions = "[]",
                    isPinned = false,
                    config = config ?: "",
                )
            )
            // 边读边写：一次只把 64 行的正文字符串拿在内存里，不整段堆起来
            var offset = 0
            val pageSize = 64
            while (true) {
                val page = messageNodeDAO.getNodesOfConversationPaged(srcId, pageSize, offset)
                if (page.isEmpty()) break
                messageNodeDAO.insertAll(
                    page.map { row ->
                        row.copy(
                            id = Uuid.random().toString(),
                            conversationId = dstId,
                        )
                    }
                )
                offset += page.size
            }
        }
    }

    suspend fun countConversations(): Int {
        return conversationDAO.countAll()
    }

    suspend fun countConversationsByAssistant(): Map<Uuid, Int> {
        return conversationDAO.countByAssistant().mapNotNull { row ->
            runCatching { Uuid.parse(row.assistantId) }.getOrNull()?.let { it to row.count }
        }.toMap()
    }

    suspend fun insertConversation(conversation: Conversation) {
        upsertConversation(conversation)
    }

    /**
     * 在单事务内原子执行「不存在则插入，存在则更新」，
     * 避免并发保存同一新建对话（特别是子代理并发创建/入队/检查点）时触发 `UNIQUE constraint failed`。
     * 返回值表示本次是否为首次插入。
     */
    /**
     * 在单事务内原子执行「不存在则插入，存在则更新」，
     * 避免并发保存同一新建对话（特别是子代理并发创建/入队/检查点）时触发 `UNIQUE constraint failed`。
     * 返回值表示本次是否为首次插入。
     *
     * [dirtyFromNodeIndex]：自上次成功落库以来最早变脏的节点下标（0 = 整段都要写）。
     * 只有该下标之后的尾部会被重新序列化并写入，长会话每轮收尾不再「全删全插 + 全量重分词」。
     * 调用方给的前缀会在事务内按主键 / 位置 / 分支下标再校验一次，对不上就退回全量重写。
     */
    suspend fun upsertConversation(conversation: Conversation, dirtyFromNodeIndex: Int = 0): Boolean {
        val convId = conversation.id.toString()
        val nodes = conversation.messageNodes
        // 构造实体要全量扫一遍 base64，放后台线程，别占调用方（可能是主线程）
        val entity = withContext(Dispatchers.Default) { conversationToConversationEntity(conversation) }
        var ftsFrom = 0
        val inserted = database.withTransaction {
            val exists = conversationDAO.existsById(convId)
            if (!exists) {
                conversationDAO.insert(entity)
                saveMessageNodes(convId, nodes)
                true
            } else {
                conversationDAO.update(entity)
                val plan = planNodeWrite(convId, nodes, dirtyFromNodeIndex)
                when {
                    // 前缀对不上：整段重写
                    plan.writeFrom <= 0 -> {
                        messageNodeDAO.deleteByConversation(convId)
                        saveMessageNodes(convId, nodes)
                    }
                    // 尾部结构变了（删过节点 / 换过分支 / 长度变了）：先清掉尾部再写，
                    // 否则被删节点的行会残留，同一 node_index 上还会出现两行
                    plan.tailStructureChanged -> {
                        messageNodeDAO.deleteFromIndex(convId, plan.writeFrom)
                        saveMessageNodes(convId, nodes, plan.writeFrom)
                    }
                    // 只是尾部内容变了：按主键 REPLACE，再删掉超出新长度的那几行
                    else -> {
                        saveMessageNodes(convId, nodes, plan.writeFrom)
                        messageNodeDAO.deleteFromIndex(convId, nodes.size)
                    }
                }
                ftsFrom = if (plan.tailStructureChanged) 0 else plan.writeFrom
                false
            }
        }
        messageFtsManager.indexConversation(conversation, ftsFrom)
        if (inserted) {
            runCatching {
                org.koin.mp.KoinPlatformTools.defaultContext().getOrNull()
                    ?.getOrNull<me.rerere.rikkahub.data.plugin.PluginBridge>()
                    ?.emit("conversation.create", kotlinx.serialization.json.buildJsonObject {
                        put("conversationId", kotlinx.serialization.json.JsonPrimitive(convId))
                        put("assistantId", kotlinx.serialization.json.JsonPrimitive(conversation.assistantId.toString()))
                        conversation.config?.parentConversationId?.let {
                            put("parentConversationId", kotlinx.serialization.json.JsonPrimitive(it.toString()))
                        }
                    })
            }
        }
        return inserted
    }

    suspend fun updateConversation(conversation: Conversation, dirtyFromNodeIndex: Int = 0) {
        upsertConversation(conversation, dirtyFromNodeIndex)
    }

    /**
     * 增量写节点前的安全闸门：把调用方给的脏区起点和库里的实际结构对一遍。
     * 准备跳过的前缀必须逐行对得上主键 / node_index / 分支下标，否则宁可整段重写；
     * 尾部结构是否变化决定「直接 REPLACE」还是「先删尾部再写」，也决定 FTS 要不要整段重算。
     */
    private suspend fun planNodeWrite(
        conversationId: String,
        nodes: List<MessageNode>,
        requestedDirtyFrom: Int,
    ): NodeWritePlan {
        val safe = requestedDirtyFrom.coerceIn(0, nodes.size)
        if (safe <= 0) return NodeWritePlan(0, true)
        val keys = messageNodeDAO.getNodeKeysOfConversation(conversationId)
        if (keys.size < safe) return NodeWritePlan(0, true)
        for (i in 0 until safe) {
            val key = keys[i]
            val node = nodes[i]
            if (key.nodeIndex != i || key.id != node.id.toString() || key.selectIndex != node.selectIndex) {
                return NodeWritePlan(0, true)
            }
        }
        var tailChanged = keys.size != nodes.size
        if (!tailChanged) {
            for (i in safe until nodes.size) {
                val key = keys[i]
                if (key.nodeIndex != i || key.id != nodes[i].id.toString()) {
                    tailChanged = true
                    break
                }
            }
        }
        return NodeWritePlan(safe, tailChanged)
    }

    /**
     * 连续工具调用期间的轻量级单步检查点落库：
     * - 仅在单事务内更新 `update_at` 并按 `REPLACE` 增量写入 `[dirtyFromNodeIndex, size)` 的尾部消息节点（通常仅最后 1 条助手节点）；
     * - 不执行全表删除重插、不覆盖置顶/文件夹等独立元数据列、不在中间步触发 FTS5 全文重分词（最终收尾的 [updateConversation] 统一更新 FTS）。
     */
    suspend fun checkpointConversation(
        conversation: Conversation,
        dirtyFromNodeIndex: Int = (conversation.messageNodes.size - 1).coerceAtLeast(0),
    ) {
        require(conversation.messageNodes.none { it.messages.any { message -> message.hasBase64Part() } })
        val convId = conversation.id.toString()
        val nodes = conversation.messageNodes
        val inserted = database.withTransaction {
            if (!conversationDAO.existsById(convId)) {
                conversationDAO.insert(conversationToConversationEntity(conversation))
                saveMessageNodes(convId, nodes)
                true
            } else {
                conversationDAO.updateTimestamp(convId, conversation.updateAt.toEpochMilli())
                val plan = planNodeWrite(convId, nodes, dirtyFromNodeIndex)
                if (plan.tailStructureChanged) {
                    messageNodeDAO.deleteFromIndex(convId, plan.writeFrom)
                }
                if (plan.writeFrom < nodes.size) {
                    saveMessageNodes(convId, nodes, plan.writeFrom)
                }
                messageNodeDAO.deleteFromIndex(convId, nodes.size)
                false
            }
        }
        if (inserted) {
            messageFtsManager.indexConversation(conversation)
        }
    }

    suspend fun deleteConversation(conversation: Conversation) {
        // 获取完整的 Conversation（包含 messageNodes）以正确清理文件
        val fullConversation = if (conversation.messageNodes.isEmpty()) {
            getConversationById(conversation.id) ?: conversation
        } else {
            conversation
        }
        messageFtsManager.deleteConversation(conversation.id.toString())
        database.withTransaction {
            // message_node 会通过 CASCADE 自动删除
            conversationDAO.delete(
                conversationToConversationEntity(conversation)
            )
        }
        filesManager.deleteChatFiles(fullConversation.files)
        runCatching {
            org.koin.mp.KoinPlatformTools.defaultContext().getOrNull()
                ?.getOrNull<me.rerere.rikkahub.data.plugin.PluginBridge>()
                ?.emit("conversation.delete", kotlinx.serialization.json.buildJsonObject {
                    put("conversationId", kotlinx.serialization.json.JsonPrimitive(conversation.id.toString()))
                    put("assistantId", kotlinx.serialization.json.JsonPrimitive(conversation.assistantId.toString()))
                })
        }
    }

    suspend fun searchMessages(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
        assistantId: Uuid? = null,
        conversationId: Uuid? = null,
        limit: Int = 50,
    ) = messageFtsManager.search(
        keyword,
        sort,
        assistantId?.let { listOf(it.toString()) },
        conversationId?.toString(),
        limit,
    )

    /** 先按会话汇总命中（每个会话一行 + 命中条数），用于「先定位对话，再看命中」。 */
    suspend fun searchConversations(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
        assistantId: Uuid? = null,
        limit: Int = 30,
    ) = messageFtsManager.searchConversations(
        keyword,
        sort,
        assistantId?.let { listOf(it.toString()) },
        limit,
    )

    /** 只在 [assistantIds] 这些助手的对话里搜索 */
    suspend fun searchMessagesOfAssistants(keyword: String, assistantIds: Set<Uuid>) =
        messageFtsManager.search(keyword, MessageSearchSort.RELEVANCE, assistantIds.map { it.toString() })

    suspend fun rebuildAllIndexes(onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }) {
        messageFtsManager.deleteAll()
        val allIds = conversationDAO.getAllIds()
        val total = allIds.size
        allIds.forEachIndexed { index, id ->
            val entity = conversationDAO.getConversationById(id) ?: return@forEachIndexed
            val nodes = loadMessageNodes(entity.id)
            val conversation = conversationEntityToConversation(entity, nodes)
            messageFtsManager.indexConversation(conversation)
            onProgress(index + 1, total)
        }
    }

    suspend fun deleteConversationOfAssistant(assistantId: Uuid) {
        getConversationsOfAssistant(assistantId).first().forEach { conversation ->
            deleteConversation(conversation)
        }
    }

    fun conversationToConversationEntity(conversation: Conversation): ConversationEntity {
        require(conversation.messageNodes.none { it.messages.any { message -> message.hasBase64Part() } })
        return ConversationEntity(
            id = conversation.id.toString(),
            title = conversation.title,
            nodes = "[]",  // nodes 现在存储在单独的表中
            createAt = conversation.createAt.toEpochMilli(),
            updateAt = conversation.updateAt.toEpochMilli(),
            assistantId = conversation.assistantId.toString(),
            chatSuggestions = JsonInstant.encodeToString(conversation.chatSuggestions),
            isPinned = conversation.isPinned,
            customSystemPrompt = conversation.customSystemPrompt ?: "",
            modeInjectionIds = JsonInstant.encodeToString(conversation.modeInjectionIds),
            lorebookIds = JsonInstant.encodeToString(conversation.lorebookIds),
            workspaceCwd = conversation.workspaceCwd ?: "",
            folderId = conversation.folderId?.toString() ?: "",
            config = conversation.config?.let { JsonInstant.encodeToString(it) } ?: "",
        )
    }

    fun conversationEntityToConversation(
        conversationEntity: ConversationEntity,
        messageNodes: List<MessageNode>
    ): Conversation {
        return Conversation(
            id = Uuid.parse(conversationEntity.id),
            title = conversationEntity.title,
            messageNodes = messageNodes.filter { it.messages.isNotEmpty() },
            createAt = Instant.ofEpochMilli(conversationEntity.createAt),
            updateAt = Instant.ofEpochMilli(conversationEntity.updateAt),
            assistantId = Uuid.parse(conversationEntity.assistantId),
            chatSuggestions = JsonInstant.decodeFromString(conversationEntity.chatSuggestions),
            isPinned = conversationEntity.isPinned,
            customSystemPrompt = conversationEntity.customSystemPrompt.ifEmpty { null },
            modeInjectionIds = JsonInstant.decodeFromString(conversationEntity.modeInjectionIds),
            lorebookIds = JsonInstant.decodeFromString(conversationEntity.lorebookIds),
            workspaceCwd = conversationEntity.workspaceCwd.ifEmpty { null },
            folderId = conversationEntity.folderId.ifEmpty { null }?.let { Uuid.parse(it) },
            config = conversationEntity.config.ifEmpty { null }?.let { JsonInstant.decodeFromString(it) },
        )
    }

    fun getPinnedConversations(): Flow<List<Conversation>> {
        return conversationDAO
            .getPinnedConversations()
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    suspend fun updatePinStatus(conversationId: Uuid, isPinned: Boolean) {
        conversationDAO.updatePinStatus(
            id = conversationId.toString(),
            isPinned = isPinned,
        )
    }

    /** 单列更新标题，避免异步生成标题完成后拿旧整行快照覆盖流式消息或子代理配置。 */
    suspend fun updateConversationTitle(conversationId: Uuid, title: String) {
        conversationDAO.updateTitle(
            id = conversationId.toString(),
            title = title,
        )
    }

    /** 单列更新建议列表，避免异步生成建议完成后拿旧整行快照覆盖流式消息或子代理配置。 */
    suspend fun updateConversationSuggestions(conversationId: Uuid, suggestions: List<String>) {
        conversationDAO.updateSuggestions(
            id = conversationId.toString(),
            suggestions = JsonInstant.encodeToString(suggestions),
        )
    }

    /** 按 `parentConversationId` 从数据库反查归属该主对话的全部子代理会话摘要，作为主对话 `config` 映射丢失时的兜底修复来源。 */
    suspend fun getSubConversationsOfParent(parentId: Uuid): List<Conversation> {
        return conversationDAO.getConversationsReferencingParent(parentId.toString())
            .mapNotNull { entity ->
                runCatching { conversationSummaryToConversation(entity) }.getOrNull()
            }
            .filter { conv ->
                conv.id != parentId && conv.config?.parentConversationId == parentId
            }
    }

    /** 批量按 ID 查询轻量会话摘要（跳过 nodes 消息体），用于顶栏子代理列表与侧边栏树状展示，避免把大量 [Fork] 副本全量加载进内存。 */
    suspend fun getConversationSummariesByIds(ids: Collection<Uuid>): Map<Uuid, Conversation> {
        if (ids.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Uuid, Conversation>(ids.size)
        ids.map { it.toString() }.distinct().chunked(500).forEach { chunk ->
            conversationDAO.getLightConversationsByIds(chunk).forEach { entity ->
                runCatching { conversationSummaryToConversation(entity) }
                    .getOrNull()
                    ?.let { conv -> result[conv.id] = conv }
            }
        }
        return result
    }

    suspend fun updateConversationAssistant(conversationId: Uuid, assistantId: Uuid) {
        conversationDAO.updateAssistantId(conversationId.toString(), assistantId.toString())
    }

    /**
     * 只更新会话持有的配置（含注入绑定和工作目录），不重写消息节点。
     */
    suspend fun updateConversationConfig(conversation: Conversation) {
        conversationDAO.updateConfig(
            id = conversation.id.toString(),
            config = conversation.config?.let { JsonInstant.encodeToString(it) } ?: "",
            modeInjectionIds = JsonInstant.encodeToString(conversation.modeInjectionIds),
            lorebookIds = JsonInstant.encodeToString(conversation.lorebookIds),
            workspaceCwd = conversation.workspaceCwd ?: "",
        )
    }

    /**
     * 单列更新会话的文件夹归属，folderId 为 null 表示移出文件夹（未归类）。
     */
    suspend fun updateConversationFolderId(conversationId: Uuid, folderId: Uuid?) {
        conversationDAO.updateFolderId(
            id = conversationId.toString(),
            folderId = folderId?.toString() ?: ""
        )
    }

    private fun conversationSummaryToConversation(entity: LightConversationEntity): Conversation {
        return Conversation(
            id = Uuid.parse(entity.id),
            assistantId = Uuid.parse(entity.assistantId),
            title = entity.title,
            messageNodes = emptyList(),
            createAt = Instant.ofEpochMilli(entity.createAt),
            updateAt = Instant.ofEpochMilli(entity.updateAt),
            isPinned = entity.isPinned,
            folderId = entity.folderId.ifBlank { null }?.let(Uuid::parse),
            config = if (entity.config.isBlank()) null else runCatching {
                JsonInstant.decodeFromString<me.rerere.rikkahub.data.model.ConversationConfig>(entity.config)
            }.getOrNull(),
        )
    }

    private suspend fun loadMessageNodes(conversationId: String): List<MessageNode> {
        val favoriteNodeIds = favoriteDAO
            .getFavoriteNodeIdsOfConversation(conversationId)
            .mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }
            .toSet()

        return database.withTransaction {
            val nodes = mutableListOf<MessageNode>()
            var offset = 0
            val pageSize = 64
            while (true) {
                val page: List<MessageNodeEntity>? = try {
                    messageNodeDAO.getNodesOfConversationPaged(conversationId, pageSize, offset)
                } catch (e: SQLiteBlobTooBigException) {
                    null
                } catch (e: CancellationException) {
                    // CancellationException 是 IllegalStateException 的子类，必须先重新抛出，否则取消后会在事务内无限循环
                    throw e
                } catch (e: IllegalStateException) {
                    null
                }

                if (page != null) {
                    if (page.isEmpty()) break
                    page.forEach { entity ->
                        val messages = JsonInstant.decodeFromString<List<UIMessage>>(entity.messages)
                        val nodeId = Uuid.parse(entity.id)
                        nodes.add(
                            MessageNode(
                                id = nodeId,
                                messages = messages,
                                selectIndex = entity.selectIndex,
                                isFavorite = favoriteNodeIds.contains(nodeId)
                            )
                        )
                    }
                    offset += page.size
                } else {
                    // 当整页合计或单条超长连续工具调用突破 Android SQLite CursorWindow (2MB) 上限时，
                    // 退化为按元数据 + 256K 字符分片流式拼接读取，杜绝整页 64 条消息被静默跳过丢失。
                    val metas = messageNodeDAO.getNodeMetasPaged(conversationId, pageSize, offset)
                    if (metas.isEmpty()) break
                    val chunkChars = 262_144
                    metas.forEach { meta ->
                        val sb = StringBuilder(meta.msgLen.coerceAtLeast(16))
                        var pos = 1
                        while (pos <= meta.msgLen) {
                            val part = messageNodeDAO.getNodeMessagesChunk(meta.id, pos, chunkChars)
                                ?: break
                            if (part.isEmpty()) break
                            sb.append(part)
                            pos += part.length
                        }
                        runCatching {
                            val messages = JsonInstant.decodeFromString<List<UIMessage>>(sb.toString())
                            val nodeId = Uuid.parse(meta.id)
                            nodes.add(
                                MessageNode(
                                    id = nodeId,
                                    messages = messages,
                                    selectIndex = meta.selectIndex,
                                    isFavorite = favoriteNodeIds.contains(nodeId)
                                )
                            )
                        }.onFailure { Log.w(TAG, "loadMessageNodes failed", it) }
                    }
                    offset += metas.size
                }
            }
            nodes
        }
    }

    /**
     * 把 [fromIndex, size) 这段节点序列化后写入（按主键 REPLACE）。
     * 分批做：长会话一次性把所有节点的 JSON 字符串同时建在内存里，峰值会直接翻倍。
     */
    private suspend fun saveMessageNodes(
        conversationId: String,
        nodes: List<MessageNode>,
        fromIndex: Int = 0,
    ) {
        var index = fromIndex.coerceIn(0, nodes.size)
        while (index < nodes.size) {
            val end = minOf(index + NODE_WRITE_BATCH_SIZE, nodes.size)
            val entities = ArrayList<MessageNodeEntity>(end - index)
            for (i in index until end) {
                val node = nodes[i]
                entities.add(
                    MessageNodeEntity(
                        id = node.id.toString(),
                        conversationId = conversationId,
                        nodeIndex = i,
                        messages = JsonInstant.encodeToString(node.messages),
                        selectIndex = node.selectIndex
                    )
                )
            }
            messageNodeDAO.insertAll(entities)
            index = end
        }
    }
}

/**
 * 轻量级的会话查询结果，不包含 nodes 和 suggestions 字段
 */
data class LightConversationEntity(
    val id: String,
    val assistantId: String,
    val title: String,
    val isPinned: Boolean,
    val createAt: Long,
    val updateAt: Long,
    val folderId: String = "",
    val config: String = "",
)

data class ConversationPageResult(
    val items: List<Conversation>,
    val nextOffset: Int?,
)
