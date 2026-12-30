package me.rerere.rikkahub.ui.components.richtext

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.context.LocalWorkspaceCwd
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.utils.getActivity
import me.rerere.ui.webview.WEB_VIEW_BASE_URL
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.rememberWebViewState
import org.koin.compose.koinInject
import org.koin.java.KoinJavaComponent.getKoin
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

private const val TAG = "WorkspaceLinkSupport"
private const val CACHE_DIR_NAME = "workspace_files"
private const val CACHE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
private const val CACHE_MAX_TOTAL_BYTES = 256L * 1024 * 1024

private const val MAX_IMAGE_BYTES = 40L * 1024 * 1024
private const val MAX_HTML_BYTES = 20L * 1024 * 1024
private const val MAX_TEXT_BYTES = 8L * 1024 * 1024
private const val MAX_EXTERNAL_OPEN_BYTES = 512L * 1024 * 1024
private const val MAX_TEXT_DISPLAY_CHARS = 1_500_000


private val IMAGE_EXTENSIONS = setOf(
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "heif", "avif", "ico",
)

private val HTML_EXTENSIONS = setOf("html", "htm")

private val TEXT_PREVIEW_EXTENSIONS = setOf(
    "txt", "md", "markdown", "json", "json5", "xml", "yaml", "yml", "toml", "ini", "conf", "cfg",
    "properties", "env", "csv", "tsv", "log", "css", "scss", "sass", "less",
    "js", "mjs", "cjs", "ts", "tsx", "jsx", "kt", "kts", "java", "py", "rb", "go", "rs",
    "c", "h", "cpp", "hpp", "cc", "cs", "swift", "sh", "bash", "zsh", "gradle", "sql",
    "gitignore", "dockerfile", "lua", "php", "pl", "r", "dart", "vue", "svelte", "gql", "graphql",
    "proto", "diff", "patch", "srt", "vtt", "tex",
)

/**
 * 应用内 Markdown 图片地址解析：
 * 支持 Rootfs 绝对路径（/workspace/...）、sandbox:、file: 以及相对 cwd 的相对路径。
 * 本地文件直接给 Coil 宿主机路径；没有本地落点时（如 SSH 工作区）导出到内容哈希命名的缓存文件。
 * 解析不到时回退原始 URL，保持原有网络图片 / 宿主本地文件行为不变。
 */
@Composable
internal fun rememberWorkspaceImageUrl(url: String): String? {
    val workspaceId = LocalWorkspaceId.current
    val cwd = LocalWorkspaceCwd.current
    if (workspaceId == null || WorkspaceLinkPaths.parse(url, cwd ?: "/workspace") == null) return url

    val workspaceRepository: WorkspaceRepository = koinInject()
    val context = LocalContext.current
    val resolved by produceState<String?>(initialValue = null, workspaceId, cwd, url) {
        value = resolveWorkspaceImageModel(
            repository = workspaceRepository,
            cacheDir = context.cacheDir,
            workspaceId = workspaceId,
            cwd = cwd,
            url = url,
        ) ?: url
    }
    return resolved
}

private suspend fun resolveWorkspaceImageModel(
    repository: WorkspaceRepository,
    cacheDir: File,
    workspaceId: String,
    cwd: String?,
    url: String,
): String? = withContext(Dispatchers.IO) {
    val baseDir = resolveBaseDir(repository, workspaceId, cwd)
    val parsed = WorkspaceLinkPaths.parse(url, baseDir) ?: return@withContext null
    runCatching { repository.resolveAbsoluteFile(workspaceId, parsed.rootfsPath) }
        .getOrNull()
        ?.let { return@withContext it.absolutePath }
    exportToHashedCache(
        repository = repository,
        cacheDir = cacheDir,
        workspaceId = workspaceId,
        rootfsPath = parsed.rootfsPath,
        maxBytes = MAX_IMAGE_BYTES,
    )?.absolutePath
}

private data class WorkspaceTextPreview(
    val fileName: String,
    val rootfsPath: String,
    val sourceText: String,
    val htmlContent: String,
    val isHtml: Boolean,
    val localFile: File,
)

/**
 * 默认 Markdown 链接点击处理：
 * - 普通 http(s)/mailto 等链接原样交给 LocalUriHandler（保持原有外部打开行为）；找不到处理器时静默忽略、不弹 Toast；
 * - 识别 sandbox:、Rootfs / 绝对路径、相对路径与可映射到工作区的 file: 链接；
 * - 图片直接弹应用内大图预览；HTML 直接在内置 WebView 中渲染（并把本地相对图片/CSS/JS 内联进去）；
 * - 常见文本/代码文件在应用内显示源码；其他文件经 FileProvider 交给系统应用打开。
 * 不在组合期读取 Koin / Navigator / LocalToaster，避免预览或非 Koin 环境崩溃。
 */
@Composable
internal fun rememberWorkspaceLinkClickHandler(): (String) -> Unit {
    val context = LocalContext.current
    val workspaceId = LocalWorkspaceId.current
    val workspaceCwd = LocalWorkspaceCwd.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    val imagePreviewPath = remember(workspaceId) { mutableStateOf<String?>(null) }
    val textPreview = remember(workspaceId) { mutableStateOf<WorkspaceTextPreview?>(null) }
    val opening = remember(workspaceId) { mutableStateOf(false) }

    val handler = remember(workspaceId, workspaceCwd, context, uriHandler, scope) {
        { url: String ->
            val quick = WorkspaceLinkPaths.parse(url, workspaceCwd ?: "/workspace")
            if (quick == null || workspaceId == null) {
                openUriSafely(uriHandler, url)
            } else if (!opening.value) {
                scope.launch {
                    opening.value = true
                    try {
                        val repository = runCatching {
                            getKoin().get<WorkspaceRepository>()
                        }.getOrNull()
                        if (repository == null) {
                            openUriSafely(uriHandler, url)
                            return@launch
                        }
                        val baseDir = resolveBaseDir(repository, workspaceId, workspaceCwd)
                        val parsed = WorkspaceLinkPaths.parse(url, baseDir)
                        if (parsed == null) {
                            openUriSafely(uriHandler, url)
                            return@launch
                        }
                        val path = parsed.rootfsPath
                        val localFile = withContext(Dispatchers.IO) {
                            runCatching {
                                repository.resolveAbsoluteFile(workspaceId, path)
                            }.getOrNull()
                        }
                        val exists = localFile != null || withContext(Dispatchers.IO) {
                            runCatching {
                                repository.absoluteFileSize(workspaceId, path) >= 0L
                            }.getOrDefault(false)
                        }
                        if (!exists) {
                            // 不存在于本工作区的路径（纯引用/历史路径/其它环境路径）不打扰用户，静默回退原链接行为
                            openUriSafely(uriHandler, url)
                            return@launch
                        }

                        val fileName = path.substringAfterLast('/').ifBlank { "file" }
                        val ext = fileName.substringAfterLast('.', "").lowercase()
                        when {
                            ext in IMAGE_EXTENSIONS -> {
                                val file = materializeLocalFile(
                                    repository = repository,
                                    cacheDir = context.cacheDir,
                                    workspaceId = workspaceId,
                                    rootfsPath = path,
                                    knownLocalFile = localFile,
                                    maxBytes = MAX_IMAGE_BYTES,
                                )
                                if (file != null) {
                                    imagePreviewPath.value = file.absolutePath
                                } else {
                                    Log.w(TAG, "Workspace image unavailable or too large: $path")
                                }
                            }

                            ext in HTML_EXTENSIONS -> {
                                val file = materializeLocalFile(
                                    repository = repository,
                                    cacheDir = context.cacheDir,
                                    workspaceId = workspaceId,
                                    rootfsPath = path,
                                    knownLocalFile = localFile,
                                    maxBytes = MAX_HTML_BYTES,
                                )
                                if (file == null) {
                                    Log.w(TAG, "Workspace HTML unavailable or too large: $path")
                                } else {
                                    val rawHtml = withContext(Dispatchers.IO) {
                                        file.readText(Charsets.UTF_8)
                                    }
                                    val inlined = inlineHtmlAssets(
                                        repository = repository,
                                        workspaceId = workspaceId,
                                        htmlRootfsPath = path,
                                        html = rawHtml,
                                    )
                                    textPreview.value = WorkspaceTextPreview(
                                        fileName = fileName,
                                        rootfsPath = path,
                                        sourceText = formatSourceForDisplay(rawHtml),
                                        htmlContent = inlined,
                                        isHtml = true,
                                        localFile = file,
                                    )
                                }
                            }

                            ext in TEXT_PREVIEW_EXTENSIONS -> {
                                val file = materializeLocalFile(
                                    repository = repository,
                                    cacheDir = context.cacheDir,
                                    workspaceId = workspaceId,
                                    rootfsPath = path,
                                    knownLocalFile = localFile,
                                    maxBytes = MAX_TEXT_BYTES,
                                )
                                if (file == null) {
                                    Log.w(TAG, "Workspace text unavailable or too large: $path")
                                } else {
                                    val bytes = withContext(Dispatchers.IO) {
                                        file.inputStream().use { readBoundedBytes(it, MAX_TEXT_BYTES) }
                                    }
                                    if (bytes == null || looksLikeBinary(bytes)) {
                                        openFileExternally(context, file, ext)
                                    } else {
                                        textPreview.value = WorkspaceTextPreview(
                                            fileName = fileName,
                                            rootfsPath = path,
                                            sourceText = formatSourceForDisplay(String(bytes, Charsets.UTF_8)),
                                            htmlContent = "",
                                            isHtml = false,
                                            localFile = file,
                                        )
                                    }
                                }
                            }

                            else -> {
                                val file = materializeLocalFile(
                                    repository = repository,
                                    cacheDir = context.cacheDir,
                                    workspaceId = workspaceId,
                                    rootfsPath = path,
                                    knownLocalFile = localFile,
                                    maxBytes = MAX_EXTERNAL_OPEN_BYTES,
                                )
                                if (file != null) {
                                    openFileExternally(context, file, ext)
                                } else {
                                    Log.w(TAG, "Workspace file unavailable or too large to export: $path")
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Open workspace link failed: $url", e)
                    } finally {
                        opening.value = false
                    }
                }
            }
        }
    }

    imagePreviewPath.value?.let { path ->
        ImagePreviewDialog(
            images = listOf(path),
            onDismissRequest = { imagePreviewPath.value = null },
        )
    }

    textPreview.value?.let { preview ->
        WorkspaceTextPreviewDialog(
            data = preview,
            onDismiss = { textPreview.value = null },
            onOpenExternal = {
                scope.launch {
                    val ext = preview.rootfsPath.substringAfterLast('.', "")
                    openFileExternally(context, preview.localFile, ext)
                }
            },
        )
    }

    return handler
}

@Composable
private fun WorkspaceTextPreviewDialog(
    data: WorkspaceTextPreview,
    onDismiss: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    var showSource by remember(data.rootfsPath) { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = true,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = HugeIcons.Cancel01,
                            contentDescription = "关闭",
                        )
                    }
                    Text(
                        text = data.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (data.isHtml) {
                        TextButton(onClick = { showSource = !showSource }) {
                            Text(if (showSource) "预览" else "源码")
                        }
                    }
                    TextButton(onClick = onOpenExternal) {
                        Text("其他应用")
                    }
                }
                HorizontalDivider()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    if (data.isHtml && !showSource) {
                        val webViewState = rememberWebViewState(
                            data = data.htmlContent,
                            baseUrl = WEB_VIEW_BASE_URL,
                            mimeType = "text/html",
                            settings = {
                                allowFileAccess = false
                                allowContentAccess = false
                                builtInZoomControls = true
                                displayZoomControls = false
                                useWideViewPort = true
                                loadWithOverviewMode = true
                            },
                        )
                        WebView(
                            state = webViewState,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        SelectionContainer {
                            Text(
                                text = data.sourceText,
                                fontFamily = JetbrainsMono,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private suspend fun resolveBaseDir(
    repository: WorkspaceRepository,
    workspaceId: String,
    cwd: String?,
): String {
    if (!cwd.isNullOrBlank() && cwd.trim().startsWith('/')) return cwd.trim()
    return runCatching {
        repository.getById(workspaceId)?.let { repository.layoutOf(it)?.workspaceDir }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "/workspace"
}

private fun formatSourceForDisplay(text: String): String =
    if (text.length <= MAX_TEXT_DISPLAY_CHARS) {
        text
    } else {
        text.take(MAX_TEXT_DISPLAY_CHARS) +
            "\n\n…（内容过长，仅显示前 $MAX_TEXT_DISPLAY_CHARS 字符，可点右上角「其他应用」查看完整文件）"
    }

private fun looksLikeBinary(bytes: ByteArray): Boolean {
    val limit = minOf(bytes.size, 8192)
    for (i in 0 until limit) {
        if (bytes[i].toInt() == 0) return true
    }
    return false
}

private suspend fun inlineHtmlAssets(
    repository: WorkspaceRepository,
    workspaceId: String,
    htmlRootfsPath: String,
    html: String,
): String {
    val htmlDir = htmlRootfsPath.substringBeforeLast('/', "").ifBlank { "/" }
    return try {
        inlineWorkspaceHtmlAssets(
            html = html,
            htmlDir = htmlDir,
            readAsset = { path, maxBytes ->
                readWorkspaceBytes(repository, workspaceId, path, maxBytes)
            },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Inline HTML assets failed, using raw HTML", e)
        html
    }
}

private suspend fun readWorkspaceBytes(
    repository: WorkspaceRepository,
    workspaceId: String,
    rootfsPath: String,
    maxBytes: Long,
): ByteArray? = withContext(Dispatchers.IO) {
    try {
        val local = runCatching {
            repository.resolveAbsoluteFile(workspaceId, rootfsPath)
        }.getOrNull()
        if (local != null) {
            if (local.length() > maxBytes) return@withContext null
            return@withContext local.inputStream().use { readBoundedBytes(it, maxBytes) }
        }
        val size = runCatching { repository.absoluteFileSize(workspaceId, rootfsPath) }.getOrNull()
            ?: return@withContext null
        if (size > maxBytes) return@withContext null
        val buffer = ByteArrayOutputStream(minOf(size, maxBytes).toInt().coerceAtLeast(1024))
        val limited = LimitedOutputStream(buffer, maxBytes)
        repository.exportAbsoluteFile(workspaceId, rootfsPath, limited)
        buffer.toByteArray()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private suspend fun materializeLocalFile(
    repository: WorkspaceRepository,
    cacheDir: File,
    workspaceId: String,
    rootfsPath: String,
    knownLocalFile: File?,
    maxBytes: Long,
): File? {
    if (knownLocalFile != null && knownLocalFile.isFile) return knownLocalFile
    return exportToHashedCache(repository, cacheDir, workspaceId, rootfsPath, maxBytes)
}

private suspend fun exportToHashedCache(
    repository: WorkspaceRepository,
    cacheDir: File,
    workspaceId: String,
    rootfsPath: String,
    maxBytes: Long,
): File? = withContext(Dispatchers.IO) {
    try {
        val size = repository.absoluteFileSize(workspaceId, rootfsPath)
        if (size > maxBytes) return@withContext null

        val dir = File(cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
        val temp = File(dir, ".tmp-${UUID.randomUUID()}")
        try {
            val sink = LimitedOutputStream(temp.outputStream(), maxBytes, MessageDigest.getInstance("SHA-256"))
            sink.use { repository.exportAbsoluteFile(workspaceId, rootfsPath, it) }
            val hash = sink.digestHex() ?: return@withContext null
            val targetDir = File(dir, hash).apply { mkdirs() }
            val target = File(targetDir, safeFileName(rootfsPath))
            if (target.isFile && target.length() == temp.length()) {
                temp.delete()
            } else {
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.inputStream().use { input ->
                        target.outputStream().use { out -> input.copyTo(out) }
                    }
                    temp.delete()
                }
            }
            target.setLastModified(System.currentTimeMillis())
            cleanupCacheDir(dir, target)
            target.takeIf { it.isFile }
        } finally {
            if (temp.exists()) temp.delete()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "exportToHashedCache failed for $rootfsPath", e)
        null
    }
}

private fun cleanupCacheDir(dir: File, protectedFile: File) {
    try {
        val now = System.currentTimeMillis()
        val files = dir.listFiles { f -> f.isFile && !f.name.startsWith(".tmp-") } ?: return
        val expiredBefore = now - CACHE_MAX_AGE_MS
        files.forEach { file ->
            if (file.absolutePath != protectedFile.absolutePath && file.lastModified() < expiredBefore) {
                file.delete()
            }
        }
        val remaining = dir.listFiles { f -> f.isFile && !f.name.startsWith(".tmp-") }
            ?.sortedBy { it.lastModified() }
            ?.toMutableList()
            ?: return
        var total = remaining.sumOf { it.length() }
        while (total > CACHE_MAX_TOTAL_BYTES && remaining.isNotEmpty()) {
            val victim = remaining.removeAt(0)
            if (victim.absolutePath == protectedFile.absolutePath) continue
            val len = victim.length()
            if (victim.delete()) total -= len
        }
        dir.listFiles { f -> f.isDirectory }?.forEach { sub ->
            if (sub.listFiles().isNullOrEmpty()) sub.delete()
        }
    } catch (_: Exception) {
        // 清理缓存失败不影响正常预览
    }
}

private suspend fun openFileExternally(context: Context, file: File, extension: String) {
    val uri = withContext(Dispatchers.IO) {
        val authority = "${context.packageName}.fileprovider"
        runCatching {
            FileProvider.getUriForFile(context, authority, file)
        }.getOrElse {
            val targetDir = File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
            val hashDir = File(targetDir, sha256Hex("${file.absolutePath}:${file.length()}:${file.lastModified()}"))
                .apply { mkdirs() }
            val target = File(hashDir, safeFileName(file.name))
            file.inputStream().use { input -> target.outputStream().use { out -> input.copyTo(out) } }
            FileProvider.getUriForFile(context, authority, target)
        }
    }

    withContext(Dispatchers.Main) {
        val mime = mimeTypeForExtension(extension, file.name)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(viewIntent, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context.getActivity() == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val shareChooser = Intent.createChooser(sendIntent, null).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context.getActivity() == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(shareChooser) }
                .onFailure { Log.w(TAG, "No activity to open/share file: ${file.name}", it) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open file externally: ${file.name}", e)
        }
    }
}

private fun openUriSafely(uriHandler: UriHandler, url: String) {
    // 保持系统/悬浮窗 UriHandler 语义，但找不到处理器时只忽略异常，不弹 Toast 也不让崩溃冒到主界面
    runCatching { uriHandler.openUri(url) }
        .onFailure { Log.w(TAG, "No activity for uri: $url") }
}

private fun mimeTypeForExtension(extension: String, fileName: String): String {
    val ext = extension.ifBlank { fileName.substringAfterLast('.', "").lowercase() }
    return when (ext.lowercase()) {
        "md", "markdown" -> "text/markdown"
        "html", "htm" -> "text/html"
        "txt", "log" -> "text/plain"
        "json" -> "application/json"
        "xml" -> "text/xml"
        "svg" -> "image/svg+xml"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "*/*"
    }
}

private fun safeFileName(path: String): String {
    val raw = path.trimEnd('/').substringAfterLast('/').ifBlank { "file" }
    val cleaned = raw.map { ch ->
        if (ch == '/' || ch == '\\' || ch.code < 32 || ch == '\u007f') '_' else ch
    }.joinToString("").take(120).trim().ifBlank { "file" }
    return cleaned
}

private fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

private class LimitedOutputStream(
    private val out: OutputStream,
    private val maxBytes: Long,
    private val digest: MessageDigest? = null,
) : OutputStream() {
    private var count = 0L

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (count + len > maxBytes) throw IOException("File exceeds size limit: $maxBytes")
        digest?.update(b, off, len)
        out.write(b, off, len)
        count += len
    }

    override fun flush() = out.flush()

    override fun close() = out.close()

    fun digestHex(): String? = digest?.digest()?.toHex()
}

private fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).toHex()

private fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = CharArray(size * 2)
    forEachIndexed { i, byte ->
        val v = byte.toInt() and 0xff
        out[i * 2] = digits[v ushr 4]
        out[i * 2 + 1] = digits[v and 0x0f]
    }
    return String(out)
}
