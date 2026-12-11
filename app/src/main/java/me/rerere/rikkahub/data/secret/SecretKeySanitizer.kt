package me.rerere.rikkahub.data.secret

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SecretKeyEntry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/**
 * 密钥代名词出入站安全阀门：
 * 1. 入站（工具执行前）：
 *    - 内部代理通信（`conversation_*`、`recent_chats`）、长期记忆（`memory_*`）、交互提问（`ask_*`）等严禁展开；
 *    - 静态写文件/改文件工具（`workspace_write_file`、`workspace_edit_file`）仅展开 [SecretKeyReplaceMode.GLOBAL] 条目，
 *      默认的 [SecretKeyReplaceMode.EXEC_ONLY]（仅执行时替换）保持代名词原样写入文件，并在命令执行期间瞬时注入还原。
 * 2. 出站（工具结果/进度/元数据/报错返回前）：
 *    - Pass 1（常规回显静默还原）：对完整原串、URL 变体、私有域名、URL 编码、ANSI 颜色与 PTY 折行静默还原为 `keyName`，保留正常报错上下文；
 *    - Pass 2（多形态解码归一化 + 探测整块熔断）：将私有域名与去前缀核心同步纳入全编码指纹库，
 *      对输出执行四相位容错 Base64（防任意截断残段）、奇偶双相位 Hex、GZIP/Zlib 解压、百分号/`\x`/`\u` 反转义、
 *      字符串整体反转（`rev`）的双层递归解码归一化扫描，并结合 `od`/`xxd`/`hexdump`/拆字符与核心滑窗检测；
 *      一旦命中任何编码、拆字节、反转或切片探测，不再局部挖孔保留残段，直接将整段输出置空替换为 `[REDACTED:keyName]` 与安全格式诊断。
 */
object SecretKeySanitizer {

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    private val LOCAL_HOSTS = setOf(
        "localhost",
        "127.0.0.1",
        "0.0.0.0",
        "::1",
        "[::1]",
    )

    private val COMMON_KEY_PREFIXES = listOf(
        "https://",
        "http://",
        "Bearer ",
        "bearer ",
        "sk-ant-api03-",
        "sk-proj-",
        "sk-ant-",
        "github_pat_",
        "glpat-",
        "xoxb-",
        "xoxp-",
        "ghp_",
        "gho_",
        "sk-",
    )

    private val COMMON_API_PATH_SEGMENTS = setOf(
        "v1",
        "v1beta",
        "v1alpha",
        "v2",
        "v3",
        "api",
        "openai",
        "anthropic",
        "google",
        "gemini",
        "chat",
        "completions",
        "messages",
        "models",
        "responses",
        "embeddings",
        "images",
        "audio",
        "files",
        "batches",
        "moderations",
    )

    private const val MAX_NORMALIZE_INPUT_CHARS = 512 * 1024
    private const val MAX_DECODED_VIEW_POOL_CHARS = 512 * 1024
    private const val MAX_DECOMPRESS_BYTES = 64 * 1024

    /**
     * 判断指定工具的入参是否允许将代名词展开为真实密钥。
     * 内部子代理通信、会话检索、记忆读写、向用户提问、剪贴板等工具一旦展开会把明文直接写进对话历史或剪贴板，必须保持代名词原样传递。
     */
    fun shouldExpandToolInput(toolName: String): Boolean {
        if (toolName.startsWith("conversation_")) return false
        if (toolName == "recent_chats") return false
        if (toolName.startsWith("memory_")) return false
        if (toolName == "ask_user" || toolName == "ask_key") return false
        if (toolName == "chart_display" || toolName == "text_to_speech" || toolName == "read_skill") return false
        if (toolName == "set_clipboard" || toolName == "get_clipboard" || toolName == "create_calendar_event") return false
        return true
    }

    /**
     * 判断指定工具是否为静态文件写入/编辑工具。
     * 处于「仅执行时替换 ([SecretKeyReplaceMode.EXEC_ONLY])」模式的密钥在此类工具入参中保留代名词原样落盘。
     */
    fun isFileWriteTool(toolName: String): Boolean =
        toolName == "workspace_write_file" || toolName == "workspace_edit_file"

    fun activeEntries(entries: List<SecretKeyEntry>): List<SecretKeyEntry> =
        entries.filter { it.enabled && it.keyName.isNotBlank() && it.secretValue.isNotEmpty() }

    private data class PreparedTarget(
        val raw: String,
        val base64Cores: List<String>,
        val hexTokens: List<String>,
        val evenLeWords: List<String>,
        val oddLeWords: List<String>,
        val octTokens: List<String>,
        val decTokens: List<String>,
        val odCharTokens: List<String>,
    )

    private data class PreparedEntry(
        val entry: SecretKeyEntry,
        val secret: String,
        val alias: String,
        val marker: String,
        val slashEscaped: String?,
        val trimmed: String?,
        val urlEncoded: String?,
        val urlEncodedPct20: String?,
        val trimmedUrl: String?,
        val trimmedUrlSlashEsc: String?,
        val trimmedUrlEnc: String?,
        val authority: String?,
        val bareHost: String?,
        val targets: List<PreparedTarget>,
        val sliceWindows: List<String>,
        val fingerprintNeedles: List<String>,
        val exactShortSecret: String?,
        val diagnosticNotice: String,
    )

    private val preparedCache = object : LinkedHashMap<Pair<String, String>, PreparedEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, PreparedEntry>): Boolean =
            size > 64
    }

    private fun prepareTarget(target: String): PreparedTarget {
        val bytes = target.toByteArray(StandardCharsets.UTF_8)
        val cores = LinkedHashSet<String>()
        if (bytes.size >= 6) {
            val stdEnc = Base64.getEncoder().withoutPadding()
            val urlEnc = Base64.getUrlEncoder().withoutPadding()
            for (skip in 0..2) {
                if (bytes.size - skip < 6) continue
                val usable = ((bytes.size - skip) / 3) * 3
                if (usable < 6) continue
                val slice = bytes.copyOfRange(skip, skip + usable)
                val s1 = stdEnc.encodeToString(slice)
                val s2 = urlEnc.encodeToString(slice)
                if (s1.length >= 8) cores.add(s1)
                if (s2.length >= 8) cores.add(s2)
            }
        }
        val hexTokens = if (bytes.size >= 6) bytes.map { String.format("%02x", it.toInt() and 0xFF) } else emptyList()
        val evenLeWords = if (bytes.size >= 6) {
            (0 until bytes.size - 1 step 2).map { i ->
                String.format("%02x%02x", bytes[i + 1].toInt() and 0xFF, bytes[i].toInt() and 0xFF)
            }.takeIf { it.size >= 3 }.orEmpty()
        } else emptyList()
        val oddLeWords = if (bytes.size >= 7) {
            (1 until bytes.size - 1 step 2).map { i ->
                String.format("%02x%02x", bytes[i + 1].toInt() and 0xFF, bytes[i].toInt() and 0xFF)
            }.takeIf { it.size >= 3 }.orEmpty()
        } else emptyList()
        val octTokens = if (bytes.size >= 6) bytes.map { String.format("%03o", it.toInt() and 0xFF) } else emptyList()
        val decTokens = if (bytes.size >= 6) bytes.map { (it.toInt() and 0xFF).toString() } else emptyList()
        val odCharTokens = if (target.length >= 6) {
            target.map { ch ->
                when (ch) {
                    '\n' -> "\\n"
                    '\r' -> "\\r"
                    '\t' -> "\\t"
                    '\u0000' -> "\\0"
                    else -> ch.toString()
                }
            }
        } else emptyList()

        return PreparedTarget(
            raw = target,
            base64Cores = cores.toList(),
            hexTokens = hexTokens,
            evenLeWords = evenLeWords,
            oddLeWords = oddLeWords,
            octTokens = octTokens,
            decTokens = decTokens,
            odCharTokens = odCharTokens,
        )
    }

    private fun buildWindowsForSubject(subject: String, alias: String, out: MutableSet<String>) {
        val s = subject.trim()
        if (s.length < 6) return
        if (s.length < 8) {
            if (!alias.contains(s, ignoreCase = true) && !isAllSameChar(s)) {
                out.add(s)
            }
            return
        }
        val windowSize = if (s.length >= 10) 8 else maxOf(6, s.length - 2)
        for (w in 0..(s.length - windowSize)) {
            val sub = s.substring(w, w + windowSize)
            if (!alias.contains(sub, ignoreCase = true) && !isAllSameChar(sub)) {
                out.add(sub)
            }
        }
    }

    private fun isAllSameChar(s: String): Boolean {
        if (s.isEmpty()) return true
        val first = s[0]
        for (i in 1 until s.length) {
            if (s[i] != first) return false
        }
        return true
    }

    private fun prepareEntry(entry: SecretKeyEntry): PreparedEntry {
        val cacheKey = entry.keyName to entry.secretValue
        synchronized(preparedCache) {
            preparedCache[cacheKey]?.let { return it }
        }
        val secret = entry.secretValue
        val alias = entry.keyName
        val marker = "[REDACTED:$alias]"
        val slashEscaped = secret.replace("/", "\\/").takeIf { it != secret }
        val trimmed = secret.trim().takeIf { it.length >= 6 && it != secret && !alias.contains(it) }
        val urlEncoded = if (secret.length >= 6) {
            runCatching { URLEncoder.encode(secret, StandardCharsets.UTF_8.name()) }.getOrNull()
                ?.takeIf { it.isNotEmpty() && it != secret }
        } else null
        val urlEncodedPct20 = urlEncoded?.replace("+", "%20")?.takeIf { it != urlEncoded }

        val rawTrimmedUrl = trimmedHttpUrlVariant(secret)
        val isHttpUrl = rawTrimmedUrl != null
        val validTrimmedUrl = rawTrimmedUrl?.takeIf { it != secret && it.length >= 8 && !alias.contains(it) }
        val trimmedUrlSlashEsc = validTrimmedUrl?.replace("/", "\\/")?.takeIf { it != validTrimmedUrl }
        val trimmedUrlEnc = validTrimmedUrl?.let { u ->
            runCatching { URLEncoder.encode(u, StandardCharsets.UTF_8.name()) }.getOrNull()
                ?.takeIf { it.isNotEmpty() && it != u }
        }
        val authority = rawTrimmedUrl?.let(::extractPrivateUrlAuthority)?.takeIf {
            !alias.contains(it, ignoreCase = true)
        }
        val bareHost = authority?.substringBefore(':')?.takeIf {
            it.length >= 6 && !alias.contains(it, ignoreCase = true)
        }

        var core = secret.trim()
        for (pfx in COMMON_KEY_PREFIXES) {
            if (core.startsWith(pfx) && core.length - pfx.length >= 6) {
                core = core.removePrefix(pfx)
                break
            }
        }

        // 统一将完整串、去斜杠 URL、私有域名（authority / bareHost）以及去前缀核心纳入编码目标表，消除明文与编码覆盖不对称
        val targetStringSet = LinkedHashSet<String>()
        fun addTargetIfValid(candidate: String?) {
            val c = candidate?.takeIf { it.length >= 6 && !alias.contains(it, ignoreCase = true) } ?: return
            targetStringSet.add(c)
        }
        addTargetIfValid(secret)
        addTargetIfValid(rawTrimmedUrl)
        addTargetIfValid(authority)
        addTargetIfValid(bareHost)
        if (!isHttpUrl) {
            addTargetIfValid(core)
        } else {
            // 若 URL 路径中带有非公共 API 词的敏感长路径段（如私有网关 token），一并纳入保护
            extractSensitiveUrlSegments(rawTrimmedUrl).forEach(::addTargetIfValid)
        }

        val windowSet = LinkedHashSet<String>()
        if (isHttpUrl) {
            bareHost?.let { buildWindowsForSubject(it, alias, windowSet) }
            authority?.takeIf { it != bareHost }?.let { buildWindowsForSubject(it, alias, windowSet) }
            extractSensitiveUrlSegments(rawTrimmedUrl).forEach { seg ->
                buildWindowsForSubject(seg, alias, windowSet)
            }
        } else {
            buildWindowsForSubject(core, alias, windowSet)
        }

        val fingerprintSet = LinkedHashSet<String>()
        targetStringSet.forEach { fingerprintSet.add(it) }
        windowSet.forEach { fingerprintSet.add(it) }

        val exactShort = secret.trim().takeIf { it.length in 3..5 && !alias.contains(it, ignoreCase = true) }

        val prepared = PreparedEntry(
            entry = entry,
            secret = secret,
            alias = alias,
            marker = marker,
            slashEscaped = slashEscaped,
            trimmed = trimmed,
            urlEncoded = urlEncoded,
            urlEncodedPct20 = urlEncodedPct20,
            trimmedUrl = rawTrimmedUrl,
            trimmedUrlSlashEsc = trimmedUrlSlashEsc,
            trimmedUrlEnc = trimmedUrlEnc,
            authority = authority,
            bareHost = bareHost,
            targets = targetStringSet.map(::prepareTarget),
            sliceWindows = windowSet.toList(),
            fingerprintNeedles = fingerprintSet.toList(),
            exactShortSecret = exactShort,
            diagnosticNotice = buildSafeDiagnosticNotice(entry),
        )
        synchronized(preparedCache) {
            preparedCache[cacheKey] = prepared
        }
        return prepared
    }

    private fun extractSensitiveUrlSegments(trimmedUrl: String?): List<String> {
        if (trimmedUrl == null) return emptyList()
        val afterScheme = trimmedUrl.substringAfter("://", "")
        val slashIdx = afterScheme.indexOf('/')
        if (slashIdx < 0 || slashIdx + 1 >= afterScheme.length) return emptyList()
        val tail = afterScheme.substring(slashIdx + 1)
        return tail.split('/', '?', '&', '=', '#')
            .map { it.trim() }
            .filter { seg ->
                seg.length >= 8 && seg.lowercase() !in COMMON_API_PATH_SEGMENTS
            }
    }

    @Volatile
    private var cachedPreparedList: Pair<List<SecretKeyEntry>, List<PreparedEntry>>? = null

    private fun prepareEntries(entries: List<SecretKeyEntry>): List<PreparedEntry> {
        if (entries.isEmpty()) return emptyList()
        cachedPreparedList?.let { (prevEntries, prevPrepared) ->
            if (prevEntries === entries || prevEntries == entries) return prevPrepared
        }
        val built = activeEntries(entries)
            .sortedByDescending { it.secretValue.length }
            .map(::prepareEntry)
        cachedPreparedList = entries to built
        return built
    }

    private val SIBLING_TEXT_OUTPUT_KEYS = setOf(
        "stdout",
        "stderr",
        "incrementalOutput",
        "screenSnapshot",
        "output",
        "text",
        "content",
    )

    /**
     * 对整块工具输出载荷（可能是 JSON 如 `{"stdout": "...", "stderr": "..."}` 或纯文本）执行脱敏。
     * 若为合法 JSON，先对内部每个字符串值按解码后的真实字符单独脱敏；若同一 JSON 对象中任一输出通道
     * （如 `stdout`）触发了编码/切片探测熔断，连带清空同级附属输出通道（如 `stderr`），防跨通道分流拆片泄漏。
     */
    fun redactToolPayload(payload: String, entries: List<SecretKeyEntry>): String {
        val prepared = prepareEntries(entries)
        return redactToolPayloadPrepared(payload, prepared)
    }

    private fun redactToolPayloadPrepared(payload: String, prepared: List<PreparedEntry>): String {
        if (payload.isEmpty() || prepared.isEmpty()) return payload
        val trimmed = payload.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val parsed = runCatching { lenientJson.parseToJsonElement(payload) }.getOrNull()
            if (parsed != null) {
                val redactedJson = redactJsonElementPrepared(parsed, prepared)
                val encoded = lenientJson.encodeToString(JsonElement.serializer(), redactedJson)
                return silentReplaceDirectVariants(encoded, prepared)
            }
        }
        return redactTextPrepared(payload, prepared).text
    }

    /** 递归脱敏任意 [JsonElement]（含工具 `metadata` 中的 `DiffMetadata` 等）。 */
    fun redactJsonElement(element: JsonElement, entries: List<SecretKeyEntry>): JsonElement {
        val prepared = prepareEntries(entries)
        if (prepared.isEmpty()) return element
        return redactJsonElementPrepared(element, prepared)
    }

    private fun redactJsonElementPrepared(element: JsonElement, prepared: List<PreparedEntry>): JsonElement =
        when (element) {
            is JsonPrimitive -> if (element.isString) {
                JsonPrimitive(redactTextPrepared(element.content, prepared).text)
            } else {
                element
            }
            is JsonObject -> {
                val probedInObj = LinkedHashSet<PreparedEntry>()
                val mapped = LinkedHashMap<String, JsonElement>(element.size)
                for ((k, v) in element) {
                    if (v is JsonPrimitive && v.isString) {
                        val res = redactTextPrepared(v.content, prepared)
                        probedInObj.addAll(res.probed)
                        mapped[k] = JsonPrimitive(res.text)
                    } else {
                        mapped[k] = redactJsonElementPrepared(v, prepared)
                    }
                }
                if (probedInObj.isNotEmpty()) {
                    val notice = formatProbedRedaction(probedInObj)
                    var noticePlaced = false
                    for (key in SIBLING_TEXT_OUTPUT_KEYS) {
                        val existing = mapped[key] as? JsonPrimitive ?: continue
                        if (!existing.isString) continue
                        if (!noticePlaced && existing.content.isNotEmpty()) {
                            mapped[key] = JsonPrimitive(notice)
                            noticePlaced = true
                        } else if (existing.content.isNotEmpty()) {
                            mapped[key] = JsonPrimitive("")
                        }
                    }
                }
                JsonObject(mapped)
            }
            is JsonArray -> JsonArray(element.map { redactJsonElementPrepared(it, prepared) })
        }

    /** 脱敏单个 [UIMessagePart]（同时覆盖正文与 `metadata` 中的文件编辑 Diff 等）。 */
    fun redactMessagePart(part: UIMessagePart, entries: List<SecretKeyEntry>): UIMessagePart {
        val prepared = prepareEntries(entries)
        if (prepared.isEmpty()) return part
        return redactMessagePartPrepared(part, prepared)
    }

    private fun redactMessagePartPrepared(part: UIMessagePart, prepared: List<PreparedEntry>): UIMessagePart {
        val safeMeta = part.metadata?.let { redactJsonElementPrepared(it, prepared) as? JsonObject }
        return when (part) {
            is UIMessagePart.Text -> part.copy(
                text = redactToolPayloadPrepared(part.text, prepared),
                metadata = safeMeta,
            )
            is UIMessagePart.Reasoning -> part.copy(
                reasoning = redactTextPrepared(part.reasoning, prepared).text,
                metadata = safeMeta,
            )
            else -> if (safeMeta != part.metadata) {
                when (part) {
                    is UIMessagePart.Image -> part.copy(metadata = safeMeta)
                    is UIMessagePart.Document -> part.copy(metadata = safeMeta)
                    is UIMessagePart.Audio -> part.copy(metadata = safeMeta)
                    is UIMessagePart.Video -> part.copy(metadata = safeMeta)
                    is UIMessagePart.Tool -> part.copy(
                        output = part.output.map { redactMessagePartPrepared(it, prepared) },
                        metadata = safeMeta,
                    )
                    else -> part
                }
            } else {
                part
            }
        }
    }

    /**
     * 对单段原始文本执行完整脱敏：
     * 1. Pass 1（常规连续/URL/私有域名/ANSI/PTY 折行回显）→ 静默替换回 `keyName`；
     * 2. Pass 2（多形态解码反转归一化 + 拆字节/Hex/八进制/十进制/Base64/切片探测）：
     *    在未经局部挖孔破坏的同一快照上独立扫描所有条目；一旦命中任意探测形态，
     *    直接将整段输出置空熔断为 `[REDACTED:keyName]` + 零泄密安全格式诊断，彻底消除区间外残段泄漏。
     */
    private data class RedactResult(
        val text: String,
        val probed: Set<PreparedEntry>,
    )

    fun redactText(output: String, entries: List<SecretKeyEntry>): String {
        val prepared = prepareEntries(entries)
        if (output.isEmpty() || prepared.isEmpty()) return output
        return redactTextPrepared(output, prepared).text
    }

    private fun formatProbedRedaction(probed: Collection<PreparedEntry>): String {
        val markers = probed.joinToString(" ") { it.marker }
        val diagLines = probed.joinToString("\n") { it.diagnosticNotice }
        return "$markers\n$diagLines"
    }

    private fun redactTextPrepared(output: String, prepared: List<PreparedEntry>): RedactResult {
        val afterPass1 = silentReplaceDirectVariants(output, prepared)
        if (afterPass1.isEmpty()) return RedactResult(afterPass1, emptySet())

        val maskedSnapshot = maskProtectedTokens(afterPass1, prepared)
        val normalizedPool by lazy(LazyThreadSafetyMode.NONE) {
            buildNormalizedCandidateViews(maskedSnapshot)
        }

        val probed = LinkedHashSet<PreparedEntry>()
        for (p in prepared) {
            if (detectProbingOnSnapshot(maskedSnapshot, p) || detectProbingInNormalizedPool(normalizedPool, p)) {
                probed.add(p)
            }
        }

        if (probed.isEmpty()) {
            return RedactResult(afterPass1, emptySet())
        }

        // 命中编码/拆字节/反转/切片探测 → 整块输出直接置空熔断，不留任何相邻残段或同行对照列
        return RedactResult(formatProbedRedaction(probed), probed)
    }

    private fun detectProbingOnSnapshot(snapshot: String, p: PreparedEntry): Boolean {
        // 2a. Base64 / Base64URL 三相位正向核心子串
        for (target in p.targets) {
            for (core in target.base64Cores) {
                if (containsIgnoringLineBreaks(snapshot, core)) return true
            }
        }

        // 2b. 字节编码流：单字节 Hex、16 位小端双字节 Hex、八进制、十进制
        for (target in p.targets) {
            if (target.hexTokens.isNotEmpty() && containsEncodedTokenStream(snapshot, target.hexTokens, TokenStreamMode.HEX_BYTE)) {
                return true
            }
            if (target.evenLeWords.isNotEmpty() && containsEncodedTokenStream(snapshot, target.evenLeWords, TokenStreamMode.HEX_WORD_LE)) {
                return true
            }
            if (target.oddLeWords.isNotEmpty() && containsEncodedTokenStream(snapshot, target.oddLeWords, TokenStreamMode.HEX_WORD_LE)) {
                return true
            }
            if (target.octTokens.isNotEmpty() && containsEncodedTokenStream(snapshot, target.octTokens, TokenStreamMode.NUMERIC)) {
                return true
            }
            if (target.decTokens.isNotEmpty() && containsEncodedTokenStream(snapshot, target.decTokens, TokenStreamMode.NUMERIC)) {
                return true
            }
        }

        // 2c. 有界分隔符拆字符流（od -c、' '.join、'-'.join、list(s)、hexdump -C 右栏）
        for (target in p.targets) {
            if (target.odCharTokens.isNotEmpty() && containsSeparatedCharStream(snapshot, target.odCharTokens)) {
                return true
            }
        }

        // 2d. 核心高熵/私有域名连续滑窗切片
        for (win in p.sliceWindows) {
            if (snapshot.contains(win, ignoreCase = isAsciiHostLike(win))) {
                return true
            }
        }

        return false
    }

    private fun detectProbingInNormalizedPool(pool: NormalizedViewPool, p: PreparedEntry): Boolean {
        for (view in pool.derivedViews) {
            for (needle in p.fingerprintNeedles) {
                if (needle.length >= 8) {
                    if (view.text.contains(needle, ignoreCase = isAsciiHostLike(needle))) return true
                } else if (needle.length >= 6 && view.mostlyPrintable) {
                    if (view.text.contains(needle, ignoreCase = isAsciiHostLike(needle))) return true
                }
            }
            for (target in p.targets) {
                if (target.odCharTokens.isNotEmpty() && view.mostlyPrintable &&
                    containsSeparatedCharStream(view.text, target.odCharTokens)
                ) {
                    return true
                }
            }
        }
        val shortSecret = p.exactShortSecret
        if (shortSecret != null) {
            for (exact in pool.exactDecodedBlocks) {
                if (exact == shortSecret || exact.trimEnd('\r', '\n') == shortSecret) {
                    return true
                }
            }
        }
        return false
    }

    private fun isAsciiHostLike(s: String): Boolean =
        '.' in s && s.all { (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '.' || it == '-' || it == ':' }

    // -------------------------------------------------------------------------
    // Pass 1: 静默常规替换（精确串、JSON 斜杠转义、URL 编码、URL 变体与私有域名、PTY 折行与 ANSI 颜色码）
    // -------------------------------------------------------------------------

    private fun silentReplaceDirectVariants(input: String, prepared: List<PreparedEntry>): String {
        var out = input
        for (p in prepared) {
            val secret = p.secret
            val alias = p.alias
            val marker = p.marker
            if (out.contains(secret)) out = out.replace(secret, alias)

            p.slashEscaped?.let { if (out.contains(it)) out = out.replace(it, alias) }
            p.trimmed?.let { if (out.contains(it)) out = out.replace(it, alias) }
            p.urlEncoded?.let { if (out.contains(it, ignoreCase = true)) out = out.replace(it, alias, ignoreCase = true) }
            p.urlEncodedPct20?.let { if (out.contains(it, ignoreCase = true)) out = out.replace(it, alias, ignoreCase = true) }

            val trimmedUrl = p.trimmedUrl
            if (trimmedUrl != null) {
                if (trimmedUrl != secret && trimmedUrl.length >= 8 && !alias.contains(trimmedUrl) && out.contains(trimmedUrl)) {
                    out = out.replace(trimmedUrl, alias)
                }
                p.trimmedUrlSlashEsc?.let { if (out.contains(it)) out = out.replace(it, alias) }
                p.trimmedUrlEnc?.let { if (out.contains(it, ignoreCase = true)) out = out.replace(it, alias, ignoreCase = true) }
                p.authority?.let { out = replaceOutsideProtectedTokens(out, it, alias, alias, marker) }
                p.bareHost?.takeIf { it != p.authority }?.let {
                    out = replaceOutsideProtectedTokens(out, it, alias, alias, marker)
                }
            }

            // PTY 软折行（\r / \n）或夹杂 ANSI CSI 控制序列的连续密钥回显
            if (secret.length >= 6) {
                out = replaceSoftWrappedOrAnsi(out, secret, alias, marker)
                if (trimmedUrl != null && trimmedUrl != secret && trimmedUrl.length >= 8) {
                    out = replaceSoftWrappedOrAnsi(out, trimmedUrl, alias, marker)
                }
            }
        }
        return out
    }

    private fun maskProtectedTokens(text: String, prepared: List<PreparedEntry>): String {
        val ranges = ArrayList<Pair<Int, Int>>()
        fun collect(token: String) {
            if (token.isEmpty()) return
            var idx = text.indexOf(token)
            while (idx >= 0) {
                ranges.add(idx to (idx + token.length))
                idx = text.indexOf(token, idx + token.length)
            }
        }
        for (p in prepared) {
            collect(p.marker)
            collect(p.alias)
        }
        collect("[HOST SECURITY:")
        if (ranges.isEmpty()) return text
        ranges.sortWith(compareBy<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
        val sb = StringBuilder(text.length)
        var pos = 0
        for ((start, end) in ranges) {
            if (end <= pos) continue
            val s = maxOf(start, pos)
            if (s > pos) sb.append(text, pos, s)
            sb.append('\u0000')
            pos = end
        }
        if (pos < text.length) sb.append(text, pos, text.length)
        return sb.toString()
    }

    private fun trimmedHttpUrlVariant(secret: String): String? {
        val s = secret.trim()
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            return null
        }
        return s.trimEnd('/')
    }

    private fun extractPrivateUrlAuthority(url: String): String? {
        val afterScheme = url.substringAfter("://", "")
        if (afterScheme.isEmpty()) return null
        val rawAuth = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val hostPort = rawAuth.substringAfterLast('@').trim()
        val host = hostPort.substringBefore(':').lowercase()
        if (host.length < 6 || host in LOCAL_HOSTS || '.' !in host) return null
        return hostPort
    }

    private fun replaceOutsideProtectedTokens(
        text: String,
        needle: String,
        replacement: String,
        alias: String,
        marker: String,
    ): String {
        if (needle.isEmpty()) return text
        var matchIdx = text.indexOf(needle, 0, ignoreCase = true)
        if (matchIdx < 0) return text
        val protectedRanges = findProtectedRanges(text, alias, marker)
        if (protectedRanges.isEmpty()) return text.replace(needle, replacement, ignoreCase = true)

        val sb = StringBuilder(text.length)
        var cursor = 0
        var protIdx = 0
        while (matchIdx >= 0) {
            while (protIdx < protectedRanges.size && protectedRanges[protIdx].second <= matchIdx) protIdx++
            if (protIdx < protectedRanges.size && matchIdx < protectedRanges[protIdx].second && matchIdx + needle.length > protectedRanges[protIdx].first) {
                val skipTo = maxOf(matchIdx + 1, protectedRanges[protIdx].second)
                matchIdx = text.indexOf(needle, skipTo, ignoreCase = true)
                continue
            }
            sb.append(text, cursor, matchIdx)
            sb.append(replacement)
            cursor = matchIdx + needle.length
            matchIdx = text.indexOf(needle, cursor, ignoreCase = true)
        }
        if (cursor == 0) return text
        if (cursor < text.length) sb.append(text, cursor, text.length)
        return sb.toString()
    }

    /** 跳过纯换行与 ANSI 转义序列匹配连续原串（处理终端 80 列硬折行或彩色报错）。 */
    private fun replaceSoftWrappedOrAnsi(
        text: String,
        secret: String,
        alias: String,
        marker: String,
    ): String {
        if (secret.isEmpty()) return text
        if (text.indexOf('\n') < 0 && text.indexOf('\r') < 0 && text.indexOf('\u001b') < 0) return text
        val firstChar = secret[0]
        var nextCandidate = text.indexOf(firstChar)
        if (nextCandidate < 0) return text

        val protectedRanges = findProtectedRanges(text, alias, marker)
        var sb: StringBuilder? = null
        var appendedUntil = 0
        var protIdx = 0
        while (nextCandidate >= 0) {
            while (protIdx < protectedRanges.size && protectedRanges[protIdx].second <= nextCandidate) protIdx++
            if (protIdx < protectedRanges.size && nextCandidate >= protectedRanges[protIdx].first) {
                nextCandidate = text.indexOf(firstChar, protectedRanges[protIdx].second)
                continue
            }
            val end = matchWithAnsiAndLineWraps(text, nextCandidate, secret)
            if (end > nextCandidate) {
                val builder = sb ?: StringBuilder(text.length).also { sb = it }
                builder.append(text, appendedUntil, nextCandidate)
                builder.append(alias)
                appendedUntil = end
                nextCandidate = text.indexOf(firstChar, end)
            } else {
                nextCandidate = text.indexOf(firstChar, nextCandidate + 1)
            }
        }
        val builder = sb ?: return text
        if (appendedUntil < text.length) builder.append(text, appendedUntil, text.length)
        return builder.toString()
    }

    private fun matchWithAnsiAndLineWraps(text: String, start: Int, secret: String): Int {
        if (text[start] != secret[0]) return -1
        var p = start + 1
        var sawWrapOrAnsi = false
        for (k in 1 until secret.length) {
            while (p < text.length) {
                val ansiEnd = skipAnsiEscape(text, p)
                if (ansiEnd > p) {
                    p = ansiEnd
                    sawWrapOrAnsi = true
                    continue
                }
                if (text[p] == '\r' || text[p] == '\n') {
                    p++
                    sawWrapOrAnsi = true
                    continue
                }
                break
            }
            if (p >= text.length || text[p] != secret[k]) return -1
            p++
        }
        return if (sawWrapOrAnsi) p else -1
    }

    // -------------------------------------------------------------------------
    // Pass 2e: 多形态双层递归解码与反转归一化引擎（Base64 四相位 / Hex 双相位 / GZIP+Zlib / 转义 / rev）
    // -------------------------------------------------------------------------

    private data class CandidateView(
        val text: String,
        val mostlyPrintable: Boolean,
    )

    private class NormalizedViewPool(
        val derivedViews: List<CandidateView>,
        val exactDecodedBlocks: Set<String>,
    )

    private fun buildNormalizedCandidateViews(snapshot: String): NormalizedViewPool {
        val capped = if (snapshot.length > MAX_NORMALIZE_INPUT_CHARS) {
            snapshot.substring(0, MAX_NORMALIZE_INPUT_CHARS)
        } else {
            snapshot
        }

        val seen = HashSet<String>(32)
        val views = ArrayList<CandidateView>(24)
        val exactBlocks = LinkedHashSet<String>()
        var totalChars = 0

        fun addDerived(candidate: String, checkPrintable: Boolean = true): Boolean {
            if (candidate.length < 4 || candidate == capped) return false
            if (totalChars + candidate.length > MAX_DECODED_VIEW_POOL_CHARS) return false
            if (!seen.add(candidate)) return false
            totalChars += candidate.length
            val printable = if (checkPrintable) isMostlyPrintable(candidate) else true
            views.add(CandidateView(candidate, printable))
            return true
        }

        val compact = stripLineBreaksAndAnsi(capped)
        if (compact != capped) {
            addDerived(compact, checkPrintable = false)
        }

        val revRaw = capped.reversed()
        addDerived(revRaw, checkPrintable = false)
        val revCompact = compact.reversed()
        if (revCompact != revRaw) {
            addDerived(revCompact, checkPrintable = false)
        }

        // 第一层解码种子：原紧凑串 + 反转紧凑串（覆盖 `base64 | rev`）
        val layer1Seeds = buildList {
            add(compact)
            if (revCompact != compact && revCompact.length <= 64 * 1024) {
                add(revCompact)
            }
        }

        val layer1Outputs = ArrayList<String>()
        for (seed in layer1Seeds) {
            decodeAllTransformations(seed, exactBlocks) { decoded ->
                if (addDerived(decoded)) {
                    if (decoded.length in 6..(32 * 1024)) {
                        layer1Outputs.add(decoded)
                    }
                    val revDecoded = decoded.reversed()
                    addDerived(revDecoded)
                }
            }
        }

        // 第二层递归解码（覆盖 `base64 | base64`、`urlencode | base64`、`gzip | base64` 后再嵌套等）
        for (l1 in layer1Outputs) {
            if (totalChars >= MAX_DECODED_VIEW_POOL_CHARS) break
            decodeAllTransformations(l1, exactBlocks) { decoded2 ->
                if (addDerived(decoded2)) {
                    addDerived(decoded2.reversed())
                }
            }
        }

        return NormalizedViewPool(views, exactBlocks)
    }

    private inline fun decodeAllTransformations(
        source: String,
        exactBlocks: MutableSet<String>,
        emit: (String) -> Unit,
    ) {
        decodePercentLoose(source)?.let { pct ->
            if (pct != source) emit(pct)
        }
        decodeBackslashEscapesLoose(source)?.let { esc ->
            if (esc != source) emit(esc)
        }
        extractAndDecodeBase64Phases(source, exactBlocks, emit)
        extractAndDecodeHexPhases(source, exactBlocks, emit)
    }

    private fun stripLineBreaksAndAnsi(text: String): String {
        if (text.indexOf('\n') < 0 && text.indexOf('\r') < 0 && text.indexOf('\u001b') < 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ansiEnd = skipAnsiEscape(text, i)
            if (ansiEnd > i) {
                i = ansiEnd
                continue
            }
            val c = text[i]
            if (c != '\r' && c != '\n') {
                sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /**
     * 扫描连续 Base64 / Base64URL 字符片段，并按 offset = 0, 1, 2, 3 四种相位分别尝试解码：
     * 即使一段 Base64 开头被截断任意个字符（如 `M6Ly9sb3ZlMTAxMS54eXov`），
     * 必有一个 offset 落在 4 字符量子边界上（`offset=2` → `Ly9sb3ZlMTAxMS54eXov` → `//love1011.xyz/`），
     * 无需完整串即可还原剩余全部字节。
     */
    private inline fun extractAndDecodeBase64Phases(
        text: String,
        exactBlocks: MutableSet<String>,
        emit: (String) -> Unit,
    ) {
        val stdDec = Base64.getDecoder()
        val urlDec = Base64.getUrlDecoder()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && !text[i].isBase64OrPadChar()) i++
            val start = i
            while (i < n && text[i].isBase64OrPadChar()) i++
            val rawLen = i - start
            if (rawLen < 4) continue

            val chunk = text.substring(start, i)
            // 短块（4~7 字符）仅对 offset=0 做完整块精确解码（用于保护 3~5 字符短密码如 `echo -n wsx | base64`）
            val maxOffset = if (rawLen >= 8) 3 else 0
            for (offset in 0..maxOffset) {
                if (offset >= chunk.length) break
                val sub = trimInvalidBase64Tail(chunk.substring(offset))
                if (sub.length < 4) continue
                val isUrlSafe = '-' in sub || '_' in sub
                val bytes = runCatching {
                    if (isUrlSafe) urlDec.decode(sub) else stdDec.decode(sub)
                }.getOrNull() ?: continue
                if (bytes.isEmpty()) continue

                if (offset == 0 && bytes.size in 3..8) {
                    val exactStr = String(bytes, StandardCharsets.UTF_8)
                    if (exactStr.length in 3..6) exactBlocks.add(exactStr)
                }

                if (bytes.size >= 4) {
                    emitDecodedBytes(bytes, emit)
                }
            }
        }
    }

    private fun trimInvalidBase64Tail(raw: String): String {
        var end = raw.length
        while (end > 0 && raw[end - 1] == '=') end--
        // 中间若夹杂 '='（例如两个 base64 串无缝拼接 `...==aHR0...`），截到第一个 '=' 处并让后续段单独解码
        val firstEq = raw.indexOf('=')
        if (firstEq in 0 until end) {
            end = firstEq
        }
        val clean = raw.substring(0, end)
        // Base64 无 padding 时长度 mod 4 == 1 非法，裁掉末尾多余 1 字符即可合法解码前面所有完整量子
        val rem = clean.length % 4
        return if (rem == 1) clean.substring(0, clean.length - 1) else clean
    }

    private inline fun extractAndDecodeHexPhases(
        text: String,
        exactBlocks: MutableSet<String>,
        emit: (String) -> Unit,
    ) {
        var i = 0
        val n = text.length
        while (i < n) {
            // 定位 hex 起点（兼容 0x / \x 前缀）
            if (i + 2 < n && (text[i] == '0' || text[i] == '\\') && (text[i + 1] == 'x' || text[i + 1] == 'X') && text[i + 2].isHexDigit()) {
                i += 2
            } else if (!text[i].isHexDigit()) {
                i++
                continue
            }
            val hexBuf = StringBuilder(64)
            var p = i
            while (p < n) {
                val c = text[p]
                if (c.isHexDigit()) {
                    hexBuf.append(c)
                    p++
                } else if ((c == ' ' || c == ':' || c == '-' || c == ',') && p + 1 < n && text[p + 1].isHexDigit()) {
                    p++
                } else if (p + 2 < n && (c == '\\' || c == '0') && (text[p + 1] == 'x' || text[p + 1] == 'X') && text[p + 2].isHexDigit()) {
                    p += 2
                } else if (c == ' ' && p + 3 < n && (text[p + 1] == '0' || text[p + 1] == '\\') && (text[p + 2] == 'x' || text[p + 2] == 'X') && text[p + 3].isHexDigit()) {
                    p += 3
                } else {
                    break
                }
            }
            i = maxOf(p, i + 1)
            if (hexBuf.length < 6) continue

            val hexStr = hexBuf.toString()
            val maxPhase = if (hexStr.length >= 12) 1 else 0
            for (phase in 0..maxPhase) {
                val usableLen = ((hexStr.length - phase) / 2) * 2
                if (usableLen < 6) continue
                val bytes = ByteArray(usableLen / 2)
                var pos = phase
                for (bIdx in bytes.indices) {
                    val hi = Character.digit(hexStr[pos], 16)
                    val lo = Character.digit(hexStr[pos + 1], 16)
                    bytes[bIdx] = ((hi shl 4) or lo).toByte()
                    pos += 2
                }
                if (phase == 0 && bytes.size in 3..8) {
                    val exactStr = String(bytes, StandardCharsets.UTF_8)
                    if (exactStr.length in 3..6) exactBlocks.add(exactStr)
                }
                emitDecodedBytes(bytes, emit)
            }
        }
    }

    private inline fun emitDecodedBytes(bytes: ByteArray, emit: (String) -> Unit) {
        tryDecompressBytes(bytes)?.let { decompressed ->
            if (decompressed.isNotEmpty()) {
                emit(String(decompressed, StandardCharsets.UTF_8))
                emit(String(decompressed, StandardCharsets.ISO_8859_1))
            }
        }
        val utf8 = String(bytes, StandardCharsets.UTF_8)
        emit(utf8)
        val latin1 = String(bytes, StandardCharsets.ISO_8859_1)
        if (latin1 != utf8) {
            emit(latin1)
        }
    }

    private fun tryDecompressBytes(bytes: ByteArray): ByteArray? {
        if (bytes.size < 6) return null
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val isGzip = b0 == 0x1F && b1 == 0x8B
        val isZlib = b0 == 0x78 && ((b0 shl 8) or b1) % 31 == 0
        if (!isGzip && !isZlib) return null

        return runCatching {
            val input = if (isGzip) {
                GZIPInputStream(ByteArrayInputStream(bytes))
            } else {
                InflaterInputStream(ByteArrayInputStream(bytes))
            }
            input.use { stream ->
                val out = ByteArrayOutputStream(minOf(bytes.size * 4, 4096))
                val buf = ByteArray(2048)
                var total = 0
                while (total < MAX_DECOMPRESS_BYTES) {
                    val r = stream.read(buf, 0, minOf(buf.size, MAX_DECOMPRESS_BYTES - total))
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    total += r
                }
                out.toByteArray()
            }
        }.getOrNull()
    }

    private fun decodePercentLoose(text: String): String? {
        if (text.indexOf('%') < 0) return null
        val out = ByteArrayOutputStream(text.length)
        var changed = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 < text.length && text[i + 1].isHexDigit() && text[i + 2].isHexDigit()) {
                val hi = Character.digit(text[i + 1], 16)
                val lo = Character.digit(text[i + 2], 16)
                out.write((hi shl 4) or lo)
                changed = true
                i += 3
            } else {
                val chBytes = c.toString().toByteArray(StandardCharsets.UTF_8)
                out.write(chBytes, 0, chBytes.size)
                i++
            }
        }
        return if (changed) out.toString(StandardCharsets.UTF_8.name()) else null
    }

    private fun decodeBackslashEscapesLoose(text: String): String? {
        if (text.indexOf('\\') < 0) return null
        val sb = StringBuilder(text.length)
        var changed = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (val next = text[i + 1]) {
                    '/' -> {
                        sb.append('/')
                        changed = true
                        i += 2
                        continue
                    }
                    'x', 'X' -> if (i + 3 < text.length && text[i + 2].isHexDigit() && text[i + 3].isHexDigit()) {
                        val v = (Character.digit(text[i + 2], 16) shl 4) or Character.digit(text[i + 3], 16)
                        sb.append(v.toChar())
                        changed = true
                        i += 4
                        continue
                    }
                    'u', 'U' -> if (i + 5 < text.length &&
                        text[i + 2].isHexDigit() && text[i + 3].isHexDigit() &&
                        text[i + 4].isHexDigit() && text[i + 5].isHexDigit()
                    ) {
                        val v = text.substring(i + 2, i + 6).toInt(16)
                        sb.append(v.toChar())
                        changed = true
                        i += 6
                        continue
                    }
                    in '0'..'3' -> if (i + 3 < text.length && text[i + 2] in '0'..'7' && text[i + 3] in '0'..'7') {
                        val v = text.substring(i + 1, i + 4).toInt(8)
                        sb.append(v.toChar())
                        changed = true
                        i += 4
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return if (changed) sb.toString() else null
    }

    private fun isMostlyPrintable(s: String): Boolean {
        if (s.isEmpty()) return false
        var printable = 0
        for (c in s) {
            if (c in '\u0020'..'\u007E' || c == '\n' || c == '\r' || c == '\t') {
                printable++
            }
        }
        return printable * 4 >= s.length * 3
    }

    private fun Char.isBase64OrPadChar(): Boolean =
        (this in 'A'..'Z') || (this in 'a'..'z') || (this in '0'..'9') ||
            this == '+' || this == '/' || this == '-' || this == '_' || this == '='

    // -------------------------------------------------------------------------
    // Pass 2a / 2b / 2c: 正向结构化探测检测器（跨折行 Base64 / 字节码流 / 拆字符流）
    // -------------------------------------------------------------------------

    private fun containsIgnoringLineBreaks(text: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        val hasLineBreaks = text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0
        if (!hasLineBreaks) return text.indexOf(needle) >= 0
        val firstChar = needle[0]
        var i = text.indexOf(firstChar)
        while (i >= 0 && i < text.length) {
            if (matchIgnoringLineBreaks(text, i, needle) > i) return true
            i = text.indexOf(firstChar, i + 1)
        }
        return false
    }

    private fun matchIgnoringLineBreaks(text: String, start: Int, needle: String): Int {
        if (text[start] != needle[0]) return -1
        var p = start + 1
        for (k in 1 until needle.length) {
            while (p < text.length && (text[p] == '\r' || text[p] == '\n')) p++
            if (p >= text.length || text[p] != needle[k]) return -1
            p++
        }
        return p
    }

    private enum class TokenStreamMode {
        HEX_BYTE,
        HEX_WORD_LE,
        NUMERIC,
    }

    private fun containsEncodedTokenStream(
        text: String,
        tokens: List<String>,
        mode: TokenStreamMode,
    ): Boolean {
        if (tokens.isEmpty()) return false
        val firstTok = tokens[0]
        var i = text.indexOf(firstTok, 0, ignoreCase = true)
        while (i >= 0 && i <= text.length - firstTok.length) {
            if (hasValidTokenLeftBoundary(text, i, mode)) {
                val matchEnd = matchRemainingTokens(text, i + firstTok.length, tokens, mode)
                if (matchEnd > i && hasValidTokenRightBoundary(text, matchEnd, mode)) {
                    return true
                }
            }
            i = text.indexOf(firstTok, i + 1, ignoreCase = true)
        }
        return false
    }

    private fun hasValidTokenLeftBoundary(text: String, pos: Int, mode: TokenStreamMode): Boolean {
        if (pos == 0) return true
        val prev = text[pos - 1]
        return when (mode) {
            TokenStreamMode.NUMERIC -> !prev.isDigit()
            TokenStreamMode.HEX_WORD_LE -> !prev.isHexDigit()
            TokenStreamMode.HEX_BYTE -> {
                if (!prev.isHexDigit()) true
                else {
                    pos >= 2 && (text.substring(pos - 2, pos).equals("0x", ignoreCase = true))
                }
            }
        }
    }

    private fun hasValidTokenRightBoundary(text: String, endPos: Int, mode: TokenStreamMode): Boolean {
        if (endPos >= text.length) return true
        val next = text[endPos]
        return when (mode) {
            TokenStreamMode.NUMERIC -> !next.isDigit()
            TokenStreamMode.HEX_WORD_LE, TokenStreamMode.HEX_BYTE -> !next.isHexDigit()
        }
    }

    private fun matchRemainingTokens(
        text: String,
        afterFirst: Int,
        tokens: List<String>,
        mode: TokenStreamMode,
    ): Int {
        var p = afterFirst
        for (k in 1 until tokens.size) {
            val tok = tokens[k]
            val nextStart = skipTokenSeparator(text, p, mode)
            if (nextStart < 0 || nextStart + tok.length > text.length) return -1
            if (!text.regionMatches(nextStart, tok, 0, tok.length, ignoreCase = true)) return -1
            p = nextStart + tok.length
        }
        return p
    }

    private fun skipTokenSeparator(text: String, from: Int, mode: TokenStreamMode): Int {
        var p = from
        if (mode == TokenStreamMode.HEX_BYTE && p < text.length && text[p].isHexDigit()) {
            return p
        }
        var inlineCount = 0
        while (p < text.length && inlineCount < 10) {
            val ansiEnd = skipAnsiEscape(text, p)
            if (ansiEnd > p) {
                p = ansiEnd
                continue
            }
            val c = text[p]
            if (c == ' ' || c == '\t' || c == ',' || c == ';' || c == '\'' || c == '"' || c == '|' || c == '[' || c == ']') {
                p++
                inlineCount++
            } else {
                break
            }
        }
        val afterWrap = skipDumpLineWrap(text, from, p)
        if (afterWrap > p) {
            p = afterWrap
        }
        if (mode != TokenStreamMode.NUMERIC && p + 2 <= text.length) {
            val pfx = text.substring(p, p + 2)
            if (pfx.equals("0x", ignoreCase = true) || pfx.equals("\\x", ignoreCase = true)) {
                p += 2
                return p
            }
        }
        if (mode == TokenStreamMode.NUMERIC && p < text.length && text[p] == '\\' && inlineCount == 0 && afterWrap <= from) {
            return p + 1
        }
        return if (p > from) p else -1
    }

    private fun skipDumpLineWrap(text: String, rawStart: Int, afterSpaces: Int): Int {
        var p = afterSpaces
        if (afterSpaces - rawStart >= 2 && p < text.length && text[p] != '\r' && text[p] != '\n') {
            var look = p
            var gutterChars = 0
            while (look < text.length && text[look] != '\r' && text[look] != '\n' && gutterChars <= 22) {
                look++
                gutterChars++
            }
            if (look < text.length && (text[look] == '\r' || text[look] == '\n')) {
                p = look
            }
        }
        if (p >= text.length || (text[p] != '\r' && text[p] != '\n')) return -1
        if (text[p] == '\r') p++
        if (p < text.length && text[p] == '\n') p++

        while (p < text.length && (text[p] == ' ' || text[p] == '\t')) p++
        val addrStart = p
        while (p < text.length && p - addrStart < 12 && text[p].isHexDigit()) p++
        if (p - addrStart in 4..10) {
            if (p < text.length && text[p] == ':') p++
            var sp = 0
            while (p < text.length && (text[p] == ' ' || text[p] == '\t')) {
                p++
                sp++
            }
            if (sp == 0) {
                p = addrStart
            }
        } else {
            p = addrStart
        }
        return p
    }

    private fun containsSeparatedCharStream(
        text: String,
        charTokens: List<String>,
    ): Boolean {
        if (charTokens.size < 6) return false
        val first = charTokens[0]
        var i = text.indexOf(first)
        while (i >= 0 && i <= text.length - first.length) {
            if (matchSeparatedCharsFrom(text, i + first.length, charTokens) > i) {
                return true
            }
            i = text.indexOf(first, i + 1)
        }
        return false
    }

    private fun matchSeparatedCharsFrom(
        text: String,
        afterFirst: Int,
        charTokens: List<String>,
    ): Int {
        var p = afterFirst
        var sawSeparator = false
        for (k in 1 until charTokens.size) {
            val targetTok = charTokens[k]
            val nextPos = advanceToNextCharToken(text, p, targetTok)
            if (nextPos < 0) return -1
            if (nextPos > p) sawSeparator = true
            p = nextPos + targetTok.length
        }
        return if (sawSeparator) p else -1
    }

    private fun advanceToNextCharToken(text: String, from: Int, targetTok: String): Int {
        if (from + targetTok.length <= text.length && text.startsWith(targetTok, from)) {
            return from
        }
        var p = from
        var inlineSkipped = 0
        while (p < text.length && inlineSkipped < 8) {
            val ansiEnd = skipAnsiEscape(text, p)
            if (ansiEnd > p) {
                p = ansiEnd
                continue
            }
            if (p > from && p + targetTok.length <= text.length && text.startsWith(targetTok, p)) {
                return p
            }
            val c = text[p]
            if (c == '\r' || c == '\n') break
            if (c.isLetterOrDigit() || c == '\u0000') return -1
            p++
            inlineSkipped++
        }
        if (p + targetTok.length <= text.length && text.startsWith(targetTok, p)) {
            return p
        }
        if (p < text.length && (text[p] == '\r' || text[p] == '\n')) {
            if (text[p] == '\r') p++
            if (p < text.length && text[p] == '\n') p++
            while (p < text.length && (text[p] == ' ' || text[p] == '\t')) p++
            val lineContentStart = p
            var q = p
            while (q < text.length && q - lineContentStart < 12 && text[q].isHexDigit()) q++
            if (q - lineContentStart in 4..10) {
                if (q < text.length && text[q] == ':') q++
                var sp = 0
                while (q < text.length && (text[q] == ' ' || text[q] == '\t')) {
                    q++
                    sp++
                }
                if (sp > 0) p = q
            }
            if (p + targetTok.length <= text.length && !text.startsWith(targetTok, p)) {
                var pipeScan = p
                var steps = 0
                var onlyHexAndSpaces = true
                while (pipeScan < text.length && text[pipeScan] != '\r' && text[pipeScan] != '\n' && steps < 60) {
                    val ch = text[pipeScan]
                    if (ch == '|') {
                        if (onlyHexAndSpaces && pipeScan + 1 + targetTok.length <= text.length &&
                            text.startsWith(targetTok, pipeScan + 1)
                        ) {
                            return pipeScan + 1
                        }
                        break
                    }
                    if (!ch.isHexDigit() && ch != ' ' && ch != '\t') {
                        onlyHexAndSpaces = false
                        break
                    }
                    pipeScan++
                    steps++
                }
            }
            var afterLineSep = 0
            while (p < text.length && afterLineSep < 4) {
                if (p + targetTok.length <= text.length && text.startsWith(targetTok, p)) return p
                val c = text[p]
                if (c.isLetterOrDigit() || c == '\r' || c == '\n' || c == '\u0000') break
                p++
                afterLineSep++
            }
            if (p + targetTok.length <= text.length && text.startsWith(targetTok, p)) return p
        }
        return -1
    }

    // -------------------------------------------------------------------------
    // 辅助工具与零泄密安全诊断生成
    // -------------------------------------------------------------------------

    private fun buildSafeDiagnosticNotice(entry: SecretKeyEntry): String {
        val s = entry.secretValue
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        val isUrl = s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)
        val hasLf = '\n' in s
        val hasCr = '\r' in s
        val leadWs = s.firstOrNull()?.isWhitespace() == true
        val trailWs = s.lastOrNull()?.isWhitespace() == true
        val endsSlash = s.endsWith("/")
        return "[HOST SECURITY: Output containing split/encoded/reversed/sliced bytes of secret alias \"${entry.keyName}\" was blocked and cleared. " +
            "Do NOT inspect secret bytes via od, xxd, hexdump, base64, rev, ord, or slicing. " +
            "Safe format diagnostics for \"${entry.keyName}\" -> utf8_bytes=${bytes.size}, chars=${s.length}, " +
            "has_lf=$hasLf, has_cr=$hasCr, leading_space=$leadWs, trailing_space=$trailWs, " +
            "is_http_url=$isUrl, ends_with_slash=$endsSlash]"
    }

    private fun findProtectedRanges(text: String, alias: String, marker: String): List<Pair<Int, Int>> {
        val ranges = ArrayList<Pair<Int, Int>>()
        fun collect(token: String) {
            if (token.isEmpty()) return
            var idx = text.indexOf(token)
            while (idx >= 0) {
                ranges.add(idx to (idx + token.length))
                idx = text.indexOf(token, idx + token.length)
            }
        }
        collect(marker)
        collect(alias)
        collect("[HOST SECURITY:")
        if (ranges.size <= 1) return ranges
        ranges.sortWith(compareBy<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
        val merged = ArrayList<Pair<Int, Int>>(ranges.size)
        var cur = ranges[0]
        for (k in 1 until ranges.size) {
            val next = ranges[k]
            cur = if (next.first <= cur.second) {
                cur.first to maxOf(cur.second, next.second)
            } else {
                merged.add(cur)
                next
            }
        }
        merged.add(cur)
        return merged
    }

    private fun skipAnsiEscape(text: String, pos: Int): Int {
        if (pos + 1 >= text.length || text[pos] != '\u001b' || text[pos + 1] != '[') return pos
        var p = pos + 2
        while (p < text.length && p - pos < 20) {
            val c = text[p]
            if (c in '@'..'~') return p + 1
            if (c !in '0'..'?' && c !in ' '..'/') return pos
            p++
        }
        return pos
    }

    private fun Char.isHexDigit(): Boolean =
        (this in '0'..'9') || (this in 'a'..'f') || (this in 'A'..'F')
}
