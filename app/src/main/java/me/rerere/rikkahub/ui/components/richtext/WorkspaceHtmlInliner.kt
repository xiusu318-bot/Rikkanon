package me.rerere.rikkahub.ui.components.richtext

import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element
import java.util.Base64

private const val MAX_SINGLE_IMAGE_ASSET_BYTES = 12L * 1024 * 1024
private const val MAX_SINGLE_TEXT_ASSET_BYTES = 5L * 1024 * 1024
private const val MAX_TOTAL_INLINE_ASSET_BYTES = 40L * 1024 * 1024

private val IMAGE_EXTENSIONS = setOf(
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "heif", "avif", "ico",
)

private val WHITESPACE_REGEX = Regex("\\s+")

/**
 * 把 HTML 中引用本地工作区文件的 img/src、link[rel=stylesheet]/href、经典 script/src 内联成
 * data URI / 内联标签，使「HTML + 同目录图片/脚本/CSS」在禁用文件访问的 WebView 中也能渲染。
 *
 * - http(s)、data:、blob: 等地址不动；
 * - 单个资源读取失败或超出预算时保持原样，不影响整体预览；
 * - script / style 使用 [DataNode] 写入，避免 JS 里的 `<`、`>`、`&` 被转义成 HTML 实体。
 */
internal suspend fun inlineWorkspaceHtmlAssets(
    html: String,
    htmlDir: String,
    readAsset: suspend (rootfsPath: String, maxBytes: Long) -> ByteArray?,
): String {
    val doc = Jsoup.parse(html)
    doc.outputSettings().prettyPrint(false)

    val charsetMeta = doc.selectFirst("meta[charset]")
    if (charsetMeta != null) {
        charsetMeta.attr("charset", "utf-8")
    } else {
        doc.head().prepend("<meta charset=\"utf-8\">")
    }
    doc.select("meta[http-equiv]").forEach { meta ->
        if (meta.attr("http-equiv").equals("Content-Type", ignoreCase = true)) {
            meta.attr("content", "text/html; charset=utf-8")
        }
    }

    var remainingBudget = MAX_TOTAL_INLINE_ASSET_BYTES

    for (el in doc.select("img[src], source[src]").toList()) {
        if (remainingBudget <= 0L) break
        val ref = el.attr("src").trim()
        if (ref.isEmpty() || ref.startsWith("data:", true) || ref.startsWith("blob:", true)) continue
        val candidates = assetPathCandidates(ref, htmlDir)
        if (candidates.isEmpty()) continue
        val maxBytes = minOf(MAX_SINGLE_IMAGE_ASSET_BYTES, remainingBudget)
        val loaded = firstReadableAsset(candidates, maxBytes, readAsset) ?: continue
        val (path, bytes) = loaded
        val ext = path.substringAfterLast('.', "").lowercase()
        if (ext !in IMAGE_EXTENSIONS || bytes.isEmpty()) continue
        el.attr("src", "data:${workspaceImageMimeType(ext)};base64,${Base64.getEncoder().encodeToString(bytes)}")
        el.removeAttr("srcset") // srcset 优先级高于 src，内联 src 后必须去掉，否则原相对地址仍会覆盖
        remainingBudget -= bytes.size
    }

    val stylesheetLinks = doc.select("link[href]").toList().filter { el ->
        el.attr("rel").split(WHITESPACE_REGEX).any { it.equals("stylesheet", ignoreCase = true) }
    }
    for (el in stylesheetLinks) {
        if (remainingBudget <= 0L) break
        val ref = el.attr("href").trim()
        if (ref.isEmpty() || ref.startsWith("data:", true)) continue
        val candidates = assetPathCandidates(ref, htmlDir)
        if (candidates.isEmpty()) continue
        val maxBytes = minOf(MAX_SINGLE_TEXT_ASSET_BYTES, remainingBudget)
        val loaded = firstReadableAsset(candidates, maxBytes, readAsset) ?: continue
        val style = Element("style")
        style.appendChild(DataNode(String(loaded.second, Charsets.UTF_8)))
        el.after(style)
        el.remove()
        remainingBudget -= loaded.second.size
    }

    for (el in doc.select("script[src]").toList()) {
        if (remainingBudget <= 0L) break
        // 多文件 ES Module 的相对 import 无法靠单文件内联解决，保留原 src 更稳妥
        if (el.attr("type").equals("module", ignoreCase = true)) continue
        val ref = el.attr("src").trim()
        if (ref.isEmpty() || ref.startsWith("data:", true)) continue
        val candidates = assetPathCandidates(ref, htmlDir)
        if (candidates.isEmpty()) continue
        val maxBytes = minOf(MAX_SINGLE_TEXT_ASSET_BYTES, remainingBudget)
        val loaded = firstReadableAsset(candidates, maxBytes, readAsset) ?: continue
        el.removeAttr("src")
        el.empty()
        el.appendChild(DataNode(String(loaded.second, Charsets.UTF_8)))
        remainingBudget -= loaded.second.size
    }

    return doc.outerHtml()
}

private fun assetPathCandidates(ref: String, htmlDir: String): List<String> {
    val parsed = WorkspaceLinkPaths.parse(ref, htmlDir) ?: return emptyList()
    val primary = parsed.rootfsPath
    // 网页里常见的站点根路径 /img/a.png：先按 Rootfs 绝对路径找，找不到再按 HTML 所在目录下的相对路径兜底
    if (parsed.kind == WorkspaceLinkPaths.Kind.ABSOLUTE &&
        primary.startsWith("/") &&
        !primary.startsWith("/workspace/")
    ) {
        val htmlRelative = WorkspaceLinkPaths.parse(
            htmlDir.trimEnd('/') + primary,
            baseDir = htmlDir,
        )?.rootfsPath
        if (htmlRelative != null && htmlRelative != primary) return listOf(primary, htmlRelative)
    }
    return listOf(primary)
}

private suspend fun firstReadableAsset(
    candidates: List<String>,
    maxBytes: Long,
    readAsset: suspend (rootfsPath: String, maxBytes: Long) -> ByteArray?,
): Pair<String, ByteArray>? {
    if (maxBytes <= 0L) return null
    for (path in candidates) {
        val bytes = readAsset(path, maxBytes)
        if (bytes != null && bytes.size.toLong() <= maxBytes) return path to bytes
    }
    return null
}

internal fun workspaceImageMimeType(ext: String): String = when (ext.lowercase()) {
    "svg" -> "image/svg+xml"
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "bmp" -> "image/bmp"
    "avif" -> "image/avif"
    "ico" -> "image/x-icon"
    "heic", "heif" -> "image/heif"
    else -> "image/png"
}
