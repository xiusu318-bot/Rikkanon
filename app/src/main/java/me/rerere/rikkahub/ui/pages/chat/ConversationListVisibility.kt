package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.model.Conversation
import kotlin.uuid.Uuid

/**
 * 抽屉子代理独立行是否隐藏（只由数据库父子归属与当前列表助手决定，绝不依赖分页加载窗口）：
 *
 * - 普通主会话（无 parentConversationId）：显示独立行。
 * - 当前主对话锚点本身：始终显示，避免当前所在行消失。
 * - 父会话在数据库里真被删除（parentAssistantIds 中对应值为 null）：释放出来，显示独立行。
 * - 父会话仍在数据库：
 *   - 父会话也属于当前列表助手（主助手 A 的列表）：隐藏独立行，只挂在父会话的 ▸ N 树下；
 *     跨文件夹时去父会话所在文件夹的树下即可找到它（树下子项按 ID 加载，不受子会话 folder_id 限制）。
 *   - 父会话属于别的助手（即当前是子代理自己助手 B 的列表）：显示独立行，保证 B 的列表可用。
 * - 父会话状态尚未查回（map 中尚无该 key）：先按已挂载隐藏，避免首帧先冒出独立行再消失；
 *   随后若确认父已删除，一次性释放出来。
 */
internal fun isSubAgentStandaloneHidden(
    conversation: Conversation,
    listAssistantId: Uuid,
    activeMainId: Uuid,
    parentAssistantIds: Map<Uuid, Uuid?>,
): Boolean {
    val parentId = conversation.config?.parentConversationId ?: return false
    if (conversation.id == activeMainId) return false
    if (!parentAssistantIds.containsKey(parentId)) return true
    val parentAssistantId = parentAssistantIds[parentId] ?: return false
    return parentAssistantId == listAssistantId
}

/**
 * 在 UI 绘制前过滤掉已挂载的子代理独立行，并清理底下没有任何可见会话的空日期/置顶标题。
 *
 * 返回的 Pair 中 first 为该项在原始分页列表中的下标（供 LazyPagingItems[index] 访问以保留预加载提示），
 * second 为非空列表项。这样被隐藏的条目不会留下 0 高度但占 8dp 间距的空槽位。
 */
internal fun filterVisibleConversationItems(
    items: List<Pair<Int, ConversationListItem>>,
    shouldHide: (Conversation) -> Boolean,
): List<Pair<Int, ConversationListItem>> {
    val kept = items.filterNot { (_, item) ->
        item is ConversationListItem.Item && shouldHide(item.conversation)
    }
    if (kept.isEmpty()) return emptyList()

    val reversed = ArrayList<Pair<Int, ConversationListItem>>(kept.size)
    var hasItemInGroup = false
    for (i in kept.indices.reversed()) {
        val (index, item) = kept[i]
        when (item) {
            is ConversationListItem.Item -> {
                reversed.add(index to item)
                hasItemInGroup = true
            }

            is ConversationListItem.DateHeader, ConversationListItem.PinnedHeader -> {
                if (hasItemInGroup) reversed.add(index to item)
                hasItemInGroup = false
            }
        }
    }
    reversed.reverse()
    return reversed
}
