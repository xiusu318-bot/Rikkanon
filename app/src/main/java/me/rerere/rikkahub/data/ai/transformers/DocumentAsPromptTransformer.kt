package me.rerere.rikkahub.data.ai.transformers

import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.document.DocxParser
import me.rerere.document.EpubParser
import me.rerere.document.PdfParser
import me.rerere.document.PptxParser
import me.rerere.rikkahub.data.plugin.PluginBridge
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.io.File

object DocumentAsPromptTransformer : InputMessageTransformer, KoinComponent {
    private const val MAX_CACHE_ENTRIES = 16
    private const val MAX_CACHE_TOTAL_CHARS = 4 * 1024 * 1024

    private data class DocCacheKey(
        val absolutePath: String,
        val length: Long,
        val lastModified: Long,
        val mime: String,
    )

    private val parsedDocCache = LinkedHashMap<DocCacheKey, String>(16, 0.75f, true)
    private var cachedTotalChars = 0

    @Synchronized
    private fun getCachedDoc(key: DocCacheKey): String? = parsedDocCache[key]

    @Synchronized
    private fun putCachedDoc(key: DocCacheKey, content: String) {
        if (content.length > MAX_CACHE_TOTAL_CHARS / 2) return
        parsedDocCache.remove(key)?.let { old -> cachedTotalChars -= old.length }
        parsedDocCache[key] = content
        cachedTotalChars += content.length
        val iter = parsedDocCache.entries.iterator()
        while ((parsedDocCache.size > MAX_CACHE_ENTRIES || cachedTotalChars > MAX_CACHE_TOTAL_CHARS) && iter.hasNext()) {
            val evicted = iter.next()
            cachedTotalChars -= evicted.value.length
            iter.remove()
        }
    }

    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        if (messages.none { it.hasPart<UIMessagePart.Document>() }) {
            return messages
        }
        val pluginBridge = runCatching { get<PluginBridge>() }.getOrNull()
        return withContext(Dispatchers.IO) {
            messages.map { message ->
                if (!message.hasPart<UIMessagePart.Document>()) {
                    return@map message
                }
                message.copy(
                    parts = message.parts.toMutableList().apply {
                        val documents = filterIsInstance<UIMessagePart.Document>()
                        if (documents.isNotEmpty()) {
                            documents.forEach { document ->
                                val path = resolveWorkspacePath(document)
                                val pluginParsed = pluginBridge?.attachmentParse(document, path, ctx.pluginCtx)
                                val content = pluginParsed ?: readDocumentContent(document)
                                val pathAttr = path?.let { " path=\"$it\"" } ?: ""
                                val prompt = """
                                  <UploadFile name="${document.fileName}"$pathAttr>
                                  ```
                                  $content
                                  ```
                                  </UploadFile>
                                  """.trimMargin()
                                add(0, UIMessagePart.Text(prompt))
                            }
                        }
                    }
                )
            }
        }
    }

    private fun parsePdfAsText(file: File): String {
        return PdfParser.parserPdf(file)
    }

    private fun parseDocxAsText(file: File): String {
        return DocxParser.parse(file)
    }

    private fun parsePptxAsText(file: File): String {
        return PptxParser.parse(file)
    }

    private fun parseEpubAsText(file: File): String {
        return EpubParser.parse(file)
    }

    // 上传文件保存在 filesDir/upload 下, 该目录通过 proot 挂载到 workspace 的 /upload
    // 返回文件在 workspace 内的绝对路径, 便于 AI 用 workspace 工具直接读取原始文件
    private fun resolveWorkspacePath(document: UIMessagePart.Document): String? {
        val file = runCatching { document.url.toUri().toFile() }.getOrNull() ?: return null
        if (file.parentFile?.name != "upload") return null
        return "/upload/${file.name}"
    }

    private fun readDocumentContent(document: UIMessagePart.Document): String {
        val file = runCatching { document.url.toUri().toFile() }.getOrNull()
            ?: return "[ERROR, invalid file uri: ${document.fileName}]"
        if (!file.exists() || !file.isFile) {
            return "[ERROR, file not found: ${document.fileName}]"
        }
        val cacheKey = DocCacheKey(
            absolutePath = file.absolutePath,
            length = file.length(),
            lastModified = file.lastModified(),
            mime = document.mime,
        )
        getCachedDoc(cacheKey)?.let { return it }
        return runCatching {
            val parsed = when (document.mime) {
                "application/pdf" -> parsePdfAsText(file)
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> parseDocxAsText(file)
                "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> parsePptxAsText(file)
                "application/epub+zip" -> parseEpubAsText(file)
                else -> file.readText()
            }
            putCachedDoc(cacheKey, parsed)
            parsed
        }.getOrElse {
            "[ERROR, failed to read file: ${document.fileName}]"
        }
    }
}
