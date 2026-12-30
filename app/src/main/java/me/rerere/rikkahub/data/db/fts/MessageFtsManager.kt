package me.rerere.rikkahub.data.db.fts

import android.util.Log
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.model.Conversation
import java.time.Instant
import kotlin.uuid.Uuid

data class MessageSearchResult(
    val nodeId: String,
    val messageId: String,
    val conversationId: String,
    val title: String,
    val snippet: String,
    val updateAt: Instant,
)

enum class MessageSearchSort(val orderBy: String) {
    RELEVANCE("message_fts.rank, conversation.update_at DESC"),
    NEWEST_FIRST("conversation.update_at DESC, message_fts.rank"),
    OLDEST_FIRST("conversation.update_at ASC, message_fts.rank"),
}

/** 一个会话的命中汇总：第一层只告诉用户「哪个会话、命中几条」。 */
data class ConversationSearchSummary(
    val conversationId: String,
    val title: String,
    val updateAt: Instant,
    val hitCount: Int,
)

private const val TAG = "MessageFtsManager"

// 增量重建 FTS 时按 node_id 过滤的 IN 参数上限（远低于 SQLite 变量数上限）
private const val MAX_NODE_ID_ARGS = 400

/**
 * 建立消息索引用到的表，每次打开数据库时调用。
 *
 * message_fts 是 FTS5 虚表，除 rowid 外的列都无法用索引定位，按 conversation_id 删除会扫描全部消息；
 * 所以另用普通表 message_fts_rowid 记录每行索引属于哪个会话，按会话增删都先经它查出 rowid。
 * title、update_at 两列已不再写入，搜索时从 conversationentity 读取，保留只是为了已有索引不用重建。
 */
internal fun createMessageFtsTables(db: SupportSQLiteDatabase) {
    db.execSQL(
        """
        CREATE VIRTUAL TABLE IF NOT EXISTS message_fts USING fts5(
            text,
            node_id UNINDEXED,
            message_id UNINDEXED,
            conversation_id UNINDEXED,
            title UNINDEXED,
            update_at UNINDEXED,
            tokenize = 'simple'
        )
        """.trimIndent()
    )
    val hasRowidTable = db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'message_fts_rowid'")
        .use { it.moveToFirst() }
    if (hasRowidTable) return
    db.beginTransaction()
    try {
        db.execSQL("CREATE TABLE message_fts_rowid(fts_rowid INTEGER PRIMARY KEY, conversation_id TEXT NOT NULL)")
        db.execSQL("CREATE INDEX index_message_fts_rowid_conversation_id ON message_fts_rowid(conversation_id)")
        // 旧版本建好的索引只需补上对应关系，读一遍 message_fts 的内容表，不用重新分词
        db.execSQL(
            "INSERT INTO message_fts_rowid(fts_rowid, conversation_id) SELECT rowid, conversation_id FROM message_fts"
        )
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

private class IndexedMessage(val rowid: Long, val nodeId: String, val text: String)

class MessageFtsManager(private val database: AppDatabase) {

    private val db get() = database.openHelper.writableDatabase

    /**
     * 增量更新会话的索引：只重写新增或内容变了的消息，删掉已不存在的消息。
     * 每次保存会话都会调用，长会话里大部分消息没变，不必整份删掉重新分词。
     *
     * [fromNodeIndex] 及之后的节点才会被重算（调用方保证这些节点之前的索引行仍然有效），传 0 即整段重算。
     * 脏区之外的索引行既不读也不动：长会话每次保存不再把全部索引文本读出来逐条比对。
     */
    suspend fun indexConversation(conversation: Conversation, fromNodeIndex: Int = 0) = database.withTransaction {
        // 子代理临时会话不纳入全局历史消息 FTS 索引，避免子代理高频工具调用时产生多余的分词与磁盘 I/O
        if (conversation.config?.parentConversationId != null) return@withTransaction
        val nodes = conversation.messageNodes
        val safeFrom = fromNodeIndex.coerceIn(0, nodes.size)
        if (safeFrom >= nodes.size) return@withTransaction
        val conversationId = conversation.id.toString()
        val dirtyNodeIds = HashSet<String>(nodes.size - safeFrom)
        for (i in safeFrom until nodes.size) dirtyNodeIds.add(nodes[i].id.toString())

        val indexed = HashMap<String, IndexedMessage>()
        val stale = mutableListOf<Long>()
        // 脏节点不多时直接在 SQL 里按 node_id 过滤，避免把整段会话的索引文本读进内存
        val filtered = dirtyNodeIds.size <= MAX_NODE_ID_ARGS
        val sql = buildString {
            append("SELECT f.rowid, f.node_id, f.message_id, f.text ")
            append("FROM message_fts_rowid AS r JOIN message_fts AS f ON f.rowid = r.fts_rowid ")
            append("WHERE r.conversation_id = ?")
            if (filtered) {
                append(" AND f.node_id IN (")
                append(dirtyNodeIds.joinToString(",") { "?" })
                append(")")
            }
        }
        val args: Array<Any> = if (filtered) {
            ArrayList<Any>(1 + dirtyNodeIds.size).apply {
                add(conversationId)
                addAll(dirtyNodeIds)
            }.toTypedArray()
        } else {
            arrayOf<Any>(conversationId)
        }
        db.query(sql, args).use {
            while (it.moveToNext()) {
                val nodeId = it.getString(1)
                // 脏区之外的索引行保持原样：那些节点没被重写，不存在需要清理的残留
                if (nodeId !in dirtyNodeIds) continue
                val row = IndexedMessage(it.getLong(0), nodeId, it.getString(3))
                if (indexed.putIfAbsent(it.getString(2), row) != null) stale.add(row.rowid)
            }
        }
        for (i in safeFrom until nodes.size) {
            val node = nodes[i]
            val nodeId = node.id.toString()
            node.messages.forEach { message ->
                val text = message.extractFtsText()
                val existing = indexed.remove(message.id.toString())
                if (existing != null && existing.nodeId == nodeId && existing.text == text) return@forEach
                existing?.let { stale.add(it.rowid) }
                if (text.isNotBlank()) {
                    db.execSQL(
                        "INSERT INTO message_fts(text, node_id, message_id, conversation_id) VALUES (?, ?, ?, ?)",
                        arrayOf(text, nodeId, message.id.toString(), conversationId)
                    )
                    db.execSQL(
                        "INSERT OR REPLACE INTO message_fts_rowid(fts_rowid, conversation_id) VALUES (last_insert_rowid(), ?)",
                        arrayOf(conversationId)
                    )
                }
            }
        }
        indexed.values.forEach { stale.add(it.rowid) }
        stale.forEach { rowid ->
            db.execSQL("DELETE FROM message_fts WHERE rowid = ?", arrayOf(rowid))
            db.execSQL("DELETE FROM message_fts_rowid WHERE fts_rowid = ?", arrayOf(rowid))
        }
    }

    suspend fun updateTitle(conversationId: String, title: String) {
        // 标题改为联表从 conversationentity 读取，无需改写 FTS
    }

    suspend fun deleteConversation(conversationId: String) = database.withTransaction {
        db.execSQL(
            "DELETE FROM message_fts WHERE rowid IN (SELECT fts_rowid FROM message_fts_rowid WHERE conversation_id = ?)",
            arrayOf(conversationId)
        )
        db.execSQL("DELETE FROM message_fts_rowid WHERE conversation_id = ?", arrayOf(conversationId))
    }

    suspend fun deleteAll() = database.withTransaction {
        db.execSQL("DELETE FROM message_fts")
        db.execSQL("DELETE FROM message_fts_rowid")
    }

    /**
     * 某个会话里的命中（[conversationId] 为空则搜全部会话）。
     * 高频词在一个长会话里能命中几十条，所以默认由 [searchConversations] 先按会话汇总，再进来看命中。
     */
    suspend fun search(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
        assistantIds: List<String>? = null,
        conversationId: String? = null,
        limit: Int = 50,
    ): List<MessageSearchResult> = withContext(Dispatchers.IO) {
        val results = mutableListOf<MessageSearchResult>()
        if (assistantIds != null && assistantIds.isEmpty()) return@withContext results
        val matchQuery = buildFtsMatchQuery(keyword, ::simpleQuery) ?: return@withContext results
        val assistantFilter = if (assistantIds != null) {
            "AND conversation.assistant_id IN (${assistantIds.joinToString { "?" }})"
        } else {
            ""
        }
        val conversationFilter = if (conversationId != null) "AND message_fts.conversation_id = ?" else ""
        // 标题和更新时间以会话表为准，改标题、发消息都不用改写索引
        val cursor = db.query(
            """
            SELECT message_fts.node_id, message_fts.message_id, message_fts.conversation_id,
                   conversation.title, conversation.update_at,
                   simple_snippet(message_fts, 0, '[', ']', '...', 30) AS snippet
            FROM message_fts
            JOIN conversationentity AS conversation ON conversation.id = message_fts.conversation_id
            WHERE message_fts.text MATCH ?
              AND (conversation.config IS NULL OR conversation.config NOT LIKE '%"parentConversationId":"%')
              $conversationFilter
              $assistantFilter
            ORDER BY ${sort.orderBy}
            LIMIT ?
            """.trimIndent(),
            arrayOf<Any>(
                matchQuery,
                *listOfNotNull(conversationId).toTypedArray(),
                *assistantIds.orEmpty().toTypedArray(),
                limit,
            )
        )
        Log.i(TAG, "search: $keyword")
        cursor.use {
            while (it.moveToNext()) {
                val nodeId = it.getString(0)
                val messageId = it.getString(1)
                val conversationId = it.getString(2)
                val title = it.getString(3)
                val updateAt = Instant.ofEpochMilli(it.getLong(4))
                val snippet = it.getString(5)
                results.add(
                    MessageSearchResult(
                        nodeId = nodeId,
                        messageId = messageId,
                        conversationId = conversationId,
                        title = title,
                        snippet = snippet,
                        updateAt = updateAt,
                    )
                )
            }
        }
        results
    }

    /**
     * 第一层：按会话汇总命中，每个会话一行，带命中条数。
     *
     * 高频词在一个长会话里能命中几十条，平铺出来会把别的会话整个挤掉；
     * 先定位会话，再进会话看命中（[search] 传 conversationId）。
     */
    suspend fun searchConversations(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
        assistantIds: List<String>? = null,
        limit: Int = 30,
    ): List<ConversationSearchSummary> = withContext(Dispatchers.IO) {
        val results = mutableListOf<ConversationSearchSummary>()
        if (assistantIds != null && assistantIds.isEmpty()) return@withContext results
        val matchQuery = buildFtsMatchQuery(keyword, ::simpleQuery) ?: return@withContext results
        val assistantFilter = if (assistantIds != null) {
            "AND conversation.assistant_id IN (${assistantIds.joinToString { "?" }})"
        } else {
            ""
        }
        // 相关度取该会话里最好的一条；snippet 这类辅助函数在 GROUP BY 里用不了，这一层不带摘要
        val orderBy = when (sort) {
            MessageSearchSort.RELEVANCE -> "MIN(message_fts.rank), conversation.update_at DESC"
            MessageSearchSort.NEWEST_FIRST -> "conversation.update_at DESC"
            MessageSearchSort.OLDEST_FIRST -> "conversation.update_at ASC"
        }
        val cursor = db.query(
            """
            SELECT message_fts.conversation_id, conversation.title, conversation.update_at, COUNT(*)
            FROM message_fts
            JOIN conversationentity AS conversation ON conversation.id = message_fts.conversation_id
            WHERE message_fts.text MATCH ?
              AND (conversation.config IS NULL OR conversation.config NOT LIKE '%"parentConversationId":"%')
              $assistantFilter
            GROUP BY message_fts.conversation_id
            ORDER BY $orderBy
            LIMIT ?
            """.trimIndent(),
            arrayOf<Any>(matchQuery, *assistantIds.orEmpty().toTypedArray(), limit)
        )
        cursor.use {
            while (it.moveToNext()) {
                results.add(
                    ConversationSearchSummary(
                        conversationId = it.getString(0),
                        title = it.getString(1),
                        updateAt = Instant.ofEpochMilli(it.getLong(2)),
                        hitCount = it.getInt(3),
                    )
                )
            }
        }
        results
    }

    // simple 扩展生成的查询，带拼音展开和前缀匹配
    private fun simpleQuery(text: String): String =
        db.query(
            "SELECT simple_query(?)",
            arrayOf(text)
        ).use { if (it.moveToFirst()) it.getString(0).orEmpty() else "" }
}

/**
 * 把搜索词拼成 FTS5 查询，各段之间用 AND 连接：
 * - 英文和数字交给 [asciiQuery]（simple_query，支持拼音和前缀匹配）；
 * - 中文等其他字符按连续片段拼成**一个短语**：每个字单独加引号再用 `+` 连起来
 *   （FTS5 的 `+` 把两侧拼成一个短语，要求按顺序紧挨着出现），等于精确子串匹配；
 * - 标点、符号、空白在索引里不成词（分词器会丢掉），这里当分隔符：既不会因为句子里夹着
 *   一个逗号就整句搜不到，也不会把标点当成必须命中的词。
 *
 * 原来中文是拆成单字用 NEAR 连起来的：NEAR 不看顺序，还允许中间夹字，搜一句句子等于
 * 「这些字在附近一起出现」，倒序、夹字的都会命中；带标点的句子更是直接零结果。
 * 没有可搜索的内容时返回 null。
 */
internal fun buildFtsMatchQuery(keyword: String, asciiQuery: (String) -> String): String? {
    val terms = ArrayList<String>()
    val segment = StringBuilder()
    var segmentIsAscii = false

    fun flush() {
        if (segment.isEmpty()) return
        val text = segment.toString()
        segment.setLength(0)
        val term = if (segmentIsAscii) asciiQuery(text) else phraseQuery(text)
        if (term.isNotBlank()) terms += term
    }

    var index = 0
    while (index < keyword.length) {
        val codePoint = keyword.codePointAt(index)
        val charCount = Character.charCount(codePoint)
        when {
            isQuerySeparator(codePoint) -> flush()
            else -> {
                val isAscii = isAsciiLetterOrDigit(codePoint)
                // 英文数字和中文的切分方式不同，碰到边界就各成一段
                if (segment.isNotEmpty() && isAscii != segmentIsAscii) flush()
                segmentIsAscii = isAscii
                segment.appendCodePoint(codePoint)
            }
        }
        index += charCount
    }
    flush()
    return terms.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
}

/** 一段连续的中文：每个字单独加引号，用 `+` 拼成一个短语（按顺序紧挨着出现）。 */
private fun phraseQuery(text: String): String =
    text.codePoints().toArray().joinToString(" + ") { "\"${String(Character.toChars(it))}\"" }

private fun isAsciiLetterOrDigit(codePoint: Int): Boolean =
    codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code || codePoint in '0'.code..'9'.code

/** 空白、标点、符号：分词器不会给它们出 token，查询里当分隔符。 */
private fun isQuerySeparator(codePoint: Int): Boolean {
    if (Character.isWhitespace(codePoint)) return true
    // getType 返回 Int，这几个类别常量是 Byte
    return when (Character.getType(codePoint).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
        Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
        Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true
        else -> false
    }
}

private fun UIMessage.extractFtsText(): String =
    parts.filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .trim()
