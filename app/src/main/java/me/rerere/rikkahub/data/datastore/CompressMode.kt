package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.Serializable

/**
 * 压缩方式。
 *
 * - [LEGACY]：老压缩（默认）。把要压的历史转成纯文本交给压缩模型写一段自由摘要。
 * - [DOCUMENT]：文档式压缩。顺承对话，让模型自己写若干份文档作为压缩结果。
 * - [SEGMENT]：段落式压缩。按「每段多少条消息」切开，每段各自摘要一次再拼起来。
 */
@Serializable
enum class CompressMode {
    LEGACY,
    DOCUMENT,
    SEGMENT,
}
