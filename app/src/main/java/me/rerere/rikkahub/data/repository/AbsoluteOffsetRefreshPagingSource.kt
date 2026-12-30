package me.rerere.rikkahub.data.repository

import androidx.paging.PagingSource
import androidx.paging.PagingState

/**
 * 抽屉分页专用 PagingSource 包装：在关闭占位符（enablePlaceholders = false）时，
 * 用第一页的 SQL 偏移（itemsBefore）把窗口内的局部 anchorPosition 换算成绝对位置，
 * 再按 initialLoadSize 计算刷新起点，避免连续刷新后加载窗口不断退回列表顶部。
 *
 * 不改动底层 Room LimitOffsetPagingSource 的查询与落库逻辑，只修正 getRefreshKey。
 */
internal class AbsoluteOffsetRefreshPagingSource<Value : Any>(
    private val delegate: PagingSource<Int, Value>,
) : PagingSource<Int, Value>() {

    override val jumpingSupported: Boolean
        get() = delegate.jumpingSupported

    override val keyReuseSupported: Boolean
        get() = delegate.keyReuseSupported

    init {
        // PagingSource.invalidate() 是 final，不能重写，用双向回调保证失效与释放同步：
        // 1. 底层 Room 源因表写入失效 -> 同步失效包装层，Pager 才会触发刷新；
        // 2. 包装层被 Pager 替换/丢弃/主动失效 -> 同步失效底层源，释放其失效监听协程。
        // invalidate() 幂等，双向回调不会造成死循环。
        delegate.registerInvalidatedCallback { invalidate() }
        registerInvalidatedCallback { delegate.invalidate() }
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Value> =
        delegate.load(params)

    override fun getRefreshKey(state: PagingState<Int, Value>): Int? {
        val anchorPosition = state.anchorPosition ?: return delegate.getRefreshKey(state)
        if (state.config.enablePlaceholders) {
            // 开启占位符时底层 key 计算已包含占位偏移，直接沿用原逻辑
            return delegate.getRefreshKey(state)
        }

        // 注意取 PagingSource 原始 Page 上的 itemsBefore（Room 返回的是 SQL offset），
        // 不能用分组/过滤后的 UI 下标，也不能用 PagingState.placeholdersBefore（无占位时恒为 0）。
        val itemsBefore = state.pages.firstOrNull()
            ?.itemsBefore
            ?.takeIf { it >= 0 } // COUNT_UNDEFINED（Int.MIN_VALUE）等未定义值回退默认算法
            ?: return delegate.getRefreshKey(state)

        val absoluteAnchor = itemsBefore.toLong() + anchorPosition.toLong()
        return (absoluteAnchor - state.config.initialLoadSize.toLong() / 2L)
            .coerceIn(0L, Int.MAX_VALUE.toLong())
            .toInt()
    }
}
