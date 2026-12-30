package me.rerere.rikkahub.data.repository

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AbsoluteOffsetRefreshPagingSourceTest {

    private class FakeDelegatePagingSource(
        override val jumpingSupported: Boolean = false,
        override val keyReuseSupported: Boolean = false,
    ) : PagingSource<Int, Int>() {
        var lastLoadParams: LoadParams<Int>? = null
        var nextLoadResult: LoadResult<Int, Int> = LoadResult.Page(listOf(1, 2), null, null)

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Int> {
            lastLoadParams = params
            return nextLoadResult
        }

        // 与 Room 2.8.5 getClippedRefreshKey 完全一致：直接拿 anchorPosition 减 initialLoadSize/2
        override fun getRefreshKey(state: PagingState<Int, Int>): Int? =
            state.anchorPosition?.let { maxOf(0, it - state.config.initialLoadSize / 2) }
    }

    private fun pageState(
        windowStart: Int,
        windowEndInclusive: Int,
        localAnchor: Int?,
        enablePlaceholders: Boolean = false,
        itemsBefore: Int = windowStart,
        initialLoadSize: Int = 40,
    ): PagingState<Int, Int> {
        val page = PagingSource.LoadResult.Page(
            data = (windowStart..windowEndInclusive).toList(),
            prevKey = windowStart.takeIf { it > 0 },
            nextKey = windowEndInclusive + 1,
            itemsBefore = itemsBefore,
            itemsAfter = 0,
        )
        return PagingState(
            pages = listOf(page),
            anchorPosition = localAnchor,
            config = PagingConfig(
                pageSize = 20,
                initialLoadSize = initialLoadSize,
                enablePlaceholders = enablePlaceholders,
            ),
            leadingPlaceholderCount = if (enablePlaceholders) itemsBefore else 0,
        )
    }

    /** 复刻 Room queryDatabase 中 Refresh 的 offset 计算：key 即起始 OFFSET，接近表尾时向前夹紧。 */
    private fun roomRefreshRangeStart(refreshKey: Int, totalCount: Int = 200, loadSize: Int = 40): Int {
        val maxOffset = maxOf(0, totalCount - loadSize)
        return if (refreshKey < maxOffset) refreshKey else maxOffset
    }

    @Test
    fun `wrapped source keeps viewing item 80 across repeated refreshes`() {
        val delegate = FakeDelegatePagingSource()
        val source = AbsoluteOffsetRefreshPagingSource(delegate)

        // 从已加载 0..119 开始，浏览数据库索引 80 的会话
        var windowStart = 0
        var windowEnd = 119
        repeat(10) {
            val localAnchor = 80 - windowStart
            val refreshKey = source.getRefreshKey(
                pageState(windowStart, windowEnd, localAnchor = localAnchor)
            )!!
            assertEquals(60, refreshKey)

            // 模拟 Room 用 refreshKey 当 OFFSET 加载 initialLoadSize = 40 条
            val nextStart = roomRefreshRangeStart(refreshKey)
            val nextEnd = nextStart + 39
            windowStart = nextStart
            windowEnd = nextEnd
        }

        // 10 次连续刷新后窗口稳定停在 60..99，索引 80 始终在里面
        assertEquals(60, windowStart)
        assertEquals(99, windowEnd)
    }

    @Test
    fun `wrapped source matches report scenarios across different initial windows`() {
        val source = AbsoluteOffsetRefreshPagingSource(FakeDelegatePagingSource())
        // 报告表格里的其余三个无占位窗口：40..119、20..119，局部锚点分别为 40、60
        val cases = listOf(
            Triple(40, 119, 40),
            Triple(20, 119, 60),
            Triple(60, 99, 20),
        )
        for ((start, end, localAnchor) in cases) {
            val key = source.getRefreshKey(pageState(start, end, localAnchor = localAnchor))
            assertEquals(60, key)
            val rangeStart = roomRefreshRangeStart(key!!)
            assertEquals(60, rangeStart)
            assertTrue(80 in rangeStart..(rangeStart + 39))
        }
    }

    @Test
    fun `unwrapped delegate reproduces drift while wrapper does not`() {
        val delegate = FakeDelegatePagingSource()
        val wrapped = AbsoluteOffsetRefreshPagingSource(delegate)

        // 报告第二次刷新：窗口 60..99、局部锚点 20
        val state = pageState(60, 99, localAnchor = 20)
        assertEquals(0, delegate.getRefreshKey(state))
        assertEquals(0, roomRefreshRangeStart(delegate.getRefreshKey(state)!!))

        assertEquals(60, wrapped.getRefreshKey(state))
        assertEquals(60, roomRefreshRangeStart(wrapped.getRefreshKey(state)!!))
    }

    @Test
    fun `undefined itemsBefore falls back to delegate`() {
        val delegate = FakeDelegatePagingSource()
        val source = AbsoluteOffsetRefreshPagingSource(delegate)
        val state = pageState(
            windowStart = 60,
            windowEndInclusive = 99,
            localAnchor = 20,
            itemsBefore = PagingSource.LoadResult.Page.COUNT_UNDEFINED,
        )
        assertEquals(delegate.getRefreshKey(state), source.getRefreshKey(state))
    }

    @Test
    fun `enablePlaceholders true delegates directly and null anchor delegates`() {
        val delegate = FakeDelegatePagingSource()
        val source = AbsoluteOffsetRefreshPagingSource(delegate)

        val placeholderState = pageState(
            windowStart = 60,
            windowEndInclusive = 99,
            localAnchor = 80,
            enablePlaceholders = true,
        )
        assertEquals(delegate.getRefreshKey(placeholderState), source.getRefreshKey(placeholderState))

        val nullAnchorState = pageState(60, 99, localAnchor = null)
        assertNull(source.getRefreshKey(nullAnchorState))
    }

    @Test
    fun `custom initialLoadSize is respected`() {
        val source = AbsoluteOffsetRefreshPagingSource(FakeDelegatePagingSource())
        val state = pageState(
            windowStart = 100,
            windowEndInclusive = 179,
            localAnchor = 20, // 绝对索引 120
            initialLoadSize = 60,
        )
        assertEquals(90, source.getRefreshKey(state)) // 120 - 30 = 90
    }

    @Test
    fun `load delegates params results and flags`() = runBlocking {
        val delegate = FakeDelegatePagingSource(jumpingSupported = true, keyReuseSupported = true)
        val source = AbsoluteOffsetRefreshPagingSource(delegate)
        assertTrue(source.jumpingSupported)
        assertTrue(source.keyReuseSupported)

        val params = PagingSource.LoadParams.Append(key = 20, loadSize = 20, placeholdersEnabled = false)
        val expected = PagingSource.LoadResult.Page(listOf(20, 21), null, 22)
        delegate.nextLoadResult = expected

        assertEquals(expected, source.load(params))
        assertEquals(params, delegate.lastLoadParams)
    }

    @Test
    fun `invalidation propagates both ways and handles pre invalidated delegate`() {
        val delegate1 = FakeDelegatePagingSource()
        val source1 = AbsoluteOffsetRefreshPagingSource(delegate1)
        assertFalse(source1.invalid)
        delegate1.invalidate()
        assertTrue(source1.invalid)

        val delegate2 = FakeDelegatePagingSource()
        val source2 = AbsoluteOffsetRefreshPagingSource(delegate2)
        source2.invalidate()
        assertTrue(source2.invalid)
        assertTrue(delegate2.invalid)

        val alreadyInvalid = FakeDelegatePagingSource()
        alreadyInvalid.invalidate()
        val source3 = AbsoluteOffsetRefreshPagingSource(alreadyInvalid)
        assertTrue(source3.invalid)
    }
}
