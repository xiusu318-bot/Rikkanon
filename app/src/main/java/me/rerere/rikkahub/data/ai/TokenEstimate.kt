package me.rerere.rikkahub.data.ai

/**
 * 粗略估算文本的 token 数（没有本地 tokenizer 时的兜底）。
 *
 * 口径（模型和系统用同一把尺子，比追求精确更重要）：
 * - 汉字 / 日韩字符：1 字 = 1 token
 * - 英文单词：1 词 = 1 token；超过 8 个字母的长词按每 4 个字母 1 token 折算
 * - 连续数字：每 3 位 1 token（至少 1）——多数分词器会把数字切成 1~3 位一块
 * - 标点 / 符号 / emoji：1 个 = 1 token
 * - 空白：不计
 *
 * 文档式压缩的字数约束就是用这把尺子量的：给模型的声明里同时给出 token 与大约字数，
 * 模型对字数的直觉更强，两把尺子一起给能明显降低写超的概率。
 */
fun estimateTokens(text: String): Int {
    if (text.isEmpty()) return 0
    var tokens = 0
    var i = 0
    val n = text.length
    while (i < n) {
        val c = text[i]
        when {
            c.isCjkChar() -> {
                tokens++
                i++
            }

            c.isDigit() -> {
                var j = i
                while (j < n && text[j].isDigit()) j++
                tokens += maxOf(1, (j - i + 2) / 3)
                i = j
            }

            c.isAsciiLetter() -> {
                var j = i
                while (j < n && text[j].isAsciiLetter()) j++
                val len = j - i
                tokens += if (len <= 8) 1 else maxOf(1, len / 4)
                i = j
            }

            c.isWhitespace() -> i++

            else -> {
                tokens++
                i++
            }
        }
    }
    return maxOf(1, tokens)
}

/** 汉字 / 假名 / 韩文等按字计的字符。 */
private fun Char.isCjkChar(): Boolean {
    val code = code
    return (code in 0x4E00..0x9FFF) || // CJK 统一表意文字
        (code in 0x3400..0x4DBF) || // CJK 扩展 A
        (code in 0x3040..0x30FF) || // 平假名 / 片假名
        (code in 0xAC00..0xD7AF) // 韩文音节
}

private fun Char.isAsciiLetter(): Boolean = (this in 'a'..'z') || (this in 'A'..'Z')

/** 把 token 上限粗略换算成「大约多少字」，给模型一个它更有直觉的口径。 */
fun approximateCharCountForTokens(tokens: Int): Int = (tokens * 1.6f).toInt().coerceAtLeast(1)
