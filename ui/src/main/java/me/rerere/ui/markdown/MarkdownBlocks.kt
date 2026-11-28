package me.rerere.ui.markdown

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.takeOrElse
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.ui.table.DataTable
import kotlin.math.max

private const val COALESCE_BLOCKS_THRESHOLD = 48
private const val COALESCE_LIST_ITEMS_THRESHOLD = 32
private const val COALESCE_CHUNK_TARGET_CHARS = 3_600
private const val INITIAL_RENDER_UNITS_LIMIT = 80
private const val RENDER_UNITS_STEP = 120
private const val INITIAL_TABLE_ROWS_LIMIT = 80
private const val TABLE_ROWS_STEP = 120

private sealed interface RenderBlockUnit {
    data class Single(val block: MarkdownBlock, val first: Boolean) : RenderBlockUnit
    data class Coalesced(val items: List<MarkdownBlock>, val first: Boolean) : RenderBlockUnit
}

@Composable
internal fun MarkdownBlocks(
    blocks: List<MarkdownBlock>,
    modifier: Modifier = Modifier,
    spacing: Dp = LocalMarkdownContext.current.theme.blockSpacing,
) {
    val context = LocalMarkdownContext.current
    val htmlBoxStyle = context.theme.htmlBoxStyle
    val shown = if (htmlBoxStyle) blocks else remember(blocks) { blocks.flattenBoxOnlyContainers() }
    if (shown.size <= COALESCE_BLOCKS_THRESHOLD) {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            shown.fastForEachIndexed { index, block ->
                MarkdownBlockNode(block = block, first = index == 0)
            }
        }
    } else {
        val hasCustomInlineLink = context.components.inlineLink != null
        val units = remember(shown, hasCustomInlineLink) {
            buildCoalescedUnits(shown, hasCustomInlineLink)
        }
        var maxUnits by remember(units.size > INITIAL_RENDER_UNITS_LIMIT) {
            mutableStateOf(INITIAL_RENDER_UNITS_LIMIT)
        }
        val displayedCount = units.size.coerceAtMost(maxUnits)
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            for (i in 0 until displayedCount) {
                when (val unit = units[i]) {
                    is RenderBlockUnit.Single -> MarkdownBlockNode(block = unit.block, first = unit.first)
                    is RenderBlockUnit.Coalesced -> CoalescedBlocksText(
                        blocks = unit.items,
                        spacing = spacing,
                    )
                }
            }
            if (displayedCount < units.size) {
                val remaining = units.size - displayedCount
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f))
                        .clickable { maxUnits += RENDER_UNITS_STEP }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "展开更多内容（剩余 $remaining 段）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (remaining > RENDER_UNITS_STEP) {
                        Text(
                            text = "全部展开",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .clickable { maxUnits = Int.MAX_VALUE }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun buildCoalescedUnits(
    blocks: List<MarkdownBlock>,
    hasCustomInlineLink: Boolean,
): List<RenderBlockUnit> {
    val units = ArrayList<RenderBlockUnit>(blocks.size / 4 + 4)
    val run = ArrayList<MarkdownBlock>()
    var runChars = 0
    var runFirst = false

    fun flushRun() {
        if (run.isEmpty()) return
        if (run.size == 1) {
            units += RenderBlockUnit.Single(run[0], runFirst)
        } else {
            units += RenderBlockUnit.Coalesced(run.toList(), runFirst)
        }
        run.clear()
        runChars = 0
    }

    blocks.fastForEachIndexed { index, block ->
        val charEst = block.coalesceableCharCount(hasCustomInlineLink)
        if (charEst >= 0) {
            if (run.isNotEmpty() && runChars + charEst > COALESCE_CHUNK_TARGET_CHARS) {
                flushRun()
            }
            if (run.isEmpty()) {
                runFirst = index == 0
            }
            run += block
            runChars += charEst.coerceAtLeast(1)
        } else {
            flushRun()
            units += RenderBlockUnit.Single(block, index == 0)
        }
    }
    flushRun()
    return units
}

/**
 * 若该块可无损并入合并文本块（不含内嵌图片、公式及自定义链接角标组件），返回估算字符数；否则返回 -1。
 */
private fun MarkdownBlock.coalesceableCharCount(hasCustomInlineLink: Boolean): Int = when (this) {
    is MarkdownBlock.Paragraph -> content.coalesceableInlineChars(hasCustomInlineLink)
    is MarkdownBlock.Heading -> content.coalesceableInlineChars(hasCustomInlineLink)
    else -> -1
}

private fun List<MarkdownInline>.coalesceableInlineChars(hasCustomInlineLink: Boolean): Int {
    var total = 0
    for (node in this) {
        val c = node.coalesceableNodeChars(hasCustomInlineLink)
        if (c < 0) return -1
        total += c
    }
    return total
}

private fun MarkdownInline.coalesceableNodeChars(hasCustomInlineLink: Boolean): Int = when (this) {
    is MarkdownInline.Text -> text.length
    is MarkdownInline.Code -> code.length
    is MarkdownInline.Styled -> children.coalesceableInlineChars(hasCustomInlineLink)
    is MarkdownInline.Link -> {
        // 可能被 inlineLink 转为角标组件的链接（如 [citation,...]）单独走原节点渲染
        if (hasCustomInlineLink && children.plainText().startsWith("citation,")) -1
        else children.coalesceableInlineChars(hasCustomInlineLink)
    }
    is MarkdownInline.Image, is MarkdownInline.Math -> -1
}

@Composable
private fun CoalescedBlocksText(
    blocks: List<MarkdownBlock>,
    spacing: Dp,
) {
    val context = LocalMarkdownContext.current
    val baseStyle = LocalTextStyle.current
    val density = LocalDensity.current
    val contentColor = baseStyle.color.takeOrElse { LocalContentColor.current }
    val mergedText = remember(blocks, context, baseStyle, density, contentColor, spacing) {
        val gapSp = with(density) { spacing.toSp() }
        val indentStyle = if (context.theme.firstLineIndentSp > 0f) {
            TextIndent(
                firstLine = TextUnit(
                    context.theme.firstLineIndentSp,
                    androidx.compose.ui.unit.TextUnitType.Sp,
                )
            )
        } else null

        buildAnnotatedString {
            blocks.fastForEachIndexed { idx, block ->
                if (idx > 0) {
                    append('\n')
                    if (gapSp.value > 1f) {
                        withStyle(ParagraphStyle(lineHeight = gapSp)) {
                            withStyle(SpanStyle(fontSize = 1.dp.let { with(density) { it.toSp() } })) {
                                append(' ')
                                append('\n')
                            }
                        }
                    }
                }
                when (block) {
                    is MarkdownBlock.Paragraph -> {
                        val resolvedBlockStyle = block.style?.resolveFontSize(baseStyle.fontSize)
                        val effectiveStyle = if (resolvedBlockStyle != null) baseStyle.merge(resolvedBlockStyle) else baseStyle
                        val pStyle = ParagraphStyle(
                            textAlign = effectiveStyle.textAlign,
                            lineHeight = effectiveStyle.lineHeight,
                            textIndent = indentStyle,
                        )
                        withStyle(pStyle) {
                            val span = resolvedBlockStyle?.toSpanStyle()
                            val built = buildRenderedInlineText(block.content, context, effectiveStyle, density, contentColor)
                            if (span != null) {
                                withStyle(span) { append(built.text) }
                            } else {
                                append(built.text)
                            }
                        }
                    }
                    is MarkdownBlock.Heading -> {
                        val hThemeStyle = context.theme.headings.getOrNull(block.level - 1) ?: TextStyle.Default
                        val hBaseFontSize = hThemeStyle.fontSize.takeOrElse { baseStyle.fontSize }
                        val hMerged = hThemeStyle.merge(block.style?.resolveFontSize(hBaseFontSize))
                        val effectiveStyle = baseStyle.merge(hMerged)
                        val pStyle = ParagraphStyle(
                            textAlign = effectiveStyle.textAlign,
                            lineHeight = effectiveStyle.lineHeight,
                        )
                        withStyle(pStyle) {
                            val built = buildRenderedInlineText(block.content, context, effectiveStyle, density, contentColor)
                            withStyle(hMerged.toSpanStyle()) {
                                append(built.text)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
    val needsFullWidth = blocks.any { b ->
        val align = when (b) {
            is MarkdownBlock.Paragraph -> b.style?.textAlign ?: baseStyle.textAlign
            is MarkdownBlock.Heading -> b.style?.textAlign ?: baseStyle.textAlign
            else -> baseStyle.textAlign
        }
        align.needsFullWidth()
    }
    Text(
        text = mergedText,
        style = baseStyle,
        modifier = if (needsFullWidth) Modifier.fillMaxWidth() else Modifier,
    )
}

// 节点都是不可变的 data class，block 与上次相等时这个函数整个被跳过，流式输出时只有变化的块会重组
@Composable
private fun MarkdownBlockNode(block: MarkdownBlock, first: Boolean) {
    val context = LocalMarkdownContext.current
    val paragraphIndentStyle = if (context.theme.firstLineIndentSp > 0f) {
        TextStyle(
            textIndent = androidx.compose.ui.text.style.TextIndent(
                firstLine = androidx.compose.ui.unit.TextUnit(
                    context.theme.firstLineIndentSp,
                    androidx.compose.ui.unit.TextUnitType.Sp,
                )
            )
        )
    } else null
    when (block) {
        is MarkdownBlock.Paragraph -> WithTextStyle(
            paragraphIndentStyle?.merge(block.style) ?: block.style
        ) { InlineContent(block.content) }
        is MarkdownBlock.Heading -> HeadingBlock(block, first)
        is MarkdownBlock.CodeBlock -> context.components.codeBlock(block)
        is MarkdownBlock.Quote -> QuoteBlock(block)
        is MarkdownBlock.ListBlock -> ListBlock(block)
        is MarkdownBlock.Table -> context.components.table(block)
        is MarkdownBlock.Divider -> HorizontalDivider(color = context.theme.dividerColor)
        is MarkdownBlock.Details -> DetailsBlock(block)
        is MarkdownBlock.Container -> ContainerBlock(block)
    }
}

/** 未开启盒样式时，只因盒样式才成为容器的块按原版展开为子块。 */
private fun List<MarkdownBlock>.flattenBoxOnlyContainers(): List<MarkdownBlock> {
    if (none { it is MarkdownBlock.Container && !it.hasTextStyle }) return this
    return flatMap { if (it is MarkdownBlock.Container && !it.hasTextStyle) it.children.flattenBoxOnlyContainers() else listOf(it) }
}

@Composable
private fun ContainerBlock(block: MarkdownBlock.Container) {
    val box = block.boxStyle?.takeIf { LocalMarkdownContext.current.theme.htmlBoxStyle }
    // 盒子模式下背景由整块盒子绘制，不再作为逐字底色
    WithTextStyle(if (box == null) block.style else block.style.copy(background = androidx.compose.ui.graphics.Color.Unspecified)) {
        if (box == null) {
            MarkdownBlocks(block.children)
        } else {
            val shape = RoundedCornerShape(box.cornerRadiusDp.dp)
            var mod: Modifier = Modifier
            if (box.cornerRadiusDp > 0f) {
                mod = mod.clip(shape)
            }
            if (box.backgroundColor != androidx.compose.ui.graphics.Color.Unspecified) {
                mod = mod.background(box.backgroundColor, shape)
            }
            if (box.borderWidthDp > 0f && box.borderColor != androidx.compose.ui.graphics.Color.Unspecified) {
                mod = mod.border(box.borderWidthDp.dp, box.borderColor, shape)
            }
            if (box.paddingHorizontalDp > 0f || box.paddingVerticalDp > 0f) {
                mod = mod.padding(horizontal = box.paddingHorizontalDp.dp, vertical = box.paddingVerticalDp.dp)
            }
            Box(modifier = mod) {
                MarkdownBlocks(block.children)
            }
        }
    }
}

@Composable
private fun WithTextStyle(style: TextStyle?, content: @Composable () -> Unit) {
    if (style != null) {
        ProvideTextStyle(style.resolveFontSize(LocalTextStyle.current.fontSize), content)
    } else {
        content()
    }
}

// HTML 样式里的相对字号解析成了 em，但段落级的样式没有父级可以参照，这里按当前字号换算成具体的值
private fun TextStyle.resolveFontSize(base: TextUnit): TextStyle = when {
    !fontSize.isEm -> this
    base.isSp -> copy(fontSize = base * fontSize.value)
    else -> copy(fontSize = TextUnit.Unspecified)
}

/**
 * 渲染一段行内内容。纯文本是一个 Text；夹着图片或块级公式时，按片段放进 FlowRow 里流式排布。
 */
@Composable
private fun InlineContent(
    content: List<MarkdownInline>,
    modifier: Modifier = Modifier,
    fillWidthToAlign: Boolean = true,
) {
    val components = LocalMarkdownContext.current.components
    val segments = remember(content) { content.toSegments() }
    val textAlign = LocalTextStyle.current.textAlign
    // 默认按内容宽度布局，放进聊天气泡时不会把气泡撑满；只有非起始对齐才需要占满整行
    val alignedModifier = if (fillWidthToAlign && textAlign.needsFullWidth()) modifier.fillMaxWidth() else modifier

    when (val single = segments.singleOrNull()) {
        is InlineSegment.Text -> InlineText(single.content, alignedModifier)
        is InlineSegment.Math -> Box(modifier) { components.mathBlock(single.formula) }
        else -> FlowRow(
            modifier = alignedModifier,
            horizontalArrangement = Arrangement.spacedBy(4.dp, textAlign.toHorizontalAlignment()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            segments.fastForEach { segment ->
                when (segment) {
                    is InlineSegment.Text -> InlineText(segment.content)
                    is InlineSegment.Image -> components.image(segment.image, segment.link)
                    is InlineSegment.Math -> Box(Modifier.fillMaxWidth()) { components.mathBlock(segment.formula) }
                }
            }
        }
    }
}

private fun TextAlign.needsFullWidth() =
    this == TextAlign.Center || this == TextAlign.End || this == TextAlign.Right || this == TextAlign.Justify

private fun TextAlign.toHorizontalAlignment() = when (this) {
    TextAlign.Center -> Alignment.CenterHorizontally
    TextAlign.End, TextAlign.Right -> Alignment.End
    else -> Alignment.Start
}

@Composable
private fun HeadingBlock(block: MarkdownBlock.Heading, first: Boolean) {
    val theme = LocalMarkdownContext.current.theme
    val style = theme.headings.getOrNull(block.level - 1) ?: TextStyle.Default
    val baseFontSize = style.fontSize.takeOrElse { LocalTextStyle.current.fontSize }
    ProvideTextStyle(style.merge(block.style?.resolveFontSize(baseFontSize))) {
        InlineContent(
            content = block.content,
            // 标题和上文之间多留一点距离，让它更靠近自己引出的内容
            modifier = Modifier
                .padding(top = if (first) 0.dp else theme.blockSpacing / 2)
                .semantics { heading() },
        )
    }
}

@Composable
private fun QuoteBlock(block: MarkdownBlock.Quote) {
    val theme = LocalMarkdownContext.current.theme
    val barColor = theme.quoteColor
    val bgColor = theme.quoteBackgroundColor
    val textColor = LocalTextStyle.current.color.takeOrElse { LocalContentColor.current }
    ProvideTextStyle(TextStyle(color = textColor.copy(alpha = textColor.alpha * 0.75f))) {
        MarkdownBlocks(
            blocks = block.children,
            modifier = Modifier
                .then(
                    if (bgColor != androidx.compose.ui.graphics.Color.Unspecified) {
                        Modifier
                            .clip(RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp))
                            .background(bgColor)
                            .padding(vertical = 6.dp, horizontal = 8.dp)
                    } else Modifier
                )
                .drawBehind {
                    val barWidth = 3.dp.toPx()
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - barWidth else 0f, 0f),
                        size = Size(barWidth, size.height),
                        cornerRadius = CornerRadius(barWidth / 2),
                    )
                }
                .padding(start = 12.dp),
        )
    }
}

private val LocalListDepth = compositionLocalOf { 0 }
private val BULLETS = listOf("•", "◦", "▪")

private sealed interface ListRenderUnit {
    data class Single(val index: Int, val item: ListItem) : ListRenderUnit
    data class Coalesced(val startIndex: Int, val items: List<ListItem>) : ListRenderUnit
}

@Composable
private fun ListBlock(block: MarkdownBlock.ListBlock) {
    val context = LocalMarkdownContext.current
    val theme = context.theme
    val depth = LocalListDepth.current
    val spacing = if (block.tight) theme.blockSpacing / 3 else theme.blockSpacing
    CompositionLocalProvider(LocalListDepth provides depth + 1) {
        if (block.items.size <= COALESCE_LIST_ITEMS_THRESHOLD) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                block.items.fastForEachIndexed { index, item ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        when {
                            item.checked != null -> TaskCheckbox(item.checked)
                            block.ordered -> Text(text = "${block.start + index}.", color = theme.markerColor)
                            else -> Text(text = BULLETS[depth % BULLETS.size], color = theme.markerColor)
                        }
                        MarkdownBlocks(
                            blocks = item.children,
                            modifier = Modifier.weight(1f, fill = false),
                            spacing = spacing,
                        )
                    }
                }
            }
        } else {
            val hasCustomInlineLink = context.components.inlineLink != null
            val units = remember(block.items, hasCustomInlineLink) {
                buildCoalescedListUnits(block.items, hasCustomInlineLink)
            }
            var maxUnits by remember(units.size > INITIAL_RENDER_UNITS_LIMIT) {
                mutableStateOf(INITIAL_RENDER_UNITS_LIMIT)
            }
            val displayedCount = units.size.coerceAtMost(maxUnits)
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                for (uIdx in 0 until displayedCount) {
                    when (val unit = units[uIdx]) {
                        is ListRenderUnit.Single -> {
                            val item = unit.item
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                when {
                                    item.checked != null -> TaskCheckbox(item.checked)
                                    block.ordered -> Text(text = "${block.start + unit.index}.", color = theme.markerColor)
                                    else -> Text(text = BULLETS[depth % BULLETS.size], color = theme.markerColor)
                                }
                                MarkdownBlocks(
                                    blocks = item.children,
                                    modifier = Modifier.weight(1f, fill = false),
                                    spacing = spacing,
                                )
                            }
                        }
                        is ListRenderUnit.Coalesced -> {
                            CoalescedListItemsText(
                                ordered = block.ordered,
                                listStart = block.start,
                                startIndex = unit.startIndex,
                                items = unit.items,
                                bullet = BULLETS[depth % BULLETS.size],
                                spacing = spacing,
                                tight = block.tight,
                            )
                        }
                    }
                }
                if (displayedCount < units.size) {
                    val remaining = units.size - displayedCount
                    Text(
                        text = "展开更多列表项（剩余 $remaining 组）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.small)
                            .clickable { maxUnits += RENDER_UNITS_STEP }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

private fun buildCoalescedListUnits(
    items: List<ListItem>,
    hasCustomInlineLink: Boolean,
): List<ListRenderUnit> {
    val units = ArrayList<ListRenderUnit>(items.size / 8 + 4)
    val run = ArrayList<ListItem>()
    var runStartIndex = 0
    var runChars = 0

    fun flush() {
        if (run.isEmpty()) return
        if (run.size == 1) {
            units += ListRenderUnit.Single(runStartIndex, run[0])
        } else {
            units += ListRenderUnit.Coalesced(runStartIndex, run.toList())
        }
        run.clear()
        runChars = 0
    }

    items.fastForEachIndexed { index, item ->
        val singlePara = if (item.checked == null && item.children.size == 1) {
            item.children[0] as? MarkdownBlock.Paragraph
        } else null
        val charEst = if (singlePara != null && singlePara.style == null) {
            singlePara.content.coalesceableInlineChars(hasCustomInlineLink)
        } else -1

        if (charEst >= 0) {
            if (run.isNotEmpty() && runChars + charEst > COALESCE_CHUNK_TARGET_CHARS) {
                flush()
            }
            if (run.isEmpty()) runStartIndex = index
            run += item
            runChars += charEst + 4
        } else {
            flush()
            units += ListRenderUnit.Single(index, item)
        }
    }
    flush()
    return units
}

@Composable
private fun CoalescedListItemsText(
    ordered: Boolean,
    listStart: Int,
    startIndex: Int,
    items: List<ListItem>,
    bullet: String,
    spacing: Dp,
    tight: Boolean,
) {
    val context = LocalMarkdownContext.current
    val baseStyle = LocalTextStyle.current
    val density = LocalDensity.current
    val contentColor = baseStyle.color.takeOrElse { LocalContentColor.current }
    val markerStyle = SpanStyle(color = context.theme.markerColor)
    val merged = remember(ordered, listStart, startIndex, items, bullet, spacing, tight, context, baseStyle, density, contentColor) {
        val hangIndent = ParagraphStyle(
            lineHeight = baseStyle.lineHeight,
            textIndent = TextIndent(
                firstLine = TextUnit(0f, androidx.compose.ui.unit.TextUnitType.Sp),
                restLine = with(density) { 16.dp.toSp() },
            ),
        )
        val gapSp = with(density) { spacing.toSp() }
        buildAnnotatedString {
            items.fastForEachIndexed { offset, item ->
                if (offset > 0) {
                    append('\n')
                    if (!tight && gapSp.value > 1f) {
                        withStyle(ParagraphStyle(lineHeight = gapSp)) {
                            withStyle(SpanStyle(fontSize = with(density) { 1.dp.toSp() })) {
                                append(' ')
                                append('\n')
                            }
                        }
                    }
                }
                withStyle(hangIndent) {
                    withStyle(markerStyle) {
                        if (ordered) {
                            append("${listStart + startIndex + offset}. ")
                        } else {
                            append("$bullet ")
                        }
                    }
                    val para = item.children[0] as MarkdownBlock.Paragraph
                    val built = buildRenderedInlineText(para.content, context, baseStyle, density, contentColor)
                    append(built.text)
                }
            }
        }
    }
    Text(text = merged, style = baseStyle)
}

@Composable
private fun TaskCheckbox(checked: Boolean) {
    val color = LocalMarkdownContext.current.theme.markerColor
    val style = LocalTextStyle.current
    val (boxSize, lineHeight) = with(LocalDensity.current) {
        val fontSize = if (style.fontSize.isSpecified) style.fontSize.toDp() else 16.dp
        fontSize to if (style.lineHeight.isSpecified && style.lineHeight.isSp) style.lineHeight.toDp() else fontSize * 1.4f
    }
    // 外层占一行文字的高度，让复选框和第一行文字垂直居中对齐
    Box(
        modifier = Modifier.height(lineHeight),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(boxSize)
                .clip(RoundedCornerShape(4.dp))
                .background(color.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = HugeIcons.Tick01,
                    contentDescription = null,
                    modifier = Modifier.size(boxSize * 0.8f),
                    tint = color,
                )
            }
        }
    }
}

@Composable
internal fun MarkdownTable(
    block: MarkdownBlock.Table,
    modifier: Modifier,
    outerBorder: BorderStroke?,
    shape: Shape,
) {
    var maxRows by remember(block.rows.size > INITIAL_TABLE_ROWS_LIMIT) {
        mutableStateOf(INITIAL_TABLE_ROWS_LIMIT)
    }
    val shownRows = remember(block.rows, maxRows) {
        if (block.rows.size <= maxRows) block.rows else block.rows.take(maxRows)
    }
    val columnCount = max(block.header.size, shownRows.maxOfOrNull { it.size } ?: 0)
    val headers: List<@Composable () -> Unit> = block.header.mapIndexed { index, cell ->
        @Composable {
            TableCellContent(cell, block.alignments.getOrNull(index), FontWeight.SemiBold)
        }
    }
    val rows: List<List<@Composable () -> Unit>> = shownRows.map { row ->
        row.mapIndexed { index, cell ->
            @Composable {
                TableCellContent(cell, block.alignments.getOrNull(index), null)
            }
        }
    }
    Column(modifier = modifier) {
        DataTable(
            headers = headers,
            rows = rows,
            columnMinWidths = List(columnCount) { 80.dp },
            columnMaxWidths = List(columnCount) { 200.dp },
            columnAlignments = List(columnCount) { index ->
                block.alignments.getOrNull(index)?.toCellAlignment() ?: Alignment.CenterStart
            },
            bodyCellAlignment = { row, column ->
                shownRows.getOrNull(row)?.getOrNull(column)?.style?.textAlign?.toCellAlignment()
            },
            outerBorder = outerBorder,
            shape = shape,
        )
        if (shownRows.size < block.rows.size) {
            val remaining = block.rows.size - shownRows.size
            Text(
                text = "展开更多表格行（已显示 ${shownRows.size} / 共 ${block.rows.size} 行，剩余 $remaining 行）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { maxRows += TABLE_ROWS_STEP }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

private fun TextAlign.toCellAlignment(): Alignment? = when (this) {
    TextAlign.Unspecified -> null
    TextAlign.Center -> Alignment.Center
    TextAlign.End, TextAlign.Right -> Alignment.CenterEnd
    else -> Alignment.CenterStart
}

@Composable
private fun TableCellContent(cell: TableCell, columnAlign: TextAlign?, fontWeight: FontWeight?) {
    val columnStyle = TextStyle(fontWeight = fontWeight, textAlign = columnAlign ?: TextAlign.Unspecified)
    // 单元格自己的样式优先于列的对齐方式和表头的字重
    ProvideTextStyle(columnStyle.merge(cell.style?.resolveFontSize(LocalTextStyle.current.fontSize))) {
        // 列宽由内容决定，单元格在列内的对齐交给表格，这里不能为了对齐把宽度撑满
        InlineContent(cell.content, fillWidthToAlign = false)
    }
}

@Composable
private fun DetailsBlock(block: MarkdownBlock.Details) {
    val theme = LocalMarkdownContext.current.theme
    // 流式输出时标签是一点点出现的，open 属性后到的话要跟着更新
    var expanded by rememberSaveable(block.open) { mutableStateOf(block.open) }
    val rotation by animateFloatAsState(if (expanded) 90f else 0f)
    Column {
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = HugeIcons.ArrowRight01,
                contentDescription = null,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(rotation),
            )
            ProvideTextStyle(TextStyle(fontWeight = FontWeight.Medium)) {
                InlineText(block.summary, Modifier.weight(1f, fill = false))
            }
        }
        AnimatedVisibility(visible = expanded) {
            MarkdownBlocks(
                blocks = block.children,
                modifier = Modifier.padding(start = 22.dp, top = theme.blockSpacing / 2),
            )
        }
    }
}
