package me.rerere.rikkahub.utils

import me.rerere.ui.markdown.MarkdownBlock
import me.rerere.ui.markdown.MarkdownInline
import me.rerere.ui.markdown.parseMarkdown

/**
 * 移除字符串中的 Markdown 格式，得到用于朗读的纯文本
 *
 * 复用渲染用的 [parseMarkdown]，哪些内容算 HTML 标签、链接或代码都和界面上显示的一致，
 * 不会把 `x<y && y>0` 这种正文当成标签删掉。代码、公式和图片不朗读。
 * 输出是已解码的纯文本，不要再对结果调用一次，否则 `&lt;tag&gt;` 解码出的文字会被当成标签。
 * @return 移除Markdown格式后的纯文本
 */
fun String.stripMarkdown(): String {
    return buildString { appendBlocks(parseMarkdown(this@stripMarkdown).blocks) }
        // 去掉代码等内容后会留下空行和连续空格
        .replace(Regex("[ \t]*\n\\s*"), "\n")
        .replace(Regex("[ \t]{2,}"), " ")
        .trim()
}

private fun StringBuilder.appendBlocks(blocks: List<MarkdownBlock>) {
    for (block in blocks) {
        when (block) {
            is MarkdownBlock.Paragraph -> appendInlines(block.content)
            is MarkdownBlock.Heading -> appendInlines(block.content)
            is MarkdownBlock.Quote -> appendBlocks(block.children)
            is MarkdownBlock.ListBlock -> block.items.forEach { appendBlocks(it.children) }
            is MarkdownBlock.Table -> (listOf(block.header) + block.rows).forEach { row ->
                row.forEach { cell ->
                    appendInlines(cell.content)
                    append(' ')
                }
                append('\n')
            }

            is MarkdownBlock.Details -> {
                appendInlines(block.summary)
                append('\n')
                appendBlocks(block.children)
            }

            is MarkdownBlock.Container -> appendBlocks(block.children)
            is MarkdownBlock.CodeBlock, MarkdownBlock.Divider -> Unit
        }
        append('\n')
    }
}

private fun StringBuilder.appendInlines(nodes: List<MarkdownInline>) {
    for (node in nodes) {
        when (node) {
            is MarkdownInline.Text -> append(node.text)
            is MarkdownInline.Styled -> appendInlines(node.children)
            is MarkdownInline.Link -> appendInlines(node.children)
            is MarkdownInline.Code, is MarkdownInline.Image, is MarkdownInline.Math -> Unit
        }
    }
}

private val THINKING_BOLD_TITLE_REGEX = Regex("^\\*\\*(.+?)\\*\\*$")

fun String.extractThinkingTitle(): String? {
    if (this.length < 5) return null
    var lineEnd = this.length
    while (lineEnd > 0) {
        val nl = this.lastIndexOf('\n', lineEnd - 1)
        val lineStart = if (nl < 0) 0 else nl + 1

        // 原地去除首尾空白，避免为全文成百上千行创建子串列表
        var s = lineStart
        var e = lineEnd
        while (s < e && this[s].isWhitespace()) s++
        while (e > s && this[e - 1].isWhitespace()) e--

        if (e - s >= 5 &&
            this[s] == '*' && this[s + 1] == '*' &&
            this[e - 1] == '*' && this[e - 2] == '*'
        ) {
            val inner = this.substring(s + 2, e - 2).trim()
            if (inner.isNotBlank() && "**" !in inner) {
                return inner
            }
        }

        if (nl < 0) break
        lineEnd = nl
    }
    return null
}
