package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.ui.pages.extensions.plugin.uiSpec
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.Forward02
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.PinOff
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Delete01
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.rikkahub.ui.custom.colorOr
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.allChildConversationIds
import me.rerere.rikkahub.data.model.hierarchicalSubAgentLabel
import me.rerere.rikkahub.data.model.resolveLogicalSubAgentId
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.ui.components.DotLoading
import me.rerere.rikkahub.utils.mirrorForRtl
import me.rerere.rikkahub.utils.toLocalString
import org.koin.compose.koinInject
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import java.time.LocalDate
import java.time.ZoneId
import kotlin.uuid.Uuid

/**
 * Represents different types of items in the conversation list
 */
sealed class ConversationListItem {
    data class DateHeader(
        val date: LocalDate,
        val label: String,
        val sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ) : ConversationListItem()
    data object PinnedHeader : ConversationListItem()
    data class Item(
        val conversation: Conversation
    ) : ConversationListItem()
}

@Composable
fun ColumnScope.ConversationList(
    current: Conversation,
    conversations: LazyPagingItems<ConversationListItem>,
    conversationJobs: Collection<Uuid>,
    listState: LazyListState,
    assistantId: Uuid = current.assistantId,
    modifier: Modifier = Modifier,
    onClick: (Conversation) -> Unit = {},
    onDelete: (Conversation) -> Unit = {},
    onRegenerateTitle: (Conversation) -> Unit = {},
    onPin: (Conversation) -> Unit = {},
    onMoveToAssistant: (Conversation) -> Unit = {},
    onMoveToFolder: (Conversation) -> Unit = {},
    // 抽屉里展开了哪些子代理的嵌套子代理（默认全折叠）；与顶栏面板各自独立记忆
    drawerExpandedNestedIds: Set<Uuid> = emptySet(),
    onToggleDrawerNested: (Uuid) -> Unit = {},
) {
    var hasScrolledToCurrent by remember(current.id) { mutableStateOf(false) }
    val chatService: ChatService = koinInject()
    val activeMainId = current.config?.parentConversationId ?: current.id
    LaunchedEffect(activeMainId, current.id) {
        if (activeMainId != current.id) {
            chatService.ensureConversationLoaded(activeMainId)
        }
    }
    val activeMainFlow = remember(activeMainId) { chatService.getConversationFlow(activeMainId) }
    // getConversationFlow 只 getOrCreate、不登记引用：没人 release 就永远不触发空闲回收，
    // 看一次子代理页面就把父对话整棵树永久留在内存里。挂上引用计数，页面走了 5 秒后正常回收。
    DisposableEffect(activeMainId) {
        chatService.addConversationReference(activeMainId)
        onDispose { chatService.removeConversationReference(activeMainId) }
    }
    val activeMainConv by activeMainFlow.collectAsStateWithLifecycle()
    val currentLastToolCount = current.messageNodes.lastOrNull()?.currentMessage?.finishedToolCountCached() ?: 0
    val mainLastToolCount = activeMainConv.messageNodes.lastOrNull()?.currentMessage?.finishedToolCountCached() ?: 0
    val currentChildIds = remember(
        current.id,
        current.config,
        current.messageNodes.size,
        currentLastToolCount,
        activeMainConv.id,
        activeMainConv.config,
        activeMainConv.messageNodes.size,
        mainLastToolCount,
    ) {
        if (current.config?.parentConversationId != null) {
            activeMainConv.allChildConversationIds + current.id
        } else {
            current.allChildConversationIds
        }
    }
    // 当前主对话下的子代理树默认收起：要看再点 ▸ 展开，避免一打开抽屉就铺满一屏子代理
    var childrenExpanded by remember(activeMainId) { mutableStateOf(false) }

    // 父子归属只看数据库（父会话是否还在、父会话属于哪个助手），不看分页当前加载到了哪几页：
    // - 父会话真被删除 -> 放出来当普通会话显示；
    // - 父会话仍存活且同属当前列表助手 -> 只挂在父会话树下；
    // - 父会话属于别的助手（当前是子代理自己助手 B 的列表）-> 保留独立行可直接点开。
    val conversationRepo: ConversationRepository = koinInject()
    val candidateParentIds = conversations.itemSnapshotList.items
        .mapNotNull { (it as? ConversationListItem.Item)?.conversation?.config?.parentConversationId }
        .toSet()
    var parentAssistantIds by remember { mutableStateOf<Map<Uuid, Uuid?>>(emptyMap()) }
    LaunchedEffect(candidateParentIds) {
        if (candidateParentIds.isEmpty()) return@LaunchedEffect
        conversationRepo.observeExistingParentAssistants(candidateParentIds).collect { aliveParents ->
            // 本次请求过的所有 parentId 都有确定结果（查不到即 null = 已删除），合并保留未变旧项避免闪烁
            parentAssistantIds = parentAssistantIds + candidateParentIds.associateWith { aliveParents[it] }
        }
    }

    // 在分组与绘制之前过滤：既不产生 0 高度但占间距的空槽，也不留下底下没有会话的空日期标题
    val snapshot = conversations.itemSnapshotList
    val visibleEntries = filterVisibleConversationItems(
        items = snapshot.items.mapIndexed { index, item -> (snapshot.placeholdersBefore + index) to item },
        shouldHide = { conv ->
            isSubAgentStandaloneHidden(
                conversation = conv,
                listAssistantId = assistantId,
                activeMainId = activeMainId,
                parentAssistantIds = parentAssistantIds,
            )
        },
    )

    // 用户一旦手动拖动列表，立即取消本次自动定位（并取消正在进行中的 scrollToItem）
    var hasUserDragged by remember(current.id) { mutableStateOf(false) }
    LaunchedEffect(listState, current.id) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                hasUserDragged = true
            }
        }
    }

    val currentVisibleIndex = visibleEntries.indexOfFirst {
        (it.second as? ConversationListItem.Item)?.conversation?.id == current.id
    }
    LaunchedEffect(current.id, currentVisibleIndex, hasScrolledToCurrent, hasUserDragged) {
        if (hasScrolledToCurrent || hasUserDragged) return@LaunchedEffect
        if (currentVisibleIndex >= 0) {
            hasScrolledToCurrent = true
            val isVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == currentVisibleIndex }
            if (!isVisible) {
                listState.scrollToItem(currentVisibleIndex)
            }
        }
    }

    // 隐藏条目被移出 LazyColumn 后，若末尾连续隐藏了很多子代理（甚至整页都是隐藏子代理），
    // 仅靠可见项的原始下标可能够不到 Paging 的 prefetchDistance 而停住不加载下一页。
    // 这里在视口变化时额外探一次已加载尾部触发 Append，最后再把访问锚点还原到真实可见首项
    // （HintHandler 对 append/prepend 只接受更靠边的提示，不会被还原调用覆盖）。
    val currentVisibleEntries by rememberUpdatedState(visibleEntries)
    LaunchedEffect(listState, conversations.itemCount, visibleEntries.size) {
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            visible.firstOrNull()?.index to visible.lastOrNull()?.index
        }.distinctUntilChanged().collect { (firstVis, lastVis) ->
            // 只在主线程这一段无挂起的同步代码里读一次最新 size，并用 coerceIn 卡死在 [0, size-1]。
            // 绝不把组合期旧快照算出的下标不经校验直接传给 LazyPagingItems.get（越界会抛异常而非返回 null）。
            val size = conversations.itemSnapshotList.size
            if (size <= 0) return@collect
            val currentEntries = currentVisibleEntries
            if (currentEntries.isEmpty()) {
                if (conversations.loadState.refresh !is LoadState.Loading) {
                    conversations[size - 1]
                    conversations[0]
                }
                return@collect
            }
            val lastOriginal = currentEntries.getOrNull(lastVis ?: 0)?.first
                ?.coerceIn(0, size - 1) ?: (size - 1)
            if (size - 1 > lastOriginal) {
                conversations[size - 1]
            }
            val anchorOriginal = currentEntries.getOrNull(firstVis ?: 0)?.first
                ?.coerceIn(0, size - 1) ?: lastOriginal
            conversations[anchorOriginal]
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (visibleEntries.isEmpty() && conversations.loadState.refresh !is LoadState.Loading) {
            item {
                // 界面自定义的接入点：ui.slot("conversation_empty", ...)；没写时绘制原版（样式可用 ui.style("conversation_empty")）
                me.rerere.rikkahub.ui.custom.UISlot(name = "conversation_empty") {
                val uiStyle = me.rerere.rikkahub.ui.custom.uiComponentStyle("conversation_empty")
                val scheme = MaterialTheme.colorScheme
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = (uiStyle?.marginHorizontalDp ?: 16f).dp,
                            vertical = (uiStyle?.marginVerticalDp ?: 16f).dp,
                        ),
                    shape = me.rerere.rikkahub.ui.custom.uiCornerShape((uiStyle?.cornerDp ?: 8f).dp),
                    color = uiStyle.colorOr({ it.background }, scheme, scheme.surfaceContainerLow),
                    border = uiStyle?.borderWidthDp?.takeIf { it > 0f }?.let {
                        androidx.compose.foundation.BorderStroke(
                            it.dp,
                            uiStyle.colorOr({ s -> s.borderColor }, scheme, scheme.outlineVariant),
                        )
                    },
                ) {
                    Text(
                        text = stringResource(id = R.string.chat_page_no_conversations),
                        style = MaterialTheme.typography.bodyLarge.let { st ->
                            uiStyle?.fontSizeSp?.let { st.copy(fontSize = it.sp) } ?: st
                        },
                        color = uiStyle.colorOr({ it.color }, scheme, scheme.onSurface),
                        modifier = Modifier.padding(
                            horizontal = (uiStyle?.paddingHorizontalDp ?: 16f).dp,
                            vertical = (uiStyle?.paddingVerticalDp ?: 16f).dp,
                        )
                    )
                }
                }
            }
        }

        items(
            count = visibleEntries.size,
            key = { index ->
                when (val item = visibleEntries[index].second) {
                    // key 带上排序方式，避免切换排序后列表锚定到另一种排序下的同日期分组而发生跳动
                    is ConversationListItem.DateHeader -> "date_${item.sortOrder}_${item.date}"
                    is ConversationListItem.PinnedHeader -> "pinned_header"
                    is ConversationListItem.Item -> item.conversation.id.toString()
                }
            }
        ) { index ->
            // 直接使用本帧不可变快照里的条目，不在 LazyColumn 测量期按旧下标回查 Paging，杜绝刷新窗口切换时越界
            val item = visibleEntries[index].second
            when (item) {
                is ConversationListItem.DateHeader -> {
                    DateHeaderItem(
                        label = item.label,
                        modifier = Modifier.animateItem()
                    )
                }

                is ConversationListItem.PinnedHeader -> {
                    PinnedHeader(
                        modifier = Modifier.animateItem()
                    )
                }

                is ConversationListItem.Item -> {
                    // 已在绘制前过滤完需要隐藏的子代理独立行，这里每个条目都是真实可见的一行
                    val isCurrentMain = item.conversation.id == activeMainId
                    val itemChildIds = if (isCurrentMain) {
                        currentChildIds
                    } else {
                        item.conversation.config?.childConversationIds.orEmpty() -
                            item.conversation.config?.deletedChildConversationIds.orEmpty()
                    }
                    var itemChildrenExpanded by remember(item.conversation.id, isCurrentMain) {
                        mutableStateOf(isCurrentMain)
                    }
                    val effectiveExpanded = if (isCurrentMain) childrenExpanded else itemChildrenExpanded
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ConversationItem(
                            conversation = item.conversation,
                            selected = item.conversation.id == current.id,
                            loading = item.conversation.id in conversationJobs,
                            childCount = itemChildIds.size,
                            childrenExpanded = effectiveExpanded,
                            onToggleChildren = {
                                if (isCurrentMain) {
                                    childrenExpanded = !childrenExpanded
                                } else {
                                    itemChildrenExpanded = !itemChildrenExpanded
                                }
                            },
                            onClick = onClick,
                            onDelete = onDelete,
                            onRegenerateTitle = onRegenerateTitle,
                            onPin = onPin,
                            onMoveToAssistant = onMoveToAssistant,
                            onMoveToFolder = onMoveToFolder,
                            modifier = Modifier.animateItem()
                        )
                        if (effectiveExpanded && itemChildIds.isNotEmpty()) {
                            val activeTreeChildIds = remember(itemChildIds, conversationJobs, current.id) {
                                itemChildIds.filter { it in conversationJobs || it == current.id }
                            }
                            val liveTreeChildConvs = buildMap<Uuid, Conversation>(activeTreeChildIds.size) {
                                activeTreeChildIds.forEach { childId ->
                                    androidx.compose.runtime.key(childId) {
                                        val childFlow = remember(childId) { chatService.getConversationFlow(childId) }
                                        val childConv by childFlow.collectAsStateWithLifecycle()
                                        put(childId, childConv)
                                    }
                                }
                            }
                            var childSummaries by remember(item.conversation.id) {
                                mutableStateOf<Map<Uuid, Conversation>>(emptyMap())
                            }
                            LaunchedEffect(itemChildIds, activeTreeChildIds) {
                                childSummaries = chatService.getSubConversationSummaries(itemChildIds)
                            }
                            itemChildIds.forEach { childId ->
                                val childConv = liveTreeChildConvs[childId] ?: childSummaries[childId]
                                if (childConv != null) {
                                    SubConversationTreeBranch(
                                        conversation = childConv,
                                        level = 1,
                                        label = hierarchicalSubAgentLabel(
                                            parentLabel = null,
                                            localLabel = item.conversation.resolveLogicalSubAgentId(childId),
                                        ),
                                        selected = childId == current.id,
                                        loading = childId in conversationJobs,
                                        chatService = chatService,
                                        conversationJobs = conversationJobs,
                                        currentId = current.id,
                                        nestedExpanded = childId in drawerExpandedNestedIds,
                                        onToggleNested = { onToggleDrawerNested(childId) },
                                        onClick = onClick,
                                        onDelete = onDelete,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DateHeaderItem(
    label: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun PinnedHeader(
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = HugeIcons.Pin,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = stringResource(R.string.pinned_chats),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * 抽屉里的一棵子代理子树：第一层是子代理，它下面再挂一层嵌套子代理（嵌套最多到父子孙）。
 * 每行都带从根对话视角拼出来的层级编号（`sub_1` / `sub_1.1`），避免不同父会话下的 `sub_1` 撞名。
 */
@Composable
private fun SubConversationTreeBranch(
    conversation: Conversation,
    level: Int,
    label: String,
    selected: Boolean,
    loading: Boolean,
    chatService: ChatService,
    conversationJobs: Collection<Uuid>,
    currentId: Uuid,
    nestedExpanded: Boolean = false,
    onToggleNested: () -> Unit = {},
    onClick: (Conversation) -> Unit,
    onDelete: (Conversation) -> Unit,
) {
    // 嵌套最多到父子孙三层，所以第二层不会再有后代
    val canHaveNested = level < 2
    // 第二层的 nestedCount 恒为 0、也不会展开，扫它白烧：那是把整棵消息树的工具输出全量正则一遍
    val nestedSubIds = remember(conversation.id, conversation.config, conversation.messageNodes.size, canHaveNested) {
        if (canHaveNested) {
            conversation.allChildConversationIds - conversation.config?.deletedChildConversationIds.orEmpty()
        } else {
            emptySet()
        }
    }
    SubConversationTreeItem(
        conversation = conversation,
        selected = selected,
        loading = loading,
        level = level,
        label = label,
        nestedCount = if (canHaveNested) nestedSubIds.size else 0,
        nestedExpanded = nestedExpanded,
        onToggleNested = onToggleNested,
        onClick = { onClick(conversation) },
        onDelete = { onDelete(conversation) },
    )
    // 折叠时直接不订阅嵌套子代理的实时流、也不拉摘要：抽屉里子代理一多，这是白烧的内存和重组
    if (!canHaveNested || nestedSubIds.isEmpty() || !nestedExpanded) return

    // 仅对运行中 / 当前会话建立实时流订阅，其余走轻量摘要，避免大量空闲副本常驻内存
    val activeIds = remember(nestedSubIds, conversationJobs, currentId) {
        nestedSubIds.filter { it in conversationJobs || it == currentId }
    }
    val liveConvs = buildMap<Uuid, Conversation>(activeIds.size) {
        activeIds.forEach { id ->
            androidx.compose.runtime.key(id) {
                val flow = remember(id) { chatService.getConversationFlow(id) }
                val conv by flow.collectAsStateWithLifecycle()
                put(id, conv)
            }
        }
    }
    var summaries by remember(conversation.id) { mutableStateOf<Map<Uuid, Conversation>>(emptyMap()) }
    LaunchedEffect(nestedSubIds, activeIds) {
        summaries = chatService.getSubConversationSummaries(nestedSubIds)
    }
    nestedSubIds.forEach { nestedSubId ->
        val nestedSubConv = liveConvs[nestedSubId] ?: summaries[nestedSubId]
        if (nestedSubConv != null) {
            SubConversationTreeBranch(
                conversation = nestedSubConv,
                level = level + 1,
                label = hierarchicalSubAgentLabel(
                    parentLabel = label,
                    localLabel = conversation.resolveLogicalSubAgentId(nestedSubId),
                ),
                selected = nestedSubId == currentId,
                loading = nestedSubId in conversationJobs,
                chatService = chatService,
                conversationJobs = conversationJobs,
                currentId = currentId,
                onClick = onClick,
                onDelete = onDelete,
            )
        }
    }
}

@Composable
private fun SubConversationTreeItem(
    conversation: Conversation,
    selected: Boolean = false,
    loading: Boolean,
    level: Int = 1,
    label: String? = null,
    nestedCount: Int = 0,
    nestedExpanded: Boolean = false,
    onToggleNested: () -> Unit = {},
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    var showMenu by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = (20 * level).dp)
                .clip(RoundedCornerShape(50f))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { if (onDelete != null) showMenu = true },
                )
                .background(
                    if (selected) {
                        MaterialTheme.colorScheme.surfaceColorAtElevation(8.dp)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.6f)
                    }
                )
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (level <= 1) "├─ 🤖" else "│  ├─ 🤖",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (!label.isNullOrBlank()) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Text(
                text = conversation.title.trim().takeIf { it.isNotEmpty() && !it.startsWith("Sub-", ignoreCase = true) }
                    ?: "子代理-${conversation.id.toString().take(4)}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (nestedCount > 0) {
                Text(
                    text = "${if (nestedExpanded) "▾" else "▸"} $nestedCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onToggleNested)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            AnimatedVisibility(loading) {
                // 运行中 = 固定绿呼吸，与顶栏面板的状态点保持同一套语义
                DotLoading(
                    size = 5.dp,
                    color = MaterialTheme.extendColors.green6,
                    animationDuration = 1000,
                )
            }
        }
        if (onDelete != null) {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                    leadingIcon = {
                        Icon(
                            imageVector = HugeIcons.Delete01,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = {
                        showMenu = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun ConversationItem(
    conversation: Conversation,
    selected: Boolean,
    loading: Boolean,
    modifier: Modifier = Modifier,
    childCount: Int = 0,
    childrenExpanded: Boolean = true,
    onToggleChildren: () -> Unit = {},
    onDelete: (Conversation) -> Unit = {},
    onRegenerateTitle: (Conversation) -> Unit = {},
    onPin: (Conversation) -> Unit = {},
    onMoveToAssistant: (Conversation) -> Unit = {},
    onMoveToFolder: (Conversation) -> Unit = {},
    onClick: (Conversation) -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focusManager = LocalFocusManager.current
    // 界面自定义 ui.style("conversation_item")；未设置时为 null，各值与原版相同
    val uiStyle = me.rerere.rikkahub.ui.custom.uiComponentStyle("conversation_item")
    val scheme = MaterialTheme.colorScheme
    val itemShape = uiStyle?.cornerDp?.let { me.rerere.rikkahub.ui.custom.uiCornerShape(it.dp) }
        ?: if (me.rerere.rikkahub.ui.custom.hasUICustomShapes()) MaterialTheme.shapes.medium else RoundedCornerShape(50f)
    val backgroundColor = if (selected) {
        scheme.surfaceColorAtElevation(8.dp)
    } else {
        uiStyle.colorOr({ it.background }, scheme, Color.Transparent)
    }
    var showDropdownMenu by remember {
        mutableStateOf(false)
    }
    val newMessageTitle = stringResource(id = R.string.chat_page_new_message)
    val rawDisplayTitle = conversation.title.ifBlank { newMessageTitle }
    val displayTitle = if (conversation.config?.parentConversationId != null && !rawDisplayTitle.startsWith("🤖")) {
        "🤖 $rawDisplayTitle"
    } else {
        rawDisplayTitle
    }
    // 界面自定义的接入点：主题可用 ui.slot("conversation_item", ...) 接管整个条目；没写时绘制下面的原版
    me.rerere.rikkahub.ui.custom.UISlot(
        name = "conversation_item",
        data = mapOf(
            "id" to conversation.id,
            "title" to displayTitle,
            "pinned" to conversation.isPinned,
            "selected" to selected,
            "loading" to loading,
            "updatedAt" to conversation.updateAt.toEpochMilli(),
            "children" to childCount,
            "childrenExpanded" to childrenExpanded,
        ),
        actions = mapOf(
            "open" to { onClick(conversation) },
            "menu" to {
                focusManager.clearFocus(force = true)
                showDropdownMenu = true
            },
            "toggle_children" to onToggleChildren,
        ),
        modifier = modifier,
        whenReplaced = {
            ConversationItemMenu(
                expanded = showDropdownMenu,
                onDismiss = { showDropdownMenu = false },
                conversation = conversation,
                onPin = onPin,
                onRegenerateTitle = onRegenerateTitle,
                onMoveToAssistant = onMoveToAssistant,
                onMoveToFolder = onMoveToFolder,
                onDelete = onDelete,
            )
        },
    ) {
        Box(
            modifier = modifier
                .clip(itemShape)
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = { onClick(conversation) },
                    onLongClick = {
                        // Also clear chat input focus when the drawer is permanently visible.
                        focusManager.clearFocus(force = true)
                        showDropdownMenu = true
                    }
                )
                .background(backgroundColor),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = (uiStyle?.paddingHorizontalDp ?: 12f).dp,
                        vertical = (uiStyle?.paddingVerticalDp ?: 6f).dp,
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = displayTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                    color = uiStyle?.color?.let { me.rerere.rikkahub.ui.custom.resolveUIColor(it, scheme) } ?: Color.Unspecified,
                    fontSize = uiStyle?.fontSizeSp?.sp ?: androidx.compose.ui.unit.TextUnit.Unspecified,
                )

                if (childCount > 0) {
                    ConversationChildrenToggle(
                        childCount = childCount,
                        expanded = childrenExpanded,
                        onToggle = onToggleChildren,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }

                // 置顶图标
                AnimatedVisibility(conversation.isPinned) {
                    Icon(
                        imageVector = HugeIcons.Pin,
                        contentDescription = "Pinned",
                        modifier = Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                AnimatedVisibility(loading) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.extendColors.green6)
                            .size(4.dp)
                            .semantics {
                                contentDescription = "Loading"
                            }
                    )
                }
                ConversationItemMenu(
                    expanded = showDropdownMenu,
                    onDismiss = { showDropdownMenu = false },
                    conversation = conversation,
                    onPin = onPin,
                    onRegenerateTitle = onRegenerateTitle,
                    onMoveToAssistant = onMoveToAssistant,
                    onMoveToFolder = onMoveToFolder,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
private fun ConversationChildrenToggle(
    childCount: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .clickable { onToggle() },
    ) {
        Text(
            text = "${if (expanded) "▾" else "▸"} $childCount",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun ConversationItemMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    conversation: Conversation,
    onPin: (Conversation) -> Unit,
    onRegenerateTitle: (Conversation) -> Unit,
    onMoveToAssistant: (Conversation) -> Unit,
    onMoveToFolder: (Conversation) -> Unit,
    onDelete: (Conversation) -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    if (conversation.isPinned) stringResource(R.string.unpin_chat) else stringResource(R.string.pin_chat)
                )
            },
            onClick = {
                onPin(conversation)
                onDismiss()
            },
            leadingIcon = {
                Icon(
                    if (conversation.isPinned) HugeIcons.PinOff else HugeIcons.Pin,
                    null
                )
            }
        )

        DropdownMenuItem(
            text = {
                Text(stringResource(id = R.string.chat_page_regenerate_title))
            },
            onClick = {
                onRegenerateTitle(conversation)
                onDismiss()
            },
            leadingIcon = {
                Icon(HugeIcons.Refresh01, null)
            }
        )

        DropdownMenuItem(
            text = {
                Text(stringResource(R.string.chat_page_move_to_assistant))
            },
            onClick = {
                onMoveToAssistant(conversation)
                onDismiss()
            },
            leadingIcon = {
                Icon(HugeIcons.Forward02, null, modifier = Modifier.mirrorForRtl())
            }
        )

        DropdownMenuItem(
            text = {
                Text(stringResource(R.string.chat_page_move_to_folder))
            },
            onClick = {
                onMoveToFolder(conversation)
                onDismiss()
            },
            leadingIcon = {
                Icon(HugeIcons.Folder01, null)
            }
        )

        DropdownMenuItem(
            text = {
                Text(stringResource(id = R.string.chat_page_delete))
            },
            onClick = {
                onDelete(conversation)
                onDismiss()
            },
            leadingIcon = {
                Icon(HugeIcons.Delete01, null)
            }
        )

        val pluginHost = org.koin.compose.koinInject<me.rerere.plugin.host.PluginHost>()
        val convMenuMounts = me.rerere.rikkahub.ui.pages.extensions.plugin.rememberPluginUiMounts("conversation.menu")
        val pluginScope = androidx.compose.runtime.rememberCoroutineScope()
        val toaster = me.rerere.rikkahub.ui.context.LocalToaster.current
        convMenuMounts.forEach { (rt, reg) ->
            val spec = reg.uiSpec
            val title = (spec["title"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                ?: (spec["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                ?: rt.manifest.name
            val iconName = (spec["icon"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            val openPath = (spec["path"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            DropdownMenuItem(
                text = { Text(title) },
                leadingIcon = {
                    Icon(
                        imageVector = me.rerere.rikkahub.ui.pages.extensions.plugin.resolvePluginIcon(iconName),
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismiss()
                    val payload = kotlinx.serialization.json.buildJsonObject {
                        put("conversationId", kotlinx.serialization.json.JsonPrimitive(conversation.id.toString()))
                        put("assistantId", kotlinx.serialization.json.JsonPrimitive(conversation.assistantId.toString()))
                        put("title", kotlinx.serialization.json.JsonPrimitive(conversation.title))
                    }
                    if (!openPath.isNullOrBlank()) {
                        me.rerere.rikkahub.data.plugin.PluginUiEvents.emit(
                            me.rerere.rikkahub.data.plugin.PluginUiEvent.OpenPanel(
                                pluginId = rt.id,
                                path = openPath,
                                presentation = (spec["presentation"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "sheet",
                                argsJson = payload.toString(),
                                title = title,
                            )
                        )
                    } else {
                        pluginScope.launch {
                            runCatching {
                                pluginHost.callUiHandler(rt.id, reg.handlerId, payload)
                            }.onFailure { e ->
                                pluginHost.recordError(rt.id, e)
                                toaster.show(e.message ?: e.javaClass.name, type = me.rerere.ui.toast.ToastType.Error)
                            }
                        }
                    }
                },
            )
        }
    }
}

