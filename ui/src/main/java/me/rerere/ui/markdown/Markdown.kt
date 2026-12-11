package me.rerere.ui.markdown

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull

/**
 * 渲染 Markdown 文本，支持 GFM（表格、任务列表、删除线）、LaTeX 公式和内嵌 HTML。
 *
 * 组件不依赖任何业务逻辑：代码高亮、图片加载、公式排版等通过 [components] 接入，视觉参数通过 [theme] 调整。
 * [content] 可以高频变化（流式输出），解析在后台线程进行，内容没变的块不会重组。
 *
 * @param softBreakAsLineBreak 段落内的单个换行是否渲染为换行
 * @param onLinkClick 链接点击回调，为 null 时交给系统的 UriHandler 打开
 */
@Composable
fun Markdown(
    content: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    theme: MarkdownTheme = MarkdownDefaults.theme(style),
    components: MarkdownComponents = MarkdownDefaults.components,
    softBreakAsLineBreak: Boolean = true,
    onLinkClick: ((url: String) -> Unit)? = null,
) {
    Markdown(
        document = rememberMarkdownDocument(content, softBreakAsLineBreak),
        modifier = modifier,
        style = style,
        theme = theme,
        components = components,
        onLinkClick = onLinkClick,
    )
}

/** 渲染已经解析好的 [document]，适合自己控制解析时机的场景（例如提前在后台调用 [parseMarkdown]） */
@Composable
fun Markdown(
    document: MarkdownDocument,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    theme: MarkdownTheme = MarkdownDefaults.theme(style),
    components: MarkdownComponents = MarkdownDefaults.components,
    onLinkClick: ((url: String) -> Unit)? = null,
) {
    val currentOnLinkClick by rememberUpdatedState(onLinkClick)
    val handlesLinks = onLinkClick != null
    val linkListener = remember(handlesLinks) {
        if (handlesLinks) {
            LinkInteractionListener { link ->
                if (link is LinkAnnotation.Url) currentOnLinkClick?.invoke(link.url)
            }
        } else {
            null
        }
    }
    val context = remember(theme, components, linkListener) {
        MarkdownContext(theme, components, linkListener)
    }
    CompositionLocalProvider(LocalMarkdownContext provides context) {
        ProvideTextStyle(style) {
            MarkdownBlocks(blocks = document.blocks, modifier = modifier)
        }
    }
}

private const val SYNC_INITIAL_PARSE_MAX_CHARS = 12_000
private const val CACHE_SINGLE_MAX_CHARS = 160_000
private const val CACHE_TOTAL_MAX_CHARS = 512_000

private data class MarkdownCacheKey(
    val content: String,
    val softBreakAsLineBreak: Boolean,
)

private object MarkdownDocumentCache {
    private val map = LinkedHashMap<MarkdownCacheKey, MarkdownDocument>(32, 0.75f, true)
    private var totalChars = 0

    @Synchronized
    fun get(content: String, softBreakAsLineBreak: Boolean): MarkdownDocument? {
        if (content.length > CACHE_SINGLE_MAX_CHARS) return null
        return map[MarkdownCacheKey(content, softBreakAsLineBreak)]
    }

    @Synchronized
    fun put(doc: MarkdownDocument, softBreakAsLineBreak: Boolean) {
        val len = doc.source.length
        if (len > CACHE_SINGLE_MAX_CHARS) return
        val key = MarkdownCacheKey(doc.source, softBreakAsLineBreak)
        map.remove(key)?.let { old -> totalChars -= old.source.length }
        map[key] = doc
        totalChars += len
        val iter = map.entries.iterator()
        while (totalChars > CACHE_TOTAL_MAX_CHARS && iter.hasNext()) {
            val evicted = iter.next()
            totalChars -= evicted.value.source.length
            iter.remove()
        }
    }
}

/**
 * 解析 [content] 并在它变化时更新。
 *
 * - 命中 LRU 缓存或中小文本（<= 12K 字符）首次同步解析，保证第一帧直接呈现富文本且切换选择态/上下滚动零重算；
 * - 超长未缓存文本首次先返回轻量纯文本预览，随即在后台线程完成完整解析，避免卡死主线程；
 * - 流式高频更新在后台线程合并（conflate）解析，自动跳过中间过时版本。
 */
@Composable
fun rememberMarkdownDocument(
    content: String,
    softBreakAsLineBreak: Boolean = true,
    useCache: Boolean = true,
): MarkdownDocument {
    val state = remember(softBreakAsLineBreak) {
        val initial = MarkdownDocumentCache.get(content, softBreakAsLineBreak)
            ?: if (content.length <= SYNC_INITIAL_PARSE_MAX_CHARS) {
                parseMarkdown(content, softBreakAsLineBreak).also {
                    if (useCache) MarkdownDocumentCache.put(it, softBreakAsLineBreak)
                }
            } else {
                // 超长未缓存文本首帧不阻塞 UI 线程，source 置空触发下方后台立即完整解析
                val previewSlice = if (content.length > 6_000) content.substring(0, 6_000) + "\n…" else content
                MarkdownDocument(
                    source = "",
                    blocks = listOf(MarkdownBlock.Paragraph(listOf(MarkdownInline.Text(previewSlice)))),
                )
            }
        mutableStateOf(initial)
    }
    val currentContent by rememberUpdatedState(content)
    val currentUseCache by rememberUpdatedState(useCache)
    val streamingParser = remember(softBreakAsLineBreak) { StreamingMarkdownParser() }
    LaunchedEffect(useCache, softBreakAsLineBreak) {
        if (useCache) {
            streamingParser.reset()
            val target = currentContent
            val doc = state.value
            if (doc.source.isNotEmpty() && doc.source == target) {
                if (target.length > STREAM_INCREMENTAL_THRESHOLD) {
                    val settled = kotlinx.coroutines.withContext(Dispatchers.Default) {
                        MarkdownDocumentCache.get(target, softBreakAsLineBreak)
                            ?: runCatching { parseMarkdown(target, softBreakAsLineBreak) }.getOrNull()?.also {
                                MarkdownDocumentCache.put(it, softBreakAsLineBreak)
                            }
                    }
                    if (settled != null && target == currentContent) {
                        state.value = settled
                    }
                } else {
                    MarkdownDocumentCache.put(doc, softBreakAsLineBreak)
                }
            }
        }
    }
    LaunchedEffect(state, softBreakAsLineBreak) {
        snapshotFlow { currentContent }
            .conflate()
            .filter { it != state.value.source }
            .mapNotNull { latest ->
                if (currentUseCache) {
                    streamingParser.reset()
                    MarkdownDocumentCache.get(latest, softBreakAsLineBreak)
                        ?: runCatching { parseMarkdown(latest, softBreakAsLineBreak) }.getOrNull()?.also { parsed ->
                            MarkdownDocumentCache.put(parsed, softBreakAsLineBreak)
                        }
                } else {
                    MarkdownDocumentCache.get(latest, softBreakAsLineBreak)
                        ?: runCatching { streamingParser.parseIncremental(latest, softBreakAsLineBreak) }.getOrNull()
                }
            }
            .flowOn(Dispatchers.Default)
            .collect { state.value = it }
    }
    return state.value
}

@Preview(showBackground = true)
@Composable
private fun MarkdownPreview() {
    MaterialTheme {
        Surface {
            Markdown(
                content = """
                    # Markdown
                    A paragraph with **bold**, *italic*, ~~deleted~~, `code`, a [link](https://example.com)
                    and <span style="color: #e53935">colored <u>HTML</u></span>.

                    1. Ordered item
                       - Nested bullet
                       - [x] Finished task
                       - [ ] Pending task
                    2. Another item

                    > A quote with ${'$'}E = mc^2$ inside.

                    ```kotlin
                    fun main() = println("Hello")
                    ```

                    | Name | Score |
                    |:-----|------:|
                    | Rikka | 100 |

                    <details open>
                    <summary>Details</summary>

                    Hidden *markdown* content.

                    </details>
                """.trimIndent(),
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
