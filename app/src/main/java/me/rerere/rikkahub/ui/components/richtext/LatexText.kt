package me.rerere.rikkahub.ui.components.richtext

import android.graphics.Rect
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import ru.noties.jlatexmath.JLatexMathDrawable
import ru.noties.jlatexmath.JLatexMathSplitter

private const val TAG = "LatexText"

// ------------------------------------------------------------------ 硬上限

/**
 * 单条块级公式的字符上限。超过就不解析，直接显示源码。
 *
 * jlatexmath 的解析与排版对长度是超线性的，而这里全部发生在 UI 线程：
 * 一条几万字符的「公式」足以把主线程跑满直到 ANR。
 *
 * `$...$` 的识别完全交给 JetBrains markdown 的 `MathParser`，它只要求「`$` 内侧不能有空白」，
 * 没有长度限制、没有换行限制、没有「看起来像 LaTeX」的检查。于是 JSON 里任意两个
 * `$gt` / `$set` / `$schema` 之间的全部文本都会被当成一个行内公式——这才是「几万行字符的公式」
 * 的真正来源：不是有人写了 2 万字符的 LaTeX，而是两个 `$gt` 夹了 2 万字符的 JSON。
 * 长度上限把单次解析的成本锁在毫秒级，是这条防线里唯一必需的一层。
 */
const val MAX_BLOCK_LATEX_LENGTH = 2000

/** 单条行内公式的字符上限。行内公式数量多，单条上限要更紧。 */
const val MAX_INLINE_LATEX_LENGTH = 500

// ------------------------------------------------------------------ 零风险缓存
//
// 只缓存**无状态**的结果：处理后的字符串、以及量出来的尺寸（Rect）。
// 刻意**不缓存 JLatexMathDrawable 实例**：它内部持有一份可变的 AndroidGraphics2D
// （含单个 canvas 字段）和可变 bounds，多处共享同一实例依赖「仅主线程、只读使用」这个
// 对第三方库内部实现的隐含假设，不值得为它冒险。

private object LatexTextCache {
    private const val MAX_ENTRIES = 256
    private const val MAX_TOTAL_CHARS = 200_000
    private const val MAX_SINGLE_CHARS = 4_000

    private val processed = LinkedHashMap<String, String>(64, 0.75f, true)
    private var processedChars = 0

    private data class SizeKey(val latex: String, val fontSize: Float)

    private val sizes = LinkedHashMap<SizeKey, Rect>(64, 0.75f, true)
    private var sizeChars = 0

    @Synchronized
    fun getProcessed(latex: String): String? {
        if (latex.length > MAX_SINGLE_CHARS) return null
        return processed[latex]
    }

    @Synchronized
    fun putProcessed(latex: String, value: String) {
        if (latex.length > MAX_SINGLE_CHARS) return
        processed.remove(latex)?.let { processedChars -= it.length }
        processed[latex] = value
        processedChars += latex.length + value.length
        evict(processed, processedChars) { processedChars = it }
    }

    /** 返回副本：[Rect] 是可变对象，直接把缓存里的实例交出去会被调用方改坏。 */
    @Synchronized
    fun getSize(latex: String, fontSize: Float): Rect? {
        if (latex.length > MAX_SINGLE_CHARS) return null
        return sizes[SizeKey(latex, fontSize)]?.let { Rect(it) }
    }

    @Synchronized
    fun putSize(latex: String, fontSize: Float, rect: Rect) {
        if (latex.length > MAX_SINGLE_CHARS) return
        val key = SizeKey(latex, fontSize)
        sizes.remove(key)?.let { sizeChars -= key.latex.length }
        sizes[key] = Rect(rect)
        sizeChars += key.latex.length
        evict(sizes, sizeChars) { sizeChars = it }
    }

    private inline fun <K, V> evict(
        map: LinkedHashMap<K, V>,
        totalChars: Int,
        setTotal: (Int) -> Unit,
    ) {
        var total = totalChars
        if (map.size <= MAX_ENTRIES && total <= MAX_TOTAL_CHARS) return
        val iter = map.entries.iterator()
        while (iter.hasNext() && (map.size > MAX_ENTRIES || total > MAX_TOTAL_CHARS)) {
            val entry = iter.next()
            total -= when (val k = entry.key) {
                is String -> k.length + (entry.value as String).length
                is SizeKey -> k.latex.length
                else -> 0
            }
            iter.remove()
        }
        setTotal(total)
    }
}

// ------------------------------------------------------------------ 尺寸测量

fun assumeLatexSize(latex: String, fontSize: Float): Rect {
    if (latex.length > MAX_INLINE_LATEX_LENGTH) return Rect(0, 0, 0, 0)
    LatexTextCache.getSize(latex, fontSize)?.let { return it }
    val bounds = runCatching {
        JLatexMathDrawable.builder(latex)
            .textSize(fontSize)
            .padding(0)
            .build()
            .bounds
    }.onFailure {
        Log.w(TAG, "assumeLatexSize failed: ${it.javaClass.simpleName}")
    }.getOrElse { Rect(0, 0, 0, 0) }
    LatexTextCache.putSize(latex, fontSize, bounds)
    return bounds
}

// ------------------------------------------------------------------ 渲染

@Composable
fun LatexText(
    latex: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current
) {
    val style = style.merge(
        fontSize = fontSize,
        color = color
    )
    val density = LocalDensity.current

    // 一次解析定死：没有预算、没有推迟重试，公式不会在源码与渲染之间来回变
    val drawable = remember(latex, fontSize, style) {
        if (latex.length > MAX_BLOCK_LATEX_LENGTH) {
            null
        } else {
            runCatching {
                with(density) {
                    buildLatexDrawable(
                        processedLatex = processLatexCached(latex),
                        fontSize = fontSize.toPx(),
                        color = style.color.toArgb(),
                        background = style.background.toArgb()
                    )
                }
            }.onFailure {
                Log.w(TAG, "LatexText failed: ${it.javaClass.simpleName}")
            }.getOrNull()
        }
    }

    if (drawable != null) {
        with(density) {
            Canvas(
                modifier = modifier
                    .size(
                        width = drawable.bounds.width().toDp(),
                        height = drawable.bounds.height().toDp()
                    )
            ) {
                drawable.draw(drawContext.canvas.nativeCanvas)
            }
        }
    } else {
        Text(
            text = latex,
            style = style,
            modifier = modifier
        )
    }
}

/**
 * 用**已处理好**的 latex 构建 drawable。
 *
 * 内部不再调 [processLatex]：调用方保证已经处理过。旧的 `getLatexDrawable` 会在
 * `LatexText` 已经处理过一次之后又处理一遍，同一条公式白解析一次。
 */
private fun buildLatexDrawable(
    processedLatex: String,
    fontSize: Float,
    color: Int,
    background: Int
): JLatexMathDrawable? = runCatching {
    JLatexMathDrawable.builder(processedLatex)
        .textSize(fontSize)
        .color(color)
        .background(background)
        .padding(0)
        .align(JLatexMathDrawable.ALIGN_LEFT)
        .build()
}.onFailure {
    Log.w(TAG, "buildLatexDrawable failed: ${it.javaClass.simpleName}")
}.getOrNull()

/** 保留原有语义（传原始 latex，内部处理一次），供 UI 之外的调用方使用。 */
fun getLatexDrawable(
    latex: String,
    fontSize: Float,
    color: Int,
    background: Int
): JLatexMathDrawable? {
    if (latex.length > MAX_BLOCK_LATEX_LENGTH) return null
    return buildLatexDrawable(
        processedLatex = processLatexCached(latex),
        fontSize = fontSize,
        color = color,
        background = background,
    )
}

/**
 * 将一条行内公式按顶层运算符水平拆分为多段 Drawable，
 * 以便在文本流中换行，避免单体公式过长被挤出屏幕。
 * 拆分失败时返回空列表，调用方需自行回退。
 */
fun splitLatex(
    latex: String,
    maxWidthPx: Float,
    fontSize: Float,
    color: Int
): List<JLatexMathDrawable> {
    if (latex.length > MAX_INLINE_LATEX_LENGTH) return emptyList()
    return runCatching {
        JLatexMathSplitter.split(processLatexCached(latex), maxWidthPx, fontSize, color)
    }.onFailure {
        Log.w(TAG, "splitLatex failed: ${it.javaClass.simpleName}")
    }.getOrElse { emptyList() }
}

@Composable
fun LatexDrawable(
    drawable: JLatexMathDrawable,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    with(density) {
        Canvas(
            modifier = modifier.size(
                width = drawable.bounds.width().toDp(),
                height = drawable.bounds.height().toDp()
            )
        ) {
            drawable.draw(drawContext.canvas.nativeCanvas)
        }
    }
}

// ------------------------------------------------------------------ 预处理

private val inlineDollarRegex = Regex("""^\$(.*?)\$""", RegexOption.DOT_MATCHES_ALL)
private val displayDollarRegex = Regex("""^\$\$(.*?)\$\$""", RegexOption.DOT_MATCHES_ALL)
private val inlineParenRegex = Regex("""^\\\((.*?)\\\)""", RegexOption.DOT_MATCHES_ALL)
private val displayBracketRegex = Regex("""^\\\[(.*?)\\\]""", RegexOption.DOT_MATCHES_ALL)

// JLatexMath 的 \\ 不认识后面的行距参数，[4pt] 会被当成正文画出来，这里去掉行距只保留换行
private val lineBreakSpacingRegex =
    Regex("""\\\\\s*\[\s*-?(?:\d+\.?\d*|\.\d+)\s*(?:pt|em|ex|mm|cm|in|bp|pc|dd|cc|sp|mu)\s*]""")

/** 带缓存的 [processLatex]：纯字符串进出，无状态，缓存零风险。 */
private fun processLatexCached(latex: String): String {
    LatexTextCache.getProcessed(latex)?.let { return it }
    val result = processLatex(latex)
    LatexTextCache.putProcessed(latex, result)
    return result
}

private fun processLatex(latex: String): String {
    val trimmed = latex.trim()
    // 只有真的含 \\ 时才跑行距正则，省掉一次全串扫描
    val normalized = if (trimmed.contains("\\\\")) {
        trimmed.replace(lineBreakSpacingRegex) { """\\""" }
    } else {
        trimmed
    }
    // 一次 matchEntire 拿分组：旧实现先 matches 再 find，同一条字符串扫了两遍
    displayDollarRegex.matchEntire(normalized)?.let { return it.groupValues[1].trim() }
    inlineDollarRegex.matchEntire(normalized)?.let { return it.groupValues[1].trim() }
    displayBracketRegex.matchEntire(normalized)?.let { return it.groupValues[1].trim() }
    inlineParenRegex.matchEntire(normalized)?.let { return it.groupValues[1].trim() }
    return normalized
}
