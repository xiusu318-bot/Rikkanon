package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.uuid.Uuid

class ConversationListVisibilityTest {

    private val assistantA = Uuid.parse("11111111-1111-1111-1111-111111111111")
    private val assistantB = Uuid.parse("22222222-2222-2222-2222-222222222222")
    private val parentP = Uuid.parse("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val childX = Uuid.parse("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val otherChild = Uuid.parse("cccccccc-cccc-cccc-cccc-cccccccccccc")

    private fun rootConversation(
        id: Uuid = Uuid.random(),
        ownerAssistant: Uuid = assistantA,
    ) = Conversation(
        id = id,
        assistantId = ownerAssistant,
        messageNodes = emptyList(),
        config = ConversationConfig(),
    )

    private fun childConversation(
        id: Uuid = childX,
        ownerAssistant: Uuid = assistantB,
        parentId: Uuid? = parentP,
    ) = Conversation(
        id = id,
        assistantId = ownerAssistant,
        messageNodes = emptyList(),
        config = ConversationConfig(parentConversationId = parentId),
    )

    @Test
    fun `root conversation is never hidden`() {
        val root = rootConversation(id = parentP, ownerAssistant = assistantA)
        assertFalse(
            isSubAgentStandaloneHidden(
                conversation = root,
                listAssistantId = assistantA,
                activeMainId = parentP,
                parentAssistantIds = mapOf(parentP to assistantA),
            )
        )
    }

    @Test
    fun `child in parent assistant list stays mounted regardless of paging window or cross folder`() {
        val child = childConversation(ownerAssistant = assistantB, parentId = parentP)
        // 模拟分页窗口随便变（map 与分页窗口无关，父会话一直存活且属于列表助手 A）
        repeat(20) {
            assertTrue(
                isSubAgentStandaloneHidden(
                    conversation = child,
                    listAssistantId = assistantA,
                    activeMainId = Uuid.random(),
                    parentAssistantIds = mapOf(parentP to assistantA),
                )
            )
        }
    }

    @Test
    fun `child in its own assistant B list is shown even while parent alive`() {
        val child = childConversation(ownerAssistant = assistantB, parentId = parentP)
        // 在助手 B 自己的列表（listAssistantId = B）里，父会话属于助手 A（!= B）-> 显示独立行
        assertFalse(
            isSubAgentStandaloneHidden(
                conversation = child,
                listAssistantId = assistantB,
                activeMainId = child.id,
                parentAssistantIds = mapOf(parentP to assistantA),
            )
        )
        // 即使在主助手 A 的列表里而父会话还活着，它也只挂在父树下（此分支由上面测试覆盖）；
        // 若在 A 的列表里遇到 parentAssistantId == listAssistantId 则隐藏：
        assertTrue(
            isSubAgentStandaloneHidden(
                conversation = child,
                listAssistantId = assistantA,
                activeMainId = parentP,
                parentAssistantIds = mapOf(parentP to assistantA),
            )
        )
    }

    @Test
    fun `same assistant child is hidden under parent and released when parent deleted`() {
        val child = childConversation(ownerAssistant = assistantA, parentId = parentP)
        assertTrue(
            isSubAgentStandaloneHidden(
                conversation = child,
                listAssistantId = assistantA,
                activeMainId = Uuid.random(),
                parentAssistantIds = mapOf(parentP to assistantA),
            )
        )
        // 父会话在数据库里被真删除（key 存在，值为 null）-> 释放为普通会话
        assertFalse(
            isSubAgentStandaloneHidden(
                conversation = child,
                listAssistantId = assistantA,
                activeMainId = Uuid.random(),
                parentAssistantIds = mapOf(parentP to null),
            )
        )
    }

    @Test
    fun `unresolved parent status hides initially then transitions at most once to final state`() {
        val child = childConversation(ownerAssistant = assistantA, parentId = parentP)
        // 状态未返回：先隐藏，避免首帧先冒出独立行
        assertTrue(
            isSubAgentStandaloneHidden(child, assistantA, Uuid.random(), emptyMap())
        )
        // 若查到父已删除：只切换一次变成显示，之后任何刷新保持显示
        val resolvedMissing = mapOf(parentP to null)
        val states = List(10) {
            isSubAgentStandaloneHidden(child, assistantA, Uuid.random(), resolvedMissing)
        }
        assertTrue(states.none { it })

        // 若查到父仍存活：从「先隐藏」到「确认隐藏」完全无切换
        val resolvedAlive = mapOf(parentP to assistantA)
        assertTrue(isSubAgentStandaloneHidden(child, assistantA, Uuid.random(), resolvedAlive))
    }

    @Test
    fun `active main conversation itself is never hidden`() {
        val child = childConversation(id = parentP, ownerAssistant = assistantA, parentId = Uuid.random())
        assertFalse(
            isSubAgentStandaloneHidden(
                conversation = child,
                listAssistantId = assistantA,
                activeMainId = parentP,
                parentAssistantIds = mapOf(parentP to assistantA),
            )
        )
    }

    private fun item(conv: Conversation) = ConversationListItem.Item(conv)

    private fun header(day: Int) = ConversationListItem.DateHeader(
        date = LocalDate.of(2026, 1, day),
        label = "2026-01-$day",
        sortOrder = ConversationSortOrder.UPDATE_TIME,
    )

    @Test
    fun `filter removes hidden items completely and drops empty headers while keeping original indices`() {
        val root1 = rootConversation(id = parentP)
        val hiddenChild1 = childConversation(id = childX)
        val hiddenChild2 = childConversation(id = otherChild)
        val root2 = rootConversation(id = Uuid.random())

        val input = listOf(
            0 to header(5),                 // 这一组全是隐藏子代理，应连同日期头一起去掉
            1 to item(hiddenChild1),
            2 to item(hiddenChild2),
            3 to header(4),                 // 有可见会话的日期头保留
            4 to item(root1),
            5 to item(hiddenChild1),        // 夹在中间的隐藏子代理不产生空槽
            6 to item(root2),
            7 to ConversationListItem.PinnedHeader, // 后面没有可见会话的空 PinnedHeader 去掉
        )

        val result = filterVisibleConversationItems(input) { conv ->
            conv.config?.parentConversationId != null
        }

        assertEquals(listOf(3, 4, 6), result.map { it.first })
        assertEquals(
            listOf(header(4), item(root1), item(root2)),
            result.map { it.second },
        )
    }

    @Test
    fun `filter keeps pinned header when pinned items are visible`() {
        val pinned = rootConversation(id = parentP)
        val normal = rootConversation(id = Uuid.random())
        val input = listOf(
            0 to ConversationListItem.PinnedHeader,
            1 to item(pinned),
            2 to header(1),
            3 to item(normal),
        )
        val result = filterVisibleConversationItems(input) { false }
        assertEquals(input, result)
    }
}
