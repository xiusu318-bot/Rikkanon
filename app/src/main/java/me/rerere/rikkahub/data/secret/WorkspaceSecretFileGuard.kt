package me.rerere.rikkahub.data.secret

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.data.datastore.SecretKeyEntry
import me.rerere.rikkahub.data.datastore.SecretKeyReplaceMode
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceStorageArea
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 「仅执行时替换 ([SecretKeyReplaceMode.EXEC_ONLY])」的工作区守卫：
 * 1. 文件只留代名词：`workspace_write_file` / `workspace_edit_file` 不替换 `EXEC_ONLY` 密钥；
 *    即使在命令入参里传入了代名词并重定向写进文件，命令执行结束后也会增量扫描刚变动的小文本文件，把落盘的真值洗回代名词。
 * 2. 只替工具调用入参，不改拉取的文件：跑 `workspace_shell` / `workspace_terminal` 时只替换命令参数本身，磁盘脚本原样不动。
 * 3. 拉取文件命中即追加说明（不看是否报错）：只要本次执行拉取的文件中包含已启用的 `EXEC_ONLY` 代名词，
 *    而该代名词不在本次工具调用参数里，无论命令成功或报错，均在原输出末尾追加提示说明。
 */
object WorkspaceSecretFileGuard {

    private const val TAG = "WorkspaceSecretFileGuard"
    private const val MAX_CHECK_FILE_BYTES = 512L * 1024L
    private const val MAX_INCREMENTAL_SCAN_FILES = 2_000

    /** 调用被取消后，把「把变动文件洗回代名词」的收尾放到这里继续完成，不挡住取消返回。 */
    private val scrubScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val IGNORED_DIR_SEGMENTS = setOf(
        ".git",
        "node_modules",
        "build",
        ".gradle",
        ".kotlin",
        "__pycache__",
        ".venv",
        "venv",
    )

    /** 携带本次工具调用展开真实密钥之前的原始入参字符串，供精确判断某个代名词是否出现在工具调用参数中。 */
    class RawToolArgsElement(val rawStrings: List<String>) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<RawToolArgsElement> {
            fun fromJson(element: JsonElement): RawToolArgsElement {
                val out = ArrayList<String>(4)
                fun collect(el: JsonElement) {
                    when (el) {
                        is JsonPrimitive -> if (el.isString) out.add(el.content)
                        is JsonObject -> el.values.forEach(::collect)
                        is JsonArray -> el.forEach(::collect)
                    }
                }
                collect(element)
                return RawToolArgsElement(out)
            }
        }
    }

    data class ExecutionGuardResult<T>(
        val value: T,
        val unexpandedFileNotice: String?,
    )

    private class WorkspaceState {
        val mutex = Mutex()
        val trackedAliasFiles: MutableSet<String> = LinkedHashSet()
    }

    private val states = ConcurrentHashMap<String, WorkspaceState>()

    private fun stateFor(workspaceId: String): WorkspaceState =
        states.computeIfAbsent(workspaceId) { WorkspaceState() }

    fun execOnlyEntries(entries: List<SecretKeyEntry>): List<SecretKeyEntry> =
        entries
            .filter {
                it.enabled &&
                    it.replaceMode == SecretKeyReplaceMode.EXEC_ONLY &&
                    it.keyName.isNotBlank() &&
                    it.secretValue.isNotEmpty()
            }
            .sortedByDescending { it.keyName.length }

    suspend fun onFileWritten(
        workspaceId: String,
        absPath: String,
        writtenContent: String,
        entries: List<SecretKeyEntry>,
    ) {
        val execEntries = execOnlyEntries(entries)
        if (execEntries.isEmpty()) return
        val normalized = normalizeAbsPath(absPath)
        val hasAlias = execEntries.any { writtenContent.contains(it.keyName) }
        val state = stateFor(workspaceId)
        state.mutex.withLock {
            if (hasAlias) {
                state.trackedAliasFiles.add(normalized)
            } else {
                state.trackedAliasFiles.remove(normalized)
            }
        }
    }

    suspend fun <T> guardExecution(
        workspaceId: String,
        workspaceRepository: WorkspaceRepository,
        layout: WorkspaceLayout,
        cwdRelative: String,
        expandedCommandText: String?,
        entries: List<SecretKeyEntry>,
        block: suspend () -> T,
    ): ExecutionGuardResult<T> {
        val execEntries = execOnlyEntries(entries)
        if (execEntries.isEmpty() || expandedCommandText.isNullOrBlank()) {
            return ExecutionGuardResult(block(), null)
        }

        val rawCallStrings = currentCoroutineContext()[RawToolArgsElement]?.rawStrings
        val entriesInCallArgs = execEntries.filter { entry ->
            if (rawCallStrings != null) {
                rawCallStrings.any { it.contains(entry.keyName) }
            } else {
                expandedCommandText.contains(entry.secretValue) || expandedCommandText.contains(entry.keyName)
            }
        }.toSet()
        val callTouchedSecrets = entriesInCallArgs.isNotEmpty()

        val referencedPaths = extractReferencedWorkspacePaths(expandedCommandText, layout, cwdRelative)
        val state = stateFor(workspaceId)

        // 检查本次执行拉取的文件中是否包含「不在本次工具调用参数里」的已启用 EXEC_ONLY 代名词
        val unexpandedHits = LinkedHashMap<String, MutableList<String>>()
        if (referencedPaths.isNotEmpty()) {
            val entriesNotInArgs = execEntries.filter { it !in entriesInCallArgs }
            if (entriesNotInArgs.isNotEmpty()) {
                val trackedSnapshot = state.mutex.withLock { state.trackedAliasFiles.toSet() }
                val inspected = HashSet<String>()
                val queue = ArrayDeque<String>()
                referencedPaths.forEach { queue.addLast(it) }

                while (queue.isNotEmpty() && inspected.size < 16) {
                    val path = queue.removeFirst()
                    if (!inspected.add(path) || !isEligiblePath(path, layout)) continue
                    val content = readSmallUtf8FileOrNull(workspaceRepository, workspaceId, path) ?: continue

                    for (entry in entriesNotInArgs) {
                        if (content.contains(entry.keyName)) {
                            unexpandedHits.getOrPut(entry.keyName) { ArrayList() }.add(path)
                        }
                    }

                    // 若被拉取的脚本内部还引用了已知含代名词的配置文件（如 open("config.json")），一并检查
                    for (tracked in trackedSnapshot) {
                        if (tracked !in inspected) {
                            val fileName = tracked.substringAfterLast('/')
                            if (fileName.isNotEmpty() && content.contains(fileName)) {
                                queue.addLast(tracked)
                            }
                        }
                    }
                }
            }
        }

        val startFloorMs = if (callTouchedSecrets) System.currentTimeMillis() - 1_500L else 0L

        val result = try {
            block()
        } finally {
            if (callTouchedSecrets) {
                val scrub: suspend () -> Unit = {
                    state.mutex.withLock {
                        scrubNewlyModifiedFiles(
                            workspaceId = workspaceId,
                            workspaceRepository = workspaceRepository,
                            layout = layout,
                            modifiedSinceMs = startFloorMs,
                            referencedPaths = referencedPaths,
                            execEntries = execEntries,
                            trackedOut = state.trackedAliasFiles,
                        )
                    }
                }
                if (currentCoroutineContext().isActive) {
                    withContext(NonCancellable) { scrub() }
                } else {
                    // 调用已被取消：不要用不可取消的收尾挡住取消返回，洗回动作改到后台继续完成
                    scrubScope.launch {
                        runCatching { scrub() }
                            .onFailure { Log.w(TAG, "background scrubNewlyModifiedFiles failed", it) }
                    }
                }
            }
        }

        val notice = buildUnexpandedNotice(unexpandedHits)
        return ExecutionGuardResult(result, notice)
    }

    internal fun buildUnexpandedNotice(hits: Map<String, List<String>>): String? {
        if (hits.isEmpty()) return null
        val aliasNames = hits.keys.joinToString(", ") { "\"$it\"" }
        val fileNames = hits.values.flatten().distinct().joinToString(", ")
        return "[HOST SECRET NOTICE: Executed command referenced file(s) [$fileNames] containing secret alias(es) $aliasNames " +
            "configured as \"仅执行时替换\" (execution-only), which were NOT passed in this tool call's arguments. " +
            "Aliases stored inside workspace files are NOT expanded into real secrets. " +
            "Pass the alias directly in the command arguments, or ask the user to switch the key to \"全局替换\" mode.]"
    }

    private suspend fun scrubNewlyModifiedFiles(
        workspaceId: String,
        workspaceRepository: WorkspaceRepository,
        layout: WorkspaceLayout,
        modifiedSinceMs: Long,
        referencedPaths: Set<String>,
        execEntries: List<SecretKeyEntry>,
        trackedOut: MutableSet<String>,
    ) {
        val localRoot = runCatching {
            workspaceRepository.resolveFile(workspaceId, WorkspaceStorageArea.FILES, "")
        }.getOrNull()

        if (localRoot != null && localRoot.isDirectory) {
            scrubLocalDirectoryIncremental(
                rootDir = localRoot,
                workspaceMountDir = layout.workspaceDir.trimEnd('/'),
                modifiedSinceMs = modifiedSinceMs,
                alreadyHandled = emptySet(),
                execEntries = execEntries,
                trackedOut = trackedOut,
            )
        } else {
            for (path in referencedPaths) {
                if (!isEligiblePath(path, layout)) continue
                val content = readSmallUtf8FileOrNull(workspaceRepository, workspaceId, path) ?: continue
                val scrubbed = collapseSecretsToAliases(content, execEntries)
                if (scrubbed != content) {
                    runCatching {
                        workspaceRepository.writeAbsoluteText(workspaceId, path, scrubbed, overwrite = true)
                    }
                    trackedOut.add(path)
                }
            }
        }
    }

    internal fun scrubLocalDirectoryIncremental(
        rootDir: File,
        workspaceMountDir: String,
        modifiedSinceMs: Long,
        alreadyHandled: Set<String>,
        execEntries: List<SecretKeyEntry>,
        trackedOut: MutableSet<String>,
    ) {
        var visitedFiles = 0
        val stack = ArrayDeque<Pair<File, String>>()
        stack.addLast(rootDir to workspaceMountDir)

        while (stack.isNotEmpty() && visitedFiles < MAX_INCREMENTAL_SCAN_FILES) {
            val (dir, vPath) = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                val name = child.name
                if (child.isDirectory) {
                    if (name in IGNORED_DIR_SEGMENTS) continue
                    val isSymlink = runCatching { child.canonicalFile != child.absoluteFile }.getOrDefault(false)
                    if (!isSymlink) {
                        stack.addLast(child to "$vPath/$name")
                    }
                } else if (child.isFile) {
                    visitedFiles++
                    if (visitedFiles > MAX_INCREMENTAL_SCAN_FILES) break
                    val absVirtual = "$vPath/$name"
                    if (absVirtual in alreadyHandled) continue
                    if (child.lastModified() < modifiedSinceMs) continue
                    val len = child.length()
                    if (len <= 0L || len > MAX_CHECK_FILE_BYTES) continue

                    val bytes = runCatching { child.readBytes() }.getOrNull() ?: continue
                    if (bytes.any { it == 0.toByte() }) continue
                    val text = runCatching { String(bytes, StandardCharsets.UTF_8) }.getOrNull() ?: continue
                    val scrubbed = collapseSecretsToAliases(text, execEntries)
                    if (scrubbed != text) {
                        runCatching { child.writeText(scrubbed, StandardCharsets.UTF_8) }
                        trackedOut.add(absVirtual)
                    }
                }
            }
        }
    }

    private fun collapseSecretsToAliases(text: String, execEntries: List<SecretKeyEntry>): String {
        var out = text
        execEntries
            .sortedByDescending { it.secretValue.length }
            .forEach { entry ->
                if (out.contains(entry.secretValue)) {
                    out = out.replace(entry.secretValue, entry.keyName)
                }
            }
        return out
    }

    private suspend fun readSmallUtf8FileOrNull(
        repo: WorkspaceRepository,
        workspaceId: String,
        path: String,
    ): String? {
        val size = runCatching { repo.absoluteFileSize(workspaceId, path) }.getOrNull() ?: return null
        if (size <= 0L || size > MAX_CHECK_FILE_BYTES) return null
        val bytes = runCatching {
            ByteArrayOutputStream(size.toInt()).also { repo.exportAbsoluteFile(workspaceId, path, it) }.toByteArray()
        }.getOrNull() ?: return null
        if (bytes.any { it == 0.toByte() }) return null
        return runCatching { String(bytes, StandardCharsets.UTF_8) }.getOrNull()
    }

    private fun isEligiblePath(path: String, layout: WorkspaceLayout): Boolean {
        if (!path.startsWith("/") || !layout.isWritable(path)) return false
        val segments = path.split('/')
        return segments.none { it in IGNORED_DIR_SEGMENTS }
    }

    internal fun extractReferencedWorkspacePaths(
        command: String,
        layout: WorkspaceLayout,
        cwdRelative: String,
    ): Set<String> {
        val baseDir = if (cwdRelative.isBlank()) {
            layout.workspaceDir.trimEnd('/')
        } else {
            "${layout.workspaceDir.trimEnd('/')}/${cwdRelative.trim('/')}"
        }
        val results = LinkedHashSet<String>()
        val rawTokens = TOKEN_SPLIT_REGEX.split(command)
        for (raw in rawTokens) {
            val trimmed = raw.trim('\'', '"', '`', '(', ')', ';', ',', '|', '&', '>', '<')
            val cleaned = trimmed.substringAfter('=', missingDelimiterValue = trimmed)
            if (cleaned.isEmpty() || cleaned.startsWith("-") || cleaned.contains("://")) continue
            val looksLikeFile = cleaned.startsWith("/") ||
                cleaned.startsWith("./") ||
                cleaned.startsWith("../") ||
                cleaned.startsWith(".env") ||
                '/' in cleaned ||
                cleaned.substringAfterLast('.', "").length in 1..6
            if (!looksLikeFile) continue

            val abs = if (cleaned.startsWith("/")) {
                normalizeAbsPath(cleaned)
            } else {
                normalizeAbsPath("$baseDir/$cleaned")
            }
            if (isEligiblePath(abs, layout)) {
                results.add(abs)
            }
        }
        return results
    }

    private fun normalizeAbsPath(path: String): String {
        val parts = path.replace('\\', '/').split('/')
        val stack = ArrayDeque<String>()
        for (part in parts) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(part)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    private val TOKEN_SPLIT_REGEX = Regex("\\s+")
}
