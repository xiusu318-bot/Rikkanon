package me.rerere.rikkahub.ui.components.richtext

import java.io.ByteArrayOutputStream

/**
 * 纯字符串的工作区文件地址解析（不依赖 android.net.Uri，便于 JVM 单元测试）。
 *
 * 支持的格式：
 * - sandbox:/workspace/a.html、sandbox:///workspace/a.html、sandbox://workspace/a.html
 * - file:///workspace/a.html（在调用侧优先按工作区解析，找不到时可回退原 file: 地址）
 * - Rootfs 绝对路径：/workspace/a.html、/tmp/a.html
 * - 相对路径：a.html、./a.html、sub/a.html、..\a.png（相对 cwd 解析，反斜杠自动归一）
 * - 百分号编码（%20、UTF-8 多字节、%23），保留字面 + 号，去掉 query / fragment
 */
internal object WorkspaceLinkPaths {
    enum class Kind {
        SANDBOX,
        ABSOLUTE,
        FILE_URI,
        RELATIVE,
    }

    data class Parsed(
        val rootfsPath: String,
        val kind: Kind,
    )

    private val SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val WINDOWS_DRIVE_REGEX = Regex("^[A-Za-z]:[\\\\/]")

    fun parse(url: String, baseDir: String = "/workspace"): Parsed? {
        var trimmed = url.trim()
        if (trimmed.length >= 2 && trimmed.startsWith('<') && trimmed.endsWith('>')) {
            trimmed = trimmed.substring(1, trimmed.length - 1).trim()
        }
        if (trimmed.isEmpty() || WINDOWS_DRIVE_REGEX.containsMatchIn(trimmed)) return null

        val scheme = SCHEME_REGEX.find(trimmed)?.value?.removeSuffix(":")
        if (scheme != null) {
            return when (scheme.lowercase()) {
                "sandbox" -> {
                    val raw = stripQueryAndFragment(trimmed.substringAfter(':'))
                    var body = decodePercent(raw).replace('\\', '/').trimStart('/')
                    if (body.startsWith("localhost/")) body = body.removePrefix("localhost/")
                    if (body.isBlank()) return null
                    val normalized = normalizeAbsolute("/$body") ?: return null
                    if (normalized == "/") null else Parsed(normalized, Kind.SANDBOX)
                }

                "file" -> {
                    val raw = stripQueryAndFragment(trimmed.substringAfter(':')).replace('\\', '/')
                    val decoded = decodePercent(raw)
                    val pathPart = extractFileUriPath(decoded)
                    val normalized = if (pathPart.startsWith('/')) {
                        normalizeAbsolute(pathPart)
                    } else {
                        normalizeAbsolute(joinPath(normalizeBaseDir(baseDir), pathPart))
                    } ?: return null
                    if (normalized == "/") null else Parsed(normalized, Kind.FILE_URI)
                }

                // http/https、data:、content:、mailto:、javascript: 等一律不当作工作区路径
                else -> null
            }
        }

        val raw = stripQueryAndFragment(trimmed)
        if (raw.startsWith("//")) return null
        val decoded = decodePercent(raw).replace('\\', '/')
        if (decoded.isBlank()) return null
        return if (decoded.startsWith('/')) {
            val normalized = normalizeAbsolute(decoded) ?: return null
            if (normalized == "/") null else Parsed(normalized, Kind.ABSOLUTE)
        } else {
            val normalized = normalizeAbsolute(joinPath(normalizeBaseDir(baseDir), decoded)) ?: return null
            if (normalized == "/") null else Parsed(normalized, Kind.RELATIVE)
        }
    }

    private fun extractFileUriPath(rawPath: String): String {
        if (!rawPath.startsWith("//")) return rawPath
        val afterDoubleSlash = rawPath.removePrefix("//")
        if (afterDoubleSlash.startsWith('/')) return afterDoubleSlash // file:///workspace/a
        val slashIndex = afterDoubleSlash.indexOf('/')
        val authority = if (slashIndex >= 0) {
            afterDoubleSlash.substring(0, slashIndex)
        } else {
            afterDoubleSlash
        }
        val rest = if (slashIndex >= 0) afterDoubleSlash.substring(slashIndex) else ""
        // file://localhost/workspace/a -> /workspace/a；file://workspace/a 常见于少写一个斜杠，按 /workspace/a 处理
        return when {
            authority.equals("localhost", ignoreCase = true) -> rest.ifBlank { "/" }
            authority.isBlank() -> rest.ifBlank { "/" }
            else -> "/$authority$rest"
        }
    }

    private fun stripQueryAndFragment(s: String): String {
        val q = s.indexOf('?')
        val h = s.indexOf('#')
        val cut = listOf(q, h).filter { it >= 0 }.minOrNull() ?: return s
        return s.substring(0, cut)
    }

    private fun normalizeBaseDir(baseDir: String): String {
        val normalizedSlashes = baseDir.trim().replace('\\', '/')
        val candidate = if (normalizedSlashes.startsWith('/')) normalizedSlashes else "/workspace"
        return normalizeAbsolute(candidate) ?: "/workspace"
    }

    private fun joinPath(baseDir: String, relative: String): String =
        baseDir.trimEnd('/') + "/" + relative.trimStart('/')

    private fun normalizeAbsolute(path: String): String? {
        if (!path.startsWith('/') || path.contains('\u0000')) return null
        val segments = ArrayDeque<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeLast()
                else -> segments.addLast(segment)
            }
        }
        return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
    }

    private fun decodePercent(raw: String): String {
        if ('%' !in raw) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length && hexVal(raw[i + 1]) >= 0 && hexVal(raw[i + 2]) >= 0) {
                val bytes = ByteArrayOutputStream()
                while (i + 2 < raw.length && raw[i] == '%') {
                    val hi = hexVal(raw[i + 1])
                    val lo = hexVal(raw[i + 2])
                    if (hi < 0 || lo < 0) break
                    bytes.write((hi shl 4) or lo)
                    i += 3
                }
                out.append(String(bytes.toByteArray(), Charsets.UTF_8))
            } else {
                out.append(raw[i])
                i++
            }
        }
        return out.toString()
    }

    private fun hexVal(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }
}
