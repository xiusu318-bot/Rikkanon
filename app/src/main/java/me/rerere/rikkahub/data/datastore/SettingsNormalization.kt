package me.rerere.rikkahub.data.datastore

import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.model.TaskPromptDefaults
import me.rerere.rikkahub.data.model.TaskPromptKind
import me.rerere.rikkahub.data.remote.parseProxyProfileOrNull

/** 读盘后和每次修改后都要过一遍，保证内存里的设置始终是规整的。 */
internal fun Settings.normalized(): Settings =
    withBuiltInDefaults().withoutInvalidReferences().withValuesInRange()

// 补齐缺失的内置助手/TTS，内置提供商的描述信息始终以代码里的为准
internal fun Settings.withBuiltInDefaults(): Settings {
    val providers = this.providers.map { provider ->
        val defaultProvider = DEFAULT_PROVIDERS.find { it.id == provider.id }
        if (defaultProvider != null) {
            provider.copyProvider(
                builtIn = defaultProvider.builtIn,
                description = defaultProvider.description,
                shortDescription = defaultProvider.shortDescription,
            )
        } else provider
    }
    val assistants = this.assistants.ifEmpty { DEFAULT_ASSISTANTS }.toMutableList()
    DEFAULT_ASSISTANTS.forEach { defaultAssistant ->
        if (assistants.none { it.id == defaultAssistant.id }) {
            assistants.add(defaultAssistant.copy())
        }
    }
    val systemTts = DEFAULT_TTS_PROVIDERS.first()
    val ttsProviders = this.ttsProviders.ifEmpty { listOf(systemTts) }.toMutableList()
    if (ttsProviders.none { provider -> provider.id == systemTts.id }) {
        ttsProviders.add(0, systemTts.copyProvider())
    }
    val promptPresets = this.promptPresets.ifEmpty { DEFAULT_PROMPT_PRESETS }
        .map { it.ensureRequiredMarkers() }
    // 任务提示词预设：没有就从迁移前的单字符串建默认预设（内容原样搬进一条块，行为不变）
    val taskPromptSets = TaskPromptKind.entries.map { kind ->
        val existing = this.taskPromptSets.firstOrNull { it.task == kind.id }
        if (existing != null) {
            existing.copy(presets = existing.presets.map { it.ensureContentMarker(kind.contentPlaceholder) })
        } else {
            TaskPromptDefaults.defaultSet(kind, legacyTaskPrompt(kind))
        }
    }
    val uiPresets = this.uiPresets.filterNot {
        it.id in me.rerere.rikkahub.data.model.LEGACY_BUILT_IN_UI_PRESET_IDS && !it.enabled
    }
    return copy(
        providers = providers,
        assistants = assistants,
        ttsProviders = ttsProviders,
        promptPresets = promptPresets,
        taskPromptSets = taskPromptSets,
        uiPresets = uiPresets,
    )
}

/** 迁移前各任务的单字符串提示词。 */
private fun Settings.legacyTaskPrompt(kind: TaskPromptKind): String? = when (kind) {
    TaskPromptKind.TITLE -> titlePrompt
    TaskPromptKind.SUGGESTION -> suggestionPrompt
    TaskPromptKind.TRANSLATE -> translatePrompt
    TaskPromptKind.OCR -> ocrPrompt
    TaskPromptKind.COMPRESS_LEGACY -> compressPrompt
    TaskPromptKind.COMPRESS_SEGMENT, TaskPromptKind.COMPRESS_DOCUMENT -> null
}

internal fun NetworkSetting.normalized(): NetworkSetting {
    val migrated = if (proxies.isEmpty() && proxyUrl.isNotBlank()) {
        val parsed = proxyUrl.parseProxyProfileOrNull(
            name = "默认代理",
            fallbackUsername = proxyUsername,
            fallbackPassword = proxyPassword,
        )
        if (parsed != null) {
            copy(
                proxyUrl = "",
                proxyUsername = "",
                proxyPassword = "",
                proxies = listOf(parsed),
                llmProxyId = llmProxyId ?: parsed.id,
                workspaceProxyId = workspaceProxyId ?: parsed.id,
                mcpProxyId = mcpProxyId ?: parsed.id,
            )
        } else {
            this
        }
    } else {
        this
    }
    val dedupedProxies = migrated.proxies.distinctBy { it.id }
    val validIds = dedupedProxies.mapTo(HashSet()) { it.id }
    return migrated.copy(
        proxies = dedupedProxies,
        llmProxyId = migrated.llmProxyId?.takeIf { it in validIds },
        workspaceProxyId = migrated.workspaceProxyId?.takeIf { it in validIds },
        mcpProxyId = migrated.mcpProxyId?.takeIf { it in validIds },
    )
}

// 去重并清理无效引用
internal fun Settings.withoutInvalidReferences(): Settings {
    val settings = this
    val validMcpServerIds = settings.mcpServers.map { it.id }.toSet()
    val validModeInjectionIds = settings.modeInjections.map { it.id }.toSet() +
        settings.promptPresets.map { it.id }.toSet()
    val validLorebookIds = settings.lorebooks.map { it.id }.toSet()
    val validQuickMessageIds = settings.quickMessages.map { it.id }.toSet()
    val validModelIds by lazy { settings.providers.flatMap { it.models }.mapTo(HashSet()) { it.id } }
    val asrProviders = settings.asrProviders.distinctBy { it.id }
    return settings.copy(
        networkSetting = settings.networkSetting.normalized(),
        providers = settings.providers.distinctBy { it.id }.map { provider ->
            when (provider) {
                is ProviderSetting.OpenAI -> provider.copy(
                    models = provider.models.distinctBy { model -> model.id }
                )

                is ProviderSetting.Google -> provider.copy(
                    models = provider.models.distinctBy { model -> model.id }
                )

                is ProviderSetting.Claude -> provider.copy(
                    models = provider.models.distinctBy { model -> model.id }
                )

                is ProviderSetting.Plugin -> provider.copy(
                    models = provider.models.distinctBy { model -> model.id }
                )
            }
        },
        assistants = settings.assistants.distinctBy { it.id }.map { assistant ->
            assistant.copy(
                // 过滤掉不存在的 MCP 服务器 ID
                mcpServers = assistant.mcpServers.filter { serverId ->
                    serverId in validMcpServerIds
                }.toSet(),
                // 过滤掉不存在的模式注入 / 提示词预设 ID
                modeInjectionIds = assistant.modeInjectionIds.filter { id ->
                    id in validModeInjectionIds
                }.toSet(),
                // 过滤掉不存在的 Lorebook ID
                lorebookIds = assistant.lorebookIds.filter { id ->
                    id in validLorebookIds
                }.toSet(),
                // 过滤掉不存在的快捷消息 ID
                quickMessageIds = assistant.quickMessageIds.filter { id ->
                    id in validQuickMessageIds
                }.toSet()
            )
        },
        ttsProviders = settings.ttsProviders.distinctBy { it.id },
        asrProviders = asrProviders,
        selectedASRProviderId = settings.selectedASRProviderId
            ?.takeIf { id -> asrProviders.any { provider -> provider.id == id } }
            ?: asrProviders.firstOrNull()?.id,
        favoriteModels = settings.favoriteModels.filter { it in validModelIds },
        modeInjections = settings.modeInjections.distinctBy { it.id },
        promptPresets = settings.promptPresets.distinctBy { it.id }.map { it.ensureRequiredMarkers() },
        uiPresets = settings.uiPresets.distinctBy { it.id },
        lorebooks = settings.lorebooks.distinctBy { it.id },
        quickMessages = settings.quickMessages.distinctBy { it.id },
    )
}

// 把取值收回合法范围，比如删掉搜索服务后选中的下标可能越界
private fun Settings.withValuesInRange(): Settings = copy(
    searchServiceSelected = searchServiceSelected.coerceIn(0, (searchServices.size - 1).coerceAtLeast(0)),
    defaultTTSPlaybackSpeed = defaultTTSPlaybackSpeed.coerceIn(0.5f, 2.0f),
)
