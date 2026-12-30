package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderSetting
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_COMPRESS_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_OCR_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_SUGGESTION_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TITLE_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TRANSLATION_PROMPT
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.PromptPreset
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.model.UIPreset
import me.rerere.rikkahub.data.sync.s3.S3Config
import me.rerere.rikkahub.ui.theme.CustomTheme
import me.rerere.rikkahub.ui.theme.PresetThemes
import me.rerere.search.SearchCommonOptions
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting
import kotlin.uuid.Uuid

@Serializable
data class Settings(
    @Transient
    val init: Boolean = false,
    val dynamicColor: Boolean = true,
    val themeId: String = PresetThemes[0].id,
    val customThemes: List<CustomTheme> = emptyList(),
    val developerMode: Boolean = false,
    val displaySetting: DisplaySetting = DisplaySetting(),
    val networkSetting: NetworkSetting = NetworkSetting(),
    val favoriteModels: List<Uuid> = emptyList(),
    val chatModelId: Uuid = Uuid.random(),
    val fastModelId: Uuid = Uuid.random(),
    val fastModelReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    // 记忆整理用的模型，没设置时用快速模型
    val memoryModelId: Uuid? = null,
    val memoryModelReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    val imageGenerationModelId: Uuid = Uuid.random(),
    val enableAutoTitle: Boolean = true,
    val titlePrompt: String = DEFAULT_TITLE_PROMPT,
    val translateModeId: Uuid = Uuid.random(),
    val translatePrompt: String = DEFAULT_TRANSLATION_PROMPT,
    val translateThinkingBudget: Int = 0,
    // 翻译页的目标语言，存 BCP 47 语言标签
    val translateTargetLanguage: String = "zh-CN",
    val enableSuggestion: Boolean = true,
    val suggestionPrompt: String = DEFAULT_SUGGESTION_PROMPT,
    val ocrModelId: Uuid = Uuid.random(),
    val ocrPrompt: String = DEFAULT_OCR_PROMPT,
    val compressModelId: Uuid = Uuid.random(),
    val compressPrompt: String = DEFAULT_COMPRESS_PROMPT,
    // 各任务（标题 / 建议词 / 翻译 / OCR / 三种压缩）的提示词预设；为空时由 normalized() 从上面的单字符串迁移
    val taskPromptSets: List<me.rerere.rikkahub.data.model.TaskPromptSet> = emptyList(),
    // ---- 压缩设置 ----
    // 默认保持旧压缩；文档式 / 段落式需要用户自己开
    val compressMode: CompressMode = CompressMode.LEGACY,
    // 压缩模型选「使用对话模型」：不转换成 XML，直接顺承对话（上下文内压缩）
    val compressUseChatModel: Boolean = false,
    // 旧压缩提示词里的目标 token（原先在压缩对话框里选，现在挪到设置）
    val compressTargetTokens: Int = 2000,
    // 文档式：文档数量（0 = 留空，模型自己决定）
    val compressDocMinCount: Int = 0,
    val compressDocMaxCount: Int = 0,
    // 文档式：单份文档的 token 上下限（0 = 留空，模型自己决定；超出范围会报错让模型重写）
    val compressDocMinTokens: Int = 0,
    val compressDocMaxTokens: Int = 0,
    // 文档式：最多允许多少次「写文档」工具调用，超过就用已保存的文档并报错告知用户
    val compressMaxToolCalls: Int = 12,
    // 文档式：允许用编辑工具改写上一份摘要（把摘要当 Markdown 文档交给模型原地改；此时数量 / 字数约束留空）
    val compressAllowEditSummary: Boolean = false,
    // 段落式：每段多少条消息
    val compressSegmentMessages: Int = 64,
    val assistantId: Uuid = DEFAULT_ASSISTANT_ID,
    val providers: List<ProviderSetting> = DEFAULT_PROVIDERS,
    val assistants: List<Assistant> = DEFAULT_ASSISTANTS,
    val assistantTags: List<Tag> = emptyList(),
    val searchServices: List<SearchServiceOptions> = listOf(SearchServiceOptions.DEFAULT),
    val searchCommonOptions: SearchCommonOptions = SearchCommonOptions(),
    val searchServiceSelected: Int = 0,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val webDavConfig: WebDavConfig = WebDavConfig(),
    val s3Config: S3Config = S3Config(),
    // RemoteFileStore 上传临时素材用的桶，和备份的 s3Config 互不影响；items 字段在这里不使用
    val uploadS3Config: S3Config = S3Config(),
    val mediaGenerationProviders: List<MediaGenerationProviderSetting> = emptyList(),
    val ttsProviders: List<TTSProviderSetting> = DEFAULT_TTS_PROVIDERS,
    val selectedTTSProviderId: Uuid = DEFAULT_SYSTEM_TTS_ID,
    val defaultTTSPlaybackSpeed: Float = 1.0f,
    val asrProviders: List<ASRProviderSetting> = emptyList(),
    val selectedASRProviderId: Uuid? = null,
    val modeInjections: List<PromptInjection.ModeInjection> = DEFAULT_MODE_INJECTIONS,
    val enableAdvancedPrompt: Boolean = true,
    val promptPresets: List<PromptPreset> = DEFAULT_PROMPT_PRESETS,
    val enableCustomUi: Boolean = false,
    val uiPresets: List<UIPreset> = emptyList(),
    val lorebooks: List<Lorebook> = emptyList(),
    val quickMessages: List<QuickMessage> = emptyList(),
    val enableSecretKeyAlias: Boolean = false,
    val secretKeys: List<SecretKeyEntry> = emptyList(),
    val webServerEnabled: Boolean = false,
    val webServerPort: Int = 8080,
    val webServerJwtEnabled: Boolean = false,
    val webServerAccessPassword: String = "",
    val webServerLocalhostOnly: Boolean = false,
    val backupReminderConfig: BackupReminderConfig = BackupReminderConfig(),
    val sponsorAlertDismissedAt: Int = 0,

    // ---- 启动健康度与逃生出口（全部可在设置里单独关掉）----
    // 这些值会被镜像进独立的 escape_hatch SharedPreferences：启动时 SettingsStore 还不存在，
    // 而且设置文件本身可能已经损坏，逃生出口不能依赖 DataStore。
    val enableLaunchGuard: Boolean = true,
    // 看门狗默认关闭：纯诊断，只记录卡顿次数和时长供查看，不影响坏启动判定。
    val launchGuardWatchdog: Boolean = false,
    val launchGuardAutoMinimalMode: Boolean = true,
    val launchGuardStallTimeoutSec: Int = 10,
    val launchGuardBadLaunchThreshold: Int = 2,

    // ---- 子代理面板 / 抽屉的折叠状态（纯显示偏好，不影响任何派发与完成判定）----
    // 默认全部折叠：子代理多了以后铺开整棵树会把聊天区挤没。
    // 顶栏面板里「展开了哪些父会话的嵌套子代理」：空集合 = 全部折叠。
    val subAgentPanelExpandedNestedIds: Set<Uuid> = emptySet(),
    // 顶栏面板里「空闲 / 已结束」区是否展开：默认折叠，只显示活跃与失败的。
    val subAgentPanelShowInactive: Boolean = false,
    // 抽屉里「展开了哪些子代理的嵌套子代理」：空集合 = 全部折叠。
    val subAgentDrawerExpandedNestedIds: Set<Uuid> = emptySet(),
) {
    companion object {
        // 构造一个用于初始化的settings, 但它不能用于保存，防止使用初始值存储
        fun dummy() = Settings(init = true)
    }
}

@Serializable
enum class ProxyType(val scheme: String, val label: String) {
    @SerialName("http")
    HTTP("http", "HTTP"),

    @SerialName("https")
    HTTPS("https", "HTTPS"),

    @SerialName("socks5")
    SOCKS5("socks5", "SOCKS5"),
}

@Serializable
data class ProxyProfile(
    val id: Uuid = Uuid.random(),
    val name: String = "",
    val type: ProxyType = ProxyType.HTTP,
    val host: String = "",
    val port: Int = 7890,
    val username: String = "",
    val password: String = "",
) {
    val displayName: String
        get() = name.trim().ifEmpty { "$host:$port" }

    val displayUrl: String
        get() {
            val formattedHost = if (":" in host && !host.startsWith("[")) "[$host]" else host
            return "${type.scheme}://$formattedHost:$port"
        }
}

@Serializable
data class NetworkSetting(
    val userAgent: String = "",
    val proxyUrl: String = "",
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val enableAutoRetry: Boolean = true,
    val proxies: List<ProxyProfile> = emptyList(),
    val llmProxyId: Uuid? = null,
    val workspaceProxyId: Uuid? = null,
    val mcpProxyId: Uuid? = null,
)

@Serializable
enum class ChatFontFamily {
    @SerialName("default")
    DEFAULT,
    @SerialName("serif")
    SERIF,
    @SerialName("monospace")
    MONOSPACE,

    @SerialName("custom")
    CUSTOM,
}

@Serializable
enum class BackgroundEffectType {
    @SerialName("blur")
    BLUR,

    @SerialName("glass")
    GLASS,
}

@Serializable
enum class ConversationSortOrder {
    @SerialName("update_time")
    UPDATE_TIME,

    @SerialName("create_time")
    CREATE_TIME,
}

@Serializable
data class DisplaySetting(
    val userAvatar: Avatar = Avatar.Dummy,
    val userNickname: String = "",
    val showUserAvatar: Boolean = true,
    val showAssistantBubble: Boolean = false,
    val bubbleOpacity: Float = 1.0f,
    val showModelIcon: Boolean = true,
    val showModelName: Boolean = true,
    val showDateTimeInMessage: Boolean = false,
    val showTokenUsage: Boolean = true,
    val showThinkingContent: Boolean = true,
    val autoCloseThinking: Boolean = true,
    val updateCheckDisabledUntilEpochMillis: Long = 0L,
    val showMessageJumper: Boolean = true,
    val messageJumperOnLeft: Boolean = false,
    val fontSizeRatio: Float = 1.0f,
    val enableMessageGenerationHapticEffect: Boolean = false,
    val skipCropImage: Boolean = true,
    val enableNotificationOnMessageGeneration: Boolean = false,
    val enableLiveUpdateNotification: Boolean = false,
    val enableFloatingChatWindow: Boolean = false,
    val codeBlockAutoWrap: Boolean = false,
    val codeBlockAutoCollapse: Boolean = false,
    val showLineNumbers: Boolean = false,
    val ttsOnlyReadQuoted: Boolean = false,
    val ttsOnlyReadOutsideBrackets: Boolean = false,
    val autoPlayTTSAfterGeneration: Boolean = false,
    val pasteLongTextAsFile: Boolean = false,
    val pasteLongTextThreshold: Int = 1000,
    val sendOnEnter: Boolean = false,
    val enableAutoScroll: Boolean = false,
    val enableLatexRendering: Boolean = true,
    val enableQuoteHighlight: Boolean = false,
    val enableBlurEffect: Boolean = false,
    val backgroundEffectType: BackgroundEffectType = BackgroundEffectType.BLUR,
    val chatFontFamily: ChatFontFamily = ChatFontFamily.DEFAULT,
    val chatCustomFontPath: String = "",
    val chatCustomFontName: String = "",
    val enableVolumeKeyScroll: Boolean = false,
    val volumeKeyScrollRatio: Float = 1.0f,
    val conversationSortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
)

@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val path: String = "rikkahub_backups",
    val items: List<BackupItem> = listOf(
        BackupItem.DATABASE,
        BackupItem.FILES
    ),
) {
    @Serializable
    enum class BackupItem {
        DATABASE,
        FILES,
    }
}

@Serializable
data class BackupReminderConfig(
    val enabled: Boolean = false,
    val intervalDays: Int = 7,
    val lastBackupTime: Long = 0L,
)

/**
 * 密钥代名词替换范围：
 * - [EXEC_ONLY]：仅执行时替换（默认）。写文件/改文件保留代名词原样，执行命令时瞬时替换并在结束后自动将变动文件洗回代名词。
 * - [GLOBAL]：全局替换。包括写文件/改文件在内的允许展开的工具入参均直接替换为真实密钥。
 */
@Serializable
enum class SecretKeyReplaceMode {
    EXEC_ONLY,
    GLOBAL,
}

/**
 * 密钥代名词条目：
 * - [keyName]：暴露给 LLM 的代名词（如 `MY_SSH_PASS`、`GITHUB_TOKEN`）
 * - [secretValue]：仅保存在宿主本地设置中的真实密钥明文
 * - [description]：可选用途备注（在启用 `ask_key` 工具时可告知 LLM 该代名词的用途）
 * - [replaceMode]：替换模式，默认为 [SecretKeyReplaceMode.EXEC_ONLY]（仅执行时替换）
 */
@Serializable
data class SecretKeyEntry(
    val id: Uuid = Uuid.random(),
    val keyName: String = "",
    val secretValue: String = "",
    val description: String = "",
    val enabled: Boolean = true,
    val replaceMode: SecretKeyReplaceMode = SecretKeyReplaceMode.EXEC_ONLY,
)

/**
 * 将字符串中的密钥代名词 [SecretKeyEntry.keyName] 替换为真实密钥值 [SecretKeyEntry.secretValue]。
 * 按代名词长度降序替换，避免短代名词误截断包含它的长代名词。
 *
 * @param includeExecOnly 为 false 时仅替换 [SecretKeyReplaceMode.GLOBAL] 条目（用于静态写文件/改文件工具）。
 */
fun Settings.applySecretKeyAliasesToString(
    input: String,
    enabled: Boolean = true,
    includeExecOnly: Boolean = true,
): String {
    if (!enabled || input.isEmpty() || secretKeys.isEmpty()) return input
    var result = input
    secretKeys
        .filter { entry ->
            entry.enabled &&
                entry.keyName.isNotBlank() &&
                entry.secretValue.isNotEmpty() &&
                (includeExecOnly || entry.replaceMode == SecretKeyReplaceMode.GLOBAL)
        }
        .sortedByDescending { it.keyName.length }
        .forEach { entry ->
            result = result.replace(entry.keyName, entry.secretValue)
        }
    return result
}

/**
 * 递归遍历工具入参 [JsonElement]，仅对字符串节点做密钥代名词替换，
 * 确保真实密钥中包含引号、反斜杠或换行符时不会破坏外层 JSON 结构。
 */
fun JsonElement.replaceSecretKeyAliases(
    settings: Settings,
    enabled: Boolean,
    includeExecOnly: Boolean = true,
): JsonElement {
    if (!enabled || settings.secretKeys.isEmpty()) return this
    return when (this) {
        is JsonPrimitive -> {
            if (isString) {
                JsonPrimitive(settings.applySecretKeyAliasesToString(content, true, includeExecOnly))
            } else {
                this
            }
        }
        is JsonObject -> JsonObject(mapValues { (_, v) -> v.replaceSecretKeyAliases(settings, true, includeExecOnly) })
        is JsonArray -> JsonArray(map { it.replaceSecretKeyAliases(settings, true, includeExecOnly) })
    }
}

/**
 * 将工具输出文本中出现的真实密钥值 [SecretKeyEntry.secretValue]（含 JSON 字段转义、URL 变体、PTY 折行，
 * 以及 `od -c`/`xxd`/`hexdump`/`base64`/字节码/长密钥切片等探测变形）脱敏还原，防止命令回显或拆字节排查把真实密钥泄露给云端模型。
 */
fun Settings.redactSecretKeyValues(output: String, enabled: Boolean = true): String {
    if (!enabled || output.isEmpty() || secretKeys.isEmpty()) return output
    return me.rerere.rikkahub.data.secret.SecretKeySanitizer.redactToolPayload(output, secretKeys)
}

