package me.rerere.rikkahub.ui.components.message

import me.rerere.rikkahub.ui.pages.extensions.plugin.uiSpec
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyUIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Edit01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Video01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.AssistantRegexPhase
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.service.ToolEditAction
import me.rerere.rikkahub.ui.custom.LocalActiveUIPreset
import me.rerere.rikkahub.ui.custom.resolveUIColor
import me.rerere.rikkahub.ui.custom.toAvatarShape
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.copyMessageToClipboard
import me.rerere.rikkahub.utils.extractQuotedContentAsText
import me.rerere.rikkahub.utils.removeBracketedContent
import me.rerere.rikkahub.utils.toMessageTimeString
import me.rerere.rikkahub.utils.writeClipboardText
import kotlinx.datetime.toJavaLocalDateTime
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.text.font.FontFamily
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.richtext.buildMarkdownPreviewHtml
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.components.ui.Favicon
import me.rerere.rikkahub.ui.components.ui.FaviconRow
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.theme.LocalChatFontFamily
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.urlDecode
import me.rerere.ui.charts.ChartCard
import me.rerere.ui.charts.ChartSpec
import me.rerere.ui.markdown.rememberMarkdownDocument
import me.rerere.ui.webview.WebViewContentCache
import me.rerere.rikkahub.ui.custom.colorOr
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun ChatMessage(
    node: MessageNode,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    model: Model? = null,
    assistant: Assistant? = null,
    isSubAgentConversation: Boolean = false,
    lastMessage: Boolean = false,
    // 正则深度（对齐酒馆：0 = 最后一条消息）；null 表示不做深度限制
    regexDepth: Int? = null,
    onFork: () -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (MessageNode) -> Unit,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onTranslate: ((UIMessage, Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onRegeneratePart: ((partIndex: Int, rerunTool: Boolean) -> Unit)? = null,
    onEditToolCall: ((toolCallId: String, newInput: String, newOutputText: String?, action: ToolEditAction) -> Unit)? = null,
    // 最小 fork：只留「最后一份摘要 .. 这条消息」的当前分支；[hasCheckpointBefore] 懒求值，只在面板打开时算一次
    onForkMinimal: () -> Unit = {},
    hasCheckpointBefore: () -> Boolean = { false },
) {
    val message = node.messages[node.selectIndex]
    if (message.isContextCheckpoint) {
        CompositionLocalProvider(LocalWorkspaceId provides assistant?.workspaceId?.toString()) {
            ChatMessageContextCheckpoint(
                message = message,
                onEdit = onEdit,
                onDelete = onDelete,
                modifier = modifier,
            )
        }
        return
    }
    if (message.isSubAgentNotification) {
        CompositionLocalProvider(LocalWorkspaceId provides assistant?.workspaceId?.toString()) {
            ChatMessageSubAgentNotification(
                message = message,
                onEdit = onEdit,
                onDelete = onDelete,
                onRegenerate = onRegenerate,
                modifier = modifier,
            )
        }
        return
    }
    val settings = LocalSettings.current.displaySetting
    val chatFontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(settings)
    val textStyle = LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * settings.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * settings.fontSizeRatio,
        fontFamily = chatFontFamily
    )
    var showActionsSheet by remember { mutableStateOf(false) }
    var showSelectCopySheet by remember { mutableStateOf(false) }
    var showPartsEditorSheet by remember { mutableStateOf(false) }
    val handleEditClick = {
        if (message.role == MessageRole.ASSISTANT) {
            showPartsEditorSheet = true
        } else {
            onEdit()
        }
    }
    val navController = LocalNavController.current
    val context = LocalContext.current
    val toaster = me.rerere.rikkahub.ui.context.LocalToaster.current
    val colorScheme = MaterialTheme.colorScheme
    val tts = me.rerere.rikkahub.ui.context.LocalTTSState.current
    val isSpeaking by tts.isSpeaking.collectAsState()
    val openWebViewPreview = {
        val textContent = message.parts
            .filterIsInstance<UIMessagePart.Text>()
            .joinToString("\n\n") { it.text }
            .trim()
        if (textContent.isNotBlank()) {
            val htmlContent = buildMarkdownPreviewHtml(
                context = context,
                markdown = textContent,
                colorScheme = colorScheme
            )
            val contentId = WebViewContentCache.store(context.cacheDir, htmlContent)
            navController.navigate(Screen.WebView(contentId = contentId))
        }
    }
    // 界面自定义：主题可用 ui.slot("chat.message.user" / "chat.message.assistant", ...) 接管整条消息；没写时绘制下面的原版
    val messageSlotName = if (message.role == MessageRole.USER) "chat.message.user" else "chat.message.assistant"
    val messageSlotActive = me.rerere.rikkahub.ui.custom.LocalActiveUIPreset.current?.hasSlot(messageSlotName) == true
    val messageActions: Map<String, () -> Unit> = mapOf(
        "edit_message" to { handleEditClick() },
        "open_parts_editor" to { showPartsEditorSheet = true },
        "open_action_sheet" to { showActionsSheet = true },
        "copy_message" to {
            context.copyMessageToClipboard(message)
            toaster.show("已复制到剪贴板")
        },
        "select_and_copy" to { showSelectCopySheet = true },
        "regenerate" to onRegenerate,
        "fork_message" to onFork,
        "toggle_favorite" to { onToggleFavorite?.invoke() },
        "translate_message" to { onTranslate?.invoke(message, Locale.getDefault()) },
        "speak_tts" to {
            if (isSpeaking) {
                tts.stop()
            } else {
                var textToSpeak = message.toText()
                if (settings.ttsOnlyReadQuoted) {
                    textToSpeak = textToSpeak.extractQuotedContentAsText() ?: textToSpeak
                }
                if (settings.ttsOnlyReadOutsideBrackets) {
                    textToSpeak = textToSpeak.removeBracketedContent() ?: textToSpeak
                }
                tts.speak(textToSpeak)
            }
        },
        "webview_preview" to { openWebViewPreview() },
        "delete_message" to onDelete,
    )

    val defaultUserName = stringResource(R.string.user_default_name)
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    me.rerere.rikkahub.ui.custom.UISlot(
        name = messageSlotName,
        data = if (messageSlotActive) {
            val userName = settings.userNickname.ifEmpty { defaultUserName }
            val charName = assistant?.name?.ifEmpty { defaultAssistantName } ?: defaultAssistantName
            val notEmpty = !message.parts.isEmptyUIMessage()
            val timeFormatted = message.createdAt.toJavaLocalDateTime().toMessageTimeString()
            val shortTimeStr = message.createdAt.toJavaLocalDateTime().let { "%02d:%02d".format(it.hour, it.minute) }
            mapOf(
            "role" to if (message.role == MessageRole.USER) "user" else "assistant",
            "user" to userName,
            "char" to charName,
            "name" to if (message.role == MessageRole.USER) userName else charName,
            "model" to (model?.displayName?.ifEmpty { model.modelId } ?: ""),
            "time" to timeFormatted,
            "shortTime" to shortTimeStr,
                "tokens" to (message.usage?.totalTokens ?: 0),
                "loading" to loading,
                "lastMessage" to lastMessage,
                "favorite" to isFavorite,
                "branchIndex" to node.selectIndex + 1,
                "branchCount" to node.messages.size,
                "translated" to (message.translation != null),
                // 原写法的显示条件简写
                "not_empty" to notEmpty,
                "not_loading_if_last" to if (lastMessage) !loading else notEmpty,
                "when_loading" to loading,
                "when_not_loading" to !loading,
                "only_last_message" to (lastMessage && !loading),
                "has_branches" to (node.messages.size > 1),
                "has_reasoning" to (message.parts.groupMessageParts().firstOrNull() is MessagePartBlock.ThinkingBlock),
                "has_usage" to (message.usage != null),
            )
        } else emptyMap(),
        parts = if (messageSlotActive) {
            rememberChatMessageParts(
                node = node,
                message = message,
                assistant = assistant,
                model = model,
                loading = loading,
                regexDepth = regexDepth,
                isSubAgentConversation = isSubAgentConversation,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
                onUpdate = onUpdate,
                onRegenerate = onRegenerate,
                onEdit = handleEditClick,
                onOpenPartsEditor = { showPartsEditorSheet = true },
                onFork = onFork,
                onWebViewPreview = openWebViewPreview,
                onOpenActionSheet = { showActionsSheet = true },
                onTranslate = onTranslate,
                onClearTranslation = onClearTranslation,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                onRegeneratePart = onRegeneratePart,
                onEditToolCall = onEditToolCall,
            )
        } else emptyMap(),
        actions = messageActions,
        modifier = modifier.fillMaxWidth(),
        textStyle = textStyle,
    ) {
    Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = if (message.role == MessageRole.USER) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (!message.parts.isEmptyUIMessage()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    ChatMessageAssistantAvatar(
                        message = message,
                        model = model,
                        assistant = assistant,
                        loading = loading,
                        modifier = Modifier.weight(1f)
                    )
                    ChatMessageUserAvatar(
                        message = message,
                        avatar = settings.userAvatar,
                        nickname = settings.userNickname,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            CompositionLocalProvider(
                LocalTextStyle provides textStyle,
                LocalWorkspaceId provides assistant?.workspaceId?.toString(),
            ) {
                MessagePartsBlock(
                    assistant = assistant,
                    regexDepth = regexDepth,
                    isSubAgentConversation = isSubAgentConversation,
                    role = message.role,
                    parts = message.parts,
                    annotations = message.annotations,
                    loading = loading,
                    model = model,
                    onToolApproval = onToolApproval,
                    onToolAnswer = onToolAnswer,
                    onUserMessageClick = if (message.role == MessageRole.USER) onEdit else null,
                    onRegeneratePart = onRegeneratePart,
                    onEditToolCall = onEditToolCall,
                )

                message.translation?.let { translation ->
                    CollapsibleTranslationText(
                        content = translation,
                        onClickCitation = {}
                    )
                }
            }

            val showActions = if (lastMessage) {
                !loading
            } else {
                message.parts.isEmptyUIMessage().not()
            }

            val motionScheme = MaterialTheme.motionScheme
            AnimatedVisibility(
                visible = showActions,
                enter = slideInVertically(motionScheme.defaultSpatialSpec()) { it / 2 } +
                    fadeIn(motionScheme.defaultEffectsSpec()),
                exit = slideOutVertically(motionScheme.fastSpatialSpec()) { it / 2 } +
                    fadeOut(motionScheme.fastEffectsSpec())
            ) {
                Column(
                    modifier = Modifier.animateContentSize()
                ) {
                    ChatMessageActionButtons(
                        message = message,
                        onRegenerate = onRegenerate,
                        node = node,
                        onUpdate = onUpdate,
                        onOpenActionSheet = {
                            showActionsSheet = true
                        },
                        onTranslate = onTranslate,
                        onClearTranslation = onClearTranslation
                    )
                }
            }

            EditedFilesList(
                parts = message.parts,
                assistant = assistant,
            )

            me.rerere.rikkahub.ui.pages.extensions.plugin.PluginMessageFooterMounts(
                message = message,
                conversationId = null,
                assistantId = assistant?.id?.toString(),
            )

            ProvideTextStyle(textStyle) {
                ChatMessageNerdLine(message = message)
            }

        }
    }
    if (showActionsSheet) {
        ChatMessageActionsSheet(
            message = message,
            onEdit = handleEditClick,
            onDelete = onDelete,
            onShare = onShare,
            onFork = onFork,
            onForkMinimal = onForkMinimal,
            hasCheckpointBefore = hasCheckpointBefore,
            model = model,
            onSelectAndCopy = {
                showSelectCopySheet = true
            },
            isFavorite = isFavorite,
            onToggleFavorite = onToggleFavorite,
            onWebViewPreview = {
                val textContent = message.parts
                    .filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n\n") { it.text }
                    .trim()
                if (textContent.isNotBlank()) {
                    val htmlContent = buildMarkdownPreviewHtml(
                        context = context,
                        markdown = textContent,
                        colorScheme = colorScheme
                    )
                    val contentId = WebViewContentCache.store(context.cacheDir, htmlContent)
                    navController.navigate(Screen.WebView(contentId = contentId))
                }
            },
            onDismissRequest = {
                showActionsSheet = false
            }
        )
    }

    if (showSelectCopySheet) {
        ChatMessageCopySheet(
            message = message,
            onDismissRequest = {
                showSelectCopySheet = false
            }
        )
    }

    if (showPartsEditorSheet) {
        MessagePartsEditorSheet(
            message = message,
            onDismissRequest = { showPartsEditorSheet = false },
            onSaveMessage = { updatedMessage, asNewBranch ->
                showPartsEditorSheet = false
                if (asNewBranch) {
                    val branched = updatedMessage.copy(id = kotlin.uuid.Uuid.random())
                    onUpdate(node.copy(messages = node.messages + branched, selectIndex = node.messages.size))
                } else {
                    onUpdate(
                        node.copy(
                            messages = node.messages.map { msg ->
                                if (msg.id == message.id) updatedMessage.copy(id = message.id) else msg
                            }
                        )
                    )
                }
            },
            onRegeneratePart = { partIndex, rerunTool ->
                showPartsEditorSheet = false
                onRegeneratePart?.invoke(partIndex, rerunTool)
            },
        )
    }
}

private enum class MessagePartsRenderMode {
    ALL,
    LEADING_REASONING_AND_TOOLS,
    FROM_FIRST_CONTENT,
}

@OptIn(FlowPreview::class)
@Composable
private fun MessagePartsBlock(
    assistant: Assistant?,
    regexDepth: Int? = null,
    isSubAgentConversation: Boolean = false,
    role: MessageRole,
    model: Model?,
    parts: List<UIMessagePart>,
    annotations: List<UIMessageAnnotation>,
    loading: Boolean,
    renderMode: MessagePartsRenderMode = MessagePartsRenderMode.ALL,
    wrapTextInDefaultBubble: Boolean = true,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onUserMessageClick: (() -> Unit)? = null,
    onRegeneratePart: ((partIndex: Int, rerunTool: Boolean) -> Unit)? = null,
    onEditToolCall: ((toolCallId: String, newInput: String, newOutputText: String?, action: ToolEditAction) -> Unit)? = null,
) {
    val context = LocalContext.current
    // 消息输出HapticFeedback
    val hapticFeedback = LocalHapticFeedback.current
    val settings = LocalSettings.current
    val partsState by rememberUpdatedState(parts)

    val handleClickCitation: (String) -> Unit = remember {
        handler@{ citationId ->
            partsState.forEach { part ->
                if (part is UIMessagePart.Tool && part.toolName == "search_web" && part.isExecuted) {
                    val outputText = part.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                    val items =
                        runCatching { JsonInstant.parseToJsonElement(outputText).jsonObject["items"]?.jsonArray }.getOrNull()
                            ?: return@forEach
                    items.forEach { item ->
                        val id = item.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                        val url = item.jsonObject["url"]?.jsonPrimitive?.content ?: return@forEach
                        if (citationId == id) {
                            context.openUrl(url)
                            return@handler
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(settings.displaySetting) {
        snapshotFlow { partsState }
            .debounce(50.milliseconds)
            .collect { parts ->
                if (parts.isNotEmpty() && loading && settings.displaySetting.enableMessageGenerationHapticEffect) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                }
            }
    }

    // Render parts in original order (group thinking/tool as chain-of-thought)
    val groupedParts = remember(parts) { parts.groupMessageParts() }
    val firstContentIndex = remember(groupedParts) {
        groupedParts.indexOfFirst { it !is MessagePartBlock.ThinkingBlock }
    }
    val visibleBlocks = remember(groupedParts, firstContentIndex, renderMode) {
        when (renderMode) {
            MessagePartsRenderMode.ALL -> groupedParts
            MessagePartsRenderMode.LEADING_REASONING_AND_TOOLS -> {
                if (firstContentIndex < 0) groupedParts
                else groupedParts.subList(0, firstContentIndex)
            }
            MessagePartsRenderMode.FROM_FIRST_CONTENT -> {
                if (firstContentIndex < 0) emptyList()
                else groupedParts.subList(firstContentIndex, groupedParts.size)
            }
        }
    }
    // 界面自定义 ui.style("reasoning")；未设置时为 null，各值与原版相同
    val reasoningStyle = me.rerere.rikkahub.ui.custom.uiComponentStyle("reasoning")
    val customTypo = me.rerere.rikkahub.ui.custom.LocalActiveUIPreset.current?.typographySection?.takeIf { it.enabled }
    val colorScheme = MaterialTheme.colorScheme
    visibleBlocks.fastForEach { block ->
        when (block) {
            is MessagePartBlock.ThinkingBlock -> {
                if (block.steps.isNotEmpty()) {
                    val isReasoningOnlyBlock = block.steps.fastAll { it is ThinkingStep.ReasoningStep }
                    val cotBg = reasoningStyle.colorOr({ it.background }, colorScheme, colorScheme.surfaceContainerHigh)
                    val cotAlpha = reasoningStyle?.opacity ?: settings.displaySetting.bubbleOpacity
                    ChainOfThought(
                        steps = block.steps,
                        collapsedAdaptiveWidth = isReasoningOnlyBlock,
                        shape = reasoningStyle?.cornerDp?.let { me.rerere.rikkahub.ui.custom.uiCornerShape(it.dp) }
                            ?: me.rerere.rikkahub.ui.custom.uiCornerShape(20.dp),
                        border = reasoningStyle?.borderWidthDp?.takeIf { it > 0f }?.let {
                            androidx.compose.foundation.BorderStroke(
                                it.dp,
                                reasoningStyle.colorOr({ s -> s.borderColor }, colorScheme, colorScheme.outlineVariant),
                            )
                        },
                        cardColors = CardDefaults.cardColors(
                            containerColor = if (reasoningStyle?.background == null && reasoningStyle?.opacity == null) {
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = settings.displaySetting.bubbleOpacity)
                            } else {
                                cotBg.copy(alpha = cotBg.alpha * cotAlpha)
                            },
                        ),
                    ) { step ->
                        when (step) {
                            is ThinkingStep.ReasoningStep -> {
                                key(step.reasoning.createdAt) {
                                    ChatMessageReasoningStep(
                                        reasoning = step.reasoning,
                                        model = model,
                                        assistant = assistant,
                                        regexDepth = regexDepth,
                                        collapsedAdaptiveWidth = isReasoningOnlyBlock,
                                    )
                                }
                            }

                            is ThinkingStep.ToolStep -> {
                                key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                                    val mcpServerNameToId = remember(settings.mcpServers) {
                                        settings.mcpServers.associate { it.commonOptions.name to it.id }
                                    }
                                    val hideUserApprovalPopup = isSubAgentConversation &&
                                        assistant != null &&
                                        !assistant.requiresSubAgentUserApproval(step.tool.toolName, mcpServerNameToId) &&
                                        assistant.requiresSubAgentAgentApproval(step.tool, mcpServerNameToId)
                                    ChatMessageToolStep(
                                        tool = step.tool,
                                        loading = loading && !step.tool.isExecuted,
                                        assistant = assistant,
                                        onToolApproval = if (hideUserApprovalPopup) null else onToolApproval,
                                        onToolAnswer = onToolAnswer,
                                        onEditToolCall = onEditToolCall,
                                        onRegenerateFromHere = if (onRegeneratePart != null) {
                                            { onRegeneratePart(step.partIndex, false) }
                                        } else null,
                                        onRerunTool = if (onRegeneratePart != null) {
                                            { onRegeneratePart(step.partIndex, true) }
                                        } else null,
                                    )
                                }
                            }

                            is ThinkingStep.ServerToolStep -> {
                                key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                                    ChatMessageServerToolStep(tool = step.tool)
                                }
                            }
                        }
                    }
                }
            }

            is MessagePartBlock.ChartBlock -> {
                key(block.index) {
                    val spec = remember(block.tool.input) { ChartSpec.fromJson(block.tool.inputAsJson()) }
                    spec?.let { ChartCard(spec = it) }
                }
            }

            is MessagePartBlock.ContentBlock -> {
                key(block.index) {
                val partRendererType = remember(block.part.metadata) {
                    (block.part.metadata?.get("rikka.renderer") as? kotlinx.serialization.json.JsonPrimitive)?.content
                }
                val partMounts = me.rerere.rikkahub.ui.pages.extensions.plugin.rememberPluginUiMounts("message.part")
                val matchedPartMount = remember(partMounts, partRendererType) {
                    if (partRendererType.isNullOrBlank()) null
                    else partMounts.find { (_, reg) ->
                        val spec = reg.uiSpec
                        spec.getValue("rendererType").jsonPrimitive.content == partRendererType
                    }
                }
                if (matchedPartMount != null) {
                    PluginMessagePartRenderer(
                        runtime = matchedPartMount.first,
                        reg = matchedPartMount.second,
                        part = block.part,
                    )
                } else when (val part = block.part) {
                    is UIMessagePart.Text -> {
                        val scope = if (role == MessageRole.USER) {
                            AssistantAffectScope.USER
                        } else {
                            AssistantAffectScope.ASSISTANT
                        }
                        val displayContent = remember(part.text, assistant?.regexes, scope, regexDepth) {
                            part.text.replaceRegexes(
                                assistant = assistant,
                                scope = scope,
                                phase = AssistantRegexPhase.VISUAL,
                                depth = regexDepth,
                                // 正在流式生成的消息每个 chunk 都是新的中间文本，不写入全局结果缓存
                                useCache = !loading,
                            )
                        }
                        // 提升到 SelectionContainer 分支之外，避免流式结束（loading: true -> false）时整棵树重新跑同步解析；
                        // 流式期间不把每个中间前缀塞进全局缓存，防止冲掉历史消息的 AST 缓存
                        val document = rememberMarkdownDocument(displayContent, useCache = !loading)
                        val textContent = @Composable {
                            val userTextColor = if (role == MessageRole.USER && customTypo != null) {
                                me.rerere.rikkahub.ui.custom.resolveUIColor(customTypo.userBodyTextColorHex, colorScheme)
                            } else Color.Unspecified
                            val mdStyle = if (userTextColor != Color.Unspecified) {
                                LocalTextStyle.current.copy(color = userTextColor)
                            } else LocalTextStyle.current
                            if (!wrapTextInDefaultBubble) {
                                MarkdownBlock(
                                    document = document,
                                    style = mdStyle,
                                    onClickCitation = handleClickCitation,
                                )
                            } else if (role == MessageRole.USER) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = settings.displaySetting.bubbleOpacity),
                                    onClick = { onUserMessageClick?.invoke() },
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        MarkdownBlock(
                                            document = document,
                                            style = mdStyle,
                                            onClickCitation = handleClickCitation
                                        )
                                    }
                                }
                            } else {
                                if (settings.displaySetting.showAssistantBubble) {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = settings.displaySetting.bubbleOpacity),
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            MarkdownBlock(
                                                document = document,
                                                style = mdStyle,
                                                onClickCitation = handleClickCitation,
                                            )
                                        }
                                    }
                                } else {
                                    MarkdownBlock(
                                        document = document,
                                        style = mdStyle,
                                        onClickCitation = handleClickCitation,
                                    )
                                }
                            }
                        }

                        // 流式生成期间不启用 SelectionContainer：Markdown 在不断重渲染，
                        // 内部可选择的 Text 会频繁注册/注销，与 Compose 选择工具栏在绘制阶段
                        // 对 selectable 列表的排序产生并发修改，导致 ConcurrentModificationException。
                        // 生成结束后内容稳定，再启用文本选择。
                        if (loading) {
                            textContent()
                        } else {
                            SelectionContainer {
                                textContent()
                            }
                        }
                    }

                    is UIMessagePart.Video -> {
                        ChatMessageMediaTile(
                            icon = HugeIcons.Video01,
                            onClick = { context.openLocalFile(part.url) },
                        )
                    }

                    is UIMessagePart.Audio -> {
                        ChatMessageMediaTile(
                            icon = HugeIcons.MusicNote03,
                            onClick = { context.openLocalFile(part.url) },
                        )
                    }

                    is UIMessagePart.Image -> {
                        val isImageLoading =
                            part.url.isBlank() || part.url.matches(Regex("^data:image/[^;]*;base64,\\s*$"))
                        if (isImageLoading) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(MaterialTheme.shapes.large)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .shimmer(isLoading = true)
                            )
                        } else {
                            ZoomableAsyncImage(
                                model = part.url,
                                contentDescription = null,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.large)
                                    .height(72.dp)
                            )
                        }
                    }

                    is UIMessagePart.Document -> {
                        ChatMessageFileChip(
                            text = part.fileName,
                            onClick = { context.openLocalFile(part.url) },
                            icon = {
                                when (part.mime) {
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.docx),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    "application/pdf" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.pdf),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    else -> {
                                        Icon(
                                            imageVector = HugeIcons.File02,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            },
                        )
                    }

                    else -> {
                        // Skip unknown part types (e.g., deprecated ToolCall, ToolResult, Search)
                    }
                }
                }
            }
        }
    }

    // Annotations (always rendered at the end)
    if (annotations.isNotEmpty() && renderMode != MessagePartsRenderMode.LEADING_REASONING_AND_TOOLS) {
        ChatMessageCitations(annotations = annotations)
    }
}

private val BubbleCorner = 24.dp
private val BubbleTailCorner = 6.dp
private val BubblePressedCorner = 12.dp

/**
 * 消息气泡：大圆角，靠头像一侧的顶角收紧；可点击时按下其余圆角也跟着收紧
 */
@Composable
private fun ChatMessageBubble(
    role: MessageRole,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    val corner = lerp(BubbleCorner, BubblePressedCorner, pressProgress)
    val shape = if (role == MessageRole.USER) {
        RoundedCornerShape(topStart = corner, topEnd = BubbleTailCorner, bottomEnd = corner, bottomStart = corner)
    } else {
        RoundedCornerShape(topStart = BubbleTailCorner, topEnd = corner, bottomEnd = corner, bottomStart = corner)
    }
    val contentColor = contentColorFor(color)
    Box(
        modifier = modifier
            .clipDrawing(shape)
            .background(color)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interactionSource, indication = ripple(), onClick = onClick)
                } else {
                    Modifier
                },
            )
            // MarkdownBlock 自带 4dp 的水平内边距
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
    }
}

/**
 * 只裁剪绘制内容，不像 [clip] 那样把形状设成图层轮廓。
 *
 * 四个角半径不同时图层轮廓是 Path，Compose 判断触摸点是否落在轮廓内时用 Path 求交，
 * 坐标超过 8192px 后 float 精度不够，求交结果为空，长消息下半部分（例如展开的长代码块）就收不到触摸了。
 */
private fun Modifier.clipDrawing(shape: Shape): Modifier = drawWithCache {
    val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
    onDrawWithContent {
        clipPath(path) { this@onDrawWithContent.drawContent() }
    }
}

@Composable
private fun ChatMessageCitations(annotations: List<UIMessageAnnotation>) {
    var expand by remember { mutableStateOf(false) }
    val urls = remember(annotations) {
        annotations.map { annotation ->
            when (annotation) {
                is UIMessageAnnotation.UrlCitation -> annotation.url
            }
        }
    }
    Column(
        modifier = Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ChatMessageFileChip(
            text = stringResource(R.string.citations_count, annotations.size),
            onClick = { expand = !expand },
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = { FaviconRow(urls = urls, size = 18.dp) },
        )
        if (expand) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                ProvideTextStyle(
                    MaterialTheme.typography.labelMedium.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        annotations.fastForEachIndexed { index, annotation ->
                            when (annotation) {
                                is UIMessageAnnotation.UrlCitation -> {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Favicon(annotation.url, modifier = Modifier.size(20.dp))
                                        Text(
                                            text = buildAnnotatedString {
                                                append("${index + 1}. ")
                                                withLink(LinkAnnotation.Url(annotation.url)) {
                                                    append(annotation.title.urlDecode())
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private class EditablePartDraft(
    val id: kotlin.uuid.Uuid = kotlin.uuid.Uuid.random(),
    val original: UIMessagePart,
    val textState: TextFieldState? = null,
    val reasoningState: TextFieldState? = null,
    initialReasoningType: ReasoningType = ReasoningType.REASONING_TEXT,
    val toolNameState: TextFieldState? = null,
    val toolCallIdState: TextFieldState? = null,
    initialApprovalState: ToolApprovalState = ToolApprovalState.Auto,
    val toolInputState: TextFieldState? = null,
    val toolOutputState: TextFieldState? = null,
    val urlState: TextFieldState? = null,
    val fileNameState: TextFieldState? = null,
    val metaState: TextFieldState? = null,
) {
    var reasoningType by mutableStateOf(initialReasoningType)
    var approvalState by mutableStateOf(initialApprovalState)

    fun parseMetadataOrOriginal(fallback: JsonObject?): JsonObject? {
        val raw = metaState?.text?.toString() ?: return fallback
        if (raw.isBlank()) return null
        return runCatching {
            JsonInstantPretty.parseToJsonElement(raw).jsonObject
        }.getOrElse { fallback }
    }

    fun isMetadataInvalid(): Boolean {
        val raw = metaState?.text?.toString() ?: return false
        if (raw.isBlank()) return false
        return runCatching {
            JsonInstantPretty.parseToJsonElement(raw).jsonObject
        }.isFailure
    }

    fun toPart(): UIMessagePart = when (original) {
        is UIMessagePart.Text -> original.copy(
            text = textState?.text?.toString() ?: original.text,
            metadata = parseMetadataOrOriginal(original.metadata),
        )

        is UIMessagePart.Reasoning -> original.copy(
            reasoning = reasoningState?.text?.toString() ?: original.reasoning,
            reasoningType = reasoningType,
            metadata = parseMetadataOrOriginal(original.metadata),
        )

        is UIMessagePart.Tool -> {
            val newOut = toolOutputState?.text?.toString().orEmpty()
            val nonText = original.output.filterNot { it is UIMessagePart.Text }
            val nextOutput = if (newOut.isEmpty() && nonText.isEmpty()) {
                emptyList()
            } else {
                listOf(UIMessagePart.Text(newOut)) + nonText
            }
            original.copy(
                toolName = toolNameState?.text?.toString() ?: original.toolName,
                toolCallId = toolCallIdState?.text?.toString() ?: original.toolCallId,
                approvalState = approvalState,
                input = toolInputState?.text?.toString() ?: original.input,
                output = nextOutput,
                metadata = parseMetadataOrOriginal(original.metadata),
            )
        }

        is UIMessagePart.Image -> original.copy(
            url = urlState?.text?.toString() ?: original.url,
        )

        is UIMessagePart.Document -> original.copy(
            fileName = fileNameState?.text?.toString() ?: original.fileName,
            url = urlState?.text?.toString() ?: original.url,
        )

        else -> original
    }

    companion object {
        private fun encodeMeta(meta: JsonObject?): String =
            meta?.let { JsonInstantPretty.encodeToString(JsonObject.serializer(), it) }.orEmpty()

        fun fromPart(part: UIMessagePart): EditablePartDraft = when (part) {
            is UIMessagePart.Text -> EditablePartDraft(
                original = part,
                textState = TextFieldState(part.text),
                metaState = TextFieldState(encodeMeta(part.metadata)),
            )

            is UIMessagePart.Reasoning -> EditablePartDraft(
                original = part,
                reasoningState = TextFieldState(part.reasoning),
                initialReasoningType = part.reasoningType,
                metaState = TextFieldState(encodeMeta(part.metadata)),
            )

            is UIMessagePart.Tool -> {
                val outText = part.output.filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n") { it.text }
                EditablePartDraft(
                    original = part,
                    toolNameState = TextFieldState(part.toolName),
                    toolCallIdState = TextFieldState(part.toolCallId),
                    initialApprovalState = part.approvalState,
                    toolInputState = TextFieldState(part.input),
                    toolOutputState = TextFieldState(outText),
                    metaState = TextFieldState(encodeMeta(part.metadata)),
                )
            }

            is UIMessagePart.Image -> EditablePartDraft(
                original = part,
                urlState = TextFieldState(part.url),
            )

            is UIMessagePart.Document -> EditablePartDraft(
                original = part,
                fileNameState = TextFieldState(part.fileName),
                urlState = TextFieldState(part.url),
            )

            else -> EditablePartDraft(original = part)
        }
    }
}

/**
 * 助手消息深度结构化编辑器（融合可视化部件编辑与底层 Raw JSON 源码编辑）：
 * 1. 可视化部件模式：支持增删、上下移动、单步 Roll / 重跑工具，直接编辑 Reasoning / Tool (input, output, toolName, toolCallId, approvalState, metadata) / Text 等部件。
 * 2. 底层 JSON 源码模式：直接暴露整条 UIMessage 在数据库中的完整 JSON 结构，支持任意底层字段修改与语法校验。
 *
 * 所有多行输入框统一采用基于 [TextFieldState] 的新版 `OutlinedTextField` + 独立 `scrollState` + 稳定 `key(draft.id)`，
 * 避免老版 `value: String` 在获焦/弹出键盘时按初始 `TextRange.Zero` 将视图强行拉回顶部，
 * 且不用 `rememberTextFieldState`（防止超长消息切后台触发 TransactionTooLargeException）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessagePartsEditorSheet(
    message: UIMessage,
    onDismissRequest: () -> Unit,
    onSaveMessage: (UIMessage, asNewBranch: Boolean) -> Unit,
    onRegeneratePart: (partIndex: Int, rerunTool: Boolean) -> Unit,
) {
    val context = LocalContext.current
    var baseMessage by remember(message.id) { mutableStateOf(message) }
    val editableDrafts = remember(message.id) {
        mutableStateListOf<EditablePartDraft>().apply {
            message.parts.forEach { add(EditablePartDraft.fromPart(it)) }
        }
    }
    val expandedMetaIds = remember(message.id) { mutableStateListOf<kotlin.uuid.Uuid>() }
    var isRawJsonMode by remember(message.id) { mutableStateOf(false) }
    val rawJsonState = remember(message.id) {
        val initialJson = runCatching {
            JsonInstantPretty.encodeToString(UIMessage.serializer(), message)
        }.getOrElse { "" }
        TextFieldState(initialJson)
    }
    val rawJsonScrollState = rememberScrollState()
    val outerScrollState = rememberScrollState()
    var jsonError by remember(message.id) { mutableStateOf<String?>(null) }

    fun buildCurrentMessageFromParts(): UIMessage =
        baseMessage.copy(parts = editableDrafts.map { it.toPart() })

    fun syncPartsToRawJson() {
        val encoded = runCatching {
            JsonInstantPretty.encodeToString(UIMessage.serializer(), buildCurrentMessageFromParts())
        }.getOrNull()
        if (encoded != null) {
            rawJsonState.setTextAndPlaceCursorAtEnd(encoded)
        }
        jsonError = null
    }

    fun tryApplyRawJsonToParts(): UIMessage? {
        return runCatching {
            JsonInstantPretty.decodeFromString(UIMessage.serializer(), rawJsonState.text.toString())
        }.fold(
            onSuccess = { parsed ->
                jsonError = null
                baseMessage = parsed
                editableDrafts.clear()
                parsed.parts.forEach { editableDrafts.add(EditablePartDraft.fromPart(it)) }
                expandedMetaIds.clear()
                parsed
            },
            onFailure = { err ->
                jsonError = err.message ?: "JSON 格式解析失败"
                null
            }
        )
    }

    me.rerere.rikkahub.ui.custom.UIModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetGesturesEnabled = false,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Expanded,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "编辑消息与底层存储",
                    style = MaterialTheme.typography.titleMedium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = !isRawJsonMode,
                        onClick = {
                            if (isRawJsonMode) {
                                if (tryApplyRawJsonToParts() != null) {
                                    isRawJsonMode = false
                                }
                            }
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = HugeIcons.Edit01,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                        label = { Text("可视化部件 (${editableDrafts.size} 步)") },
                    )
                    FilterChip(
                        selected = isRawJsonMode,
                        onClick = {
                            if (!isRawJsonMode) {
                                syncPartsToRawJson()
                                isRawJsonMode = true
                            }
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = HugeIcons.Code,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                        label = { Text("底层 JSON 源码") },
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(outerScrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isRawJsonMode) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "UIMessage 原始 JSON 存储结构",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = {
                                            val parsed = tryApplyRawJsonToParts()
                                            if (parsed != null) {
                                                val formatted = JsonInstantPretty.encodeToString(
                                                    UIMessage.serializer(),
                                                    parsed,
                                                )
                                                rawJsonState.setTextAndPlaceCursorAtEnd(formatted)
                                            }
                                        }
                                    ) {
                                        Text("格式化校验", style = MaterialTheme.typography.labelSmall)
                                    }
                                    TextButton(
                                        onClick = {
                                            context.writeClipboardText(rawJsonState.text.toString())
                                        }
                                    ) {
                                        Icon(
                                            imageVector = HugeIcons.Copy01,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "复制 JSON",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(start = 4.dp),
                                        )
                                    }
                                }
                            }

                            LaunchedEffect(rawJsonState.text) {
                                if (jsonError != null) jsonError = null
                            }
                            OutlinedTextField(
                                state = rawJsonState,
                                scrollState = rawJsonScrollState,
                                label = { Text("完整消息 JSON (parts / metadata / usage / modelSnapshot 等)") },
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.fillMaxWidth(),
                                lineLimits = TextFieldLineLimits.MultiLine(
                                    minHeightInLines = 10,
                                    maxHeightInLines = 22,
                                ),
                                isError = jsonError != null,
                            )

                            jsonError?.let { err ->
                                Text(
                                    text = "JSON 解析错误: $err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                } else {
                    editableDrafts.forEachIndexed { index, draft ->
                        key(draft.id) {
                            val showMeta = draft.id in expandedMetaIds
                            val part = draft.original
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val partLabel = when (part) {
                                            is UIMessagePart.Reasoning -> "#${index + 1} 思考 (Reasoning)"
                                            is UIMessagePart.Tool -> {
                                                val currentName = draft.toolNameState?.text?.toString()?.ifBlank { part.toolName } ?: part.toolName
                                                "#${index + 1} 工具 ($currentName)"
                                            }
                                            is UIMessagePart.Text -> "#${index + 1} 正文 (Text)"
                                            else -> "#${index + 1} ${part::class.simpleName}"
                                        }
                                        Text(
                                            text = partLabel,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (part is UIMessagePart.Tool) {
                                                TextButton(onClick = { onRegeneratePart(index, true) }) {
                                                    Text("重跑工具", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            TextButton(onClick = { onRegeneratePart(index, false) }) {
                                                Text("从此步 Roll", style = MaterialTheme.typography.labelSmall)
                                            }
                                            ChatMessageActionButton(
                                                icon = HugeIcons.Settings03,
                                                contentDescription = "展开/收起底层字段",
                                                onClick = {
                                                    if (showMeta) expandedMetaIds.remove(draft.id)
                                                    else expandedMetaIds.add(draft.id)
                                                },
                                            )
                                            if (index > 0) {
                                                ChatMessageActionButton(
                                                    icon = HugeIcons.ArrowUp01,
                                                    contentDescription = "上移此步",
                                                    onClick = {
                                                        val item = editableDrafts.removeAt(index)
                                                        editableDrafts.add(index - 1, item)
                                                    },
                                                )
                                            }
                                            if (index < editableDrafts.lastIndex) {
                                                ChatMessageActionButton(
                                                    icon = HugeIcons.ArrowDown01,
                                                    contentDescription = "下移此步",
                                                    onClick = {
                                                        val item = editableDrafts.removeAt(index)
                                                        editableDrafts.add(index + 1, item)
                                                    },
                                                )
                                            }
                                            if (editableDrafts.size > 1) {
                                                ChatMessageActionButton(
                                                    icon = HugeIcons.Delete01,
                                                    contentDescription = "删除此部件",
                                                    onClick = {
                                                        expandedMetaIds.remove(draft.id)
                                                        editableDrafts.removeAt(index)
                                                    },
                                                )
                                            }
                                        }
                                    }

                                    when (part) {
                                        is UIMessagePart.Text -> {
                                            val textFieldState = draft.textState
                                            if (textFieldState != null) {
                                                OutlinedTextField(
                                                    state = textFieldState,
                                                    scrollState = rememberScrollState(),
                                                    label = { Text("正文内容 (text)") },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    lineLimits = TextFieldLineLimits.MultiLine(
                                                        minHeightInLines = 2,
                                                        maxHeightInLines = 10,
                                                    ),
                                                )
                                            }
                                            if (showMeta && draft.metaState != null) {
                                                PartMetadataEditorField(
                                                    metaState = draft.metaState,
                                                    isError = draft.isMetadataInvalid(),
                                                )
                                            }
                                        }

                                        is UIMessagePart.Reasoning -> {
                                            val reasoningFieldState = draft.reasoningState
                                            if (reasoningFieldState != null) {
                                                OutlinedTextField(
                                                    state = reasoningFieldState,
                                                    scrollState = rememberScrollState(),
                                                    label = { Text("思考过程 (reasoning)") },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    lineLimits = TextFieldLineLimits.MultiLine(
                                                        minHeightInLines = 2,
                                                        maxHeightInLines = 8,
                                                    ),
                                                )
                                            }
                                            if (showMeta) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = "思考类型:",
                                                        style = MaterialTheme.typography.labelSmall,
                                                    )
                                                    ReasoningType.entries.forEach { rType ->
                                                        FilterChip(
                                                            selected = draft.reasoningType == rType,
                                                            onClick = { draft.reasoningType = rType },
                                                            label = { Text(rType.name, style = MaterialTheme.typography.labelSmall) },
                                                        )
                                                    }
                                                }
                                                if (draft.metaState != null) {
                                                    PartMetadataEditorField(
                                                        metaState = draft.metaState,
                                                        isError = draft.isMetadataInvalid(),
                                                    )
                                                }
                                            }
                                        }

                                        is UIMessagePart.Tool -> {
                                            if (showMeta) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    draft.toolNameState?.let { st ->
                                                        OutlinedTextField(
                                                            state = st,
                                                            label = { Text("工具名 (toolName)") },
                                                            lineLimits = TextFieldLineLimits.SingleLine,
                                                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                    }
                                                    draft.toolCallIdState?.let { st ->
                                                        OutlinedTextField(
                                                            state = st,
                                                            label = { Text("调用 ID (toolCallId)") },
                                                            lineLimits = TextFieldLineLimits.SingleLine,
                                                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                    }
                                                }
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                                    itemVerticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text("审批状态:", style = MaterialTheme.typography.labelSmall)
                                                    val states = listOf(
                                                        "Auto" to ToolApprovalState.Auto,
                                                        "Approved" to ToolApprovalState.Approved,
                                                        "Pending" to ToolApprovalState.Pending,
                                                        "Denied" to ToolApprovalState.Denied("Denied"),
                                                    )
                                                    states.forEach { (label, stateObj) ->
                                                        val selected = draft.approvalState::class == stateObj::class
                                                        FilterChip(
                                                            selected = selected,
                                                            onClick = { draft.approvalState = stateObj },
                                                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                                        )
                                                    }
                                                }
                                            }
                                            draft.toolInputState?.let { st ->
                                                OutlinedTextField(
                                                    state = st,
                                                    scrollState = rememberScrollState(),
                                                    label = { Text("工具调用入参 (input JSON)") },
                                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    modifier = Modifier.fillMaxWidth(),
                                                    lineLimits = TextFieldLineLimits.MultiLine(
                                                        minHeightInLines = 2,
                                                        maxHeightInLines = 8,
                                                    ),
                                                )
                                            }
                                            draft.toolOutputState?.let { st ->
                                                OutlinedTextField(
                                                    state = st,
                                                    scrollState = rememberScrollState(),
                                                    label = { Text("工具返回结果 (output，留空视为未执行)") },
                                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    modifier = Modifier.fillMaxWidth(),
                                                    lineLimits = TextFieldLineLimits.MultiLine(
                                                        minHeightInLines = 2,
                                                        maxHeightInLines = 10,
                                                    ),
                                                )
                                            }
                                            if (showMeta && draft.metaState != null) {
                                                PartMetadataEditorField(
                                                    metaState = draft.metaState,
                                                    isError = draft.isMetadataInvalid(),
                                                )
                                            }
                                        }

                                        is UIMessagePart.Image -> {
                                            draft.urlState?.let { st ->
                                                OutlinedTextField(
                                                    state = st,
                                                    label = { Text("图片地址 (url)") },
                                                    lineLimits = TextFieldLineLimits.SingleLine,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }

                                        is UIMessagePart.Document -> {
                                            draft.fileNameState?.let { st ->
                                                OutlinedTextField(
                                                    state = st,
                                                    label = { Text("文件名 (fileName)") },
                                                    lineLimits = TextFieldLineLimits.SingleLine,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                            draft.urlState?.let { st ->
                                                OutlinedTextField(
                                                    state = st,
                                                    label = { Text("文档地址 (url)") },
                                                    lineLimits = TextFieldLineLimits.SingleLine,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }

                                        else -> {}
                                    }
                                }
                            }
                        }
                    }

                    // 底部快捷新增部件栏
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(
                            onClick = {
                                editableDrafts.add(EditablePartDraft.fromPart(UIMessagePart.Text(text = "")))
                            }
                        ) {
                            Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(14.dp))
                            Text("新增正文 (Text)", modifier = Modifier.padding(start = 4.dp))
                        }
                        TextButton(
                            onClick = {
                                editableDrafts.add(EditablePartDraft.fromPart(UIMessagePart.Reasoning(reasoning = "")))
                            }
                        ) {
                            Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(14.dp))
                            Text("新增思考 (Reasoning)", modifier = Modifier.padding(start = 4.dp))
                        }
                        TextButton(
                            onClick = {
                                editableDrafts.add(
                                    EditablePartDraft.fromPart(
                                        UIMessagePart.Tool(
                                            toolCallId = "call_${kotlin.uuid.Uuid.random().toString().take(8)}",
                                            toolName = "workspace_terminal",
                                            input = "{}",
                                            output = listOf(UIMessagePart.Text("{}")),
                                            approvalState = ToolApprovalState.Auto,
                                        )
                                    )
                                )
                            }
                        ) {
                            Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(14.dp))
                            Text("新增工具块 (Tool)", modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(onClick = onDismissRequest) {
                    Text(stringResource(android.R.string.cancel))
                }
                TextButton(
                    onClick = {
                        val finalMsg = if (isRawJsonMode) {
                            tryApplyRawJsonToParts() ?: return@TextButton
                        } else {
                            buildCurrentMessageFromParts()
                        }
                        onSaveMessage(finalMsg, false)
                    }
                ) {
                    Text("原地覆盖保存")
                }
                FilledTonalButton(
                    onClick = {
                        val finalMsg = if (isRawJsonMode) {
                            tryApplyRawJsonToParts() ?: return@FilledTonalButton
                        } else {
                            buildCurrentMessageFromParts()
                        }
                        onSaveMessage(finalMsg, true)
                    }
                ) {
                    Text("保存为新分支")
                }
            }
        }
    }
}

@Composable
private fun PartMetadataEditorField(
    metaState: TextFieldState,
    isError: Boolean,
) {
    OutlinedTextField(
        state = metaState,
        scrollState = rememberScrollState(),
        label = { Text("底层元数据 (metadata JSON，可留空)") },
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth(),
        lineLimits = TextFieldLineLimits.MultiLine(
            minHeightInLines = 1,
            maxHeightInLines = 6,
        ),
        isError = isError,
    )
}

@Composable
private fun PluginMessagePartRenderer(
    runtime: me.rerere.plugin.runtime.PluginRuntime,
    reg: me.rerere.plugin.registry.PluginRegistration,
    part: UIMessagePart,
) {
    val host = org.koin.compose.koinInject<me.rerere.plugin.host.PluginHost>()
    val spec = reg.uiSpec
    val path = (spec["path"] as? kotlinx.serialization.json.JsonPrimitive)?.content
    val explicitHeight = (spec["height"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
    val heightDp = (explicitHeight ?: 160).coerceIn(36, 800)
    val partJsonElement = remember(part) {
        me.rerere.rikkahub.utils.JsonInstant.encodeToJsonElement(UIMessagePart.serializer(), part)
    }
    if (!path.isNullOrBlank()) {
        me.rerere.rikkahub.ui.pages.extensions.plugin.PluginWebViewBox(
            pluginId = runtime.id,
            path = path,
            argsJson = partJsonElement.toString(),
            autoHeight = explicitHeight == null,
            initialHeightDp = heightDp,
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp.dp),
        )
    } else {
        val rendered = me.rerere.rikkahub.ui.pages.extensions.plugin.rememberPluginRendered(runtime.id, reg.handlerId, partJsonElement, part)
        rendered?.exceptionOrNull()?.let { me.rerere.rikkahub.ui.pages.extensions.plugin.PluginRenderError(it) }
        val content = rendered?.getOrNull()
        if (!content.isNullOrEmpty()) {
            if (content.trimStart().startsWith("<")) {
                me.rerere.rikkahub.ui.pages.extensions.plugin.PluginWebViewBox(
                    pluginId = runtime.id,
                    path = "",
                    argsJson = partJsonElement.toString(),
                    inlineHtml = content,
                    autoHeight = explicitHeight == null,
                    initialHeightDp = heightDp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heightDp.dp),
                )
            } else {
                MarkdownBlock(content = content)
            }
        }
    }
}

/**
 * 递归渲染自定义消息积木树 [me.rerere.rikkahub.data.model.UIMessageNode]
 */
@Composable
private fun rememberChatMessageParts(
    node: MessageNode,
    message: UIMessage,
    assistant: Assistant?,
    model: Model?,
    loading: Boolean,
    regexDepth: Int?,
    isSubAgentConversation: Boolean,
    isFavorite: Boolean,
    onToggleFavorite: (() -> Unit)?,
    onUpdate: (MessageNode) -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onOpenPartsEditor: () -> Unit,
    onFork: () -> Unit,
    onWebViewPreview: () -> Unit,
    onOpenActionSheet: () -> Unit,
    onTranslate: ((UIMessage, Locale) -> Unit)?,
    onClearTranslation: (UIMessage) -> Unit,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)?,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
    onRegeneratePart: ((partIndex: Int, rerunTool: Boolean) -> Unit)?,
    onEditToolCall: ((toolCallId: String, newInput: String, newOutputText: String?, action: ToolEditAction) -> Unit)?,
): Map<String, @Composable (me.rerere.rikkahub.ui.custom.UINodeRenderInfo) -> Unit> {
    // 通用节点由 RenderUINode 绘制；这里只提供消息专属的上下文与业务节点（头像、正文、思考、操作栏……）
    val settings = LocalSettings.current
    val displaySetting = settings.displaySetting
    val defaultUser = stringResource(R.string.user_default_name)
    val defaultAssistant = stringResource(R.string.assistant_page_default_assistant)
    val timeStr = remember(message.createdAt) {
        message.createdAt.toJavaLocalDateTime().toMessageTimeString()
    }
    // 消息的原版部件：主题用 Host("名字") 放置（Avatar()、MarkdownBody() 等是它们的简写）
    val workspaceId = assistant?.workspaceId?.toString()
    return mapOf(
            "avatar" to { info ->
                val sizeDp = info.node.avatarSizeDp.coerceAtLeast(1f).dp
                val avatarShape = info.node.toAvatarShape(cut = me.rerere.rikkahub.ui.custom.isUICutCornerShape())
                Box(modifier = info.modifier.clip(avatarShape)) {
                    if (message.role == MessageRole.USER) {
                        me.rerere.rikkahub.ui.components.ui.UIAvatar(
                            name = displaySetting.userNickname,
                            modifier = Modifier.size(sizeDp).clip(avatarShape),
                            value = displaySetting.userAvatar,
                            loading = false,
                        )
                    } else if (assistant?.useAssistantAvatar == true) {
                        me.rerere.rikkahub.ui.components.ui.UIAvatar(
                            name = assistant.name,
                            modifier = Modifier.size(sizeDp).clip(avatarShape),
                            value = assistant.avatar,
                            loading = loading,
                        )
                    } else if (model != null) {
                        me.rerere.rikkahub.ui.components.ui.AutoAIIcon(
                            name = model.modelId,
                            modifier = Modifier.size(sizeDp).clip(avatarShape),
                            loading = loading,
                        )
                    } else {
                        me.rerere.rikkahub.ui.components.ui.UIAvatar(
                            name = assistant?.name.orEmpty(),
                            modifier = Modifier.size(sizeDp).clip(avatarShape),
                            value = assistant?.avatar ?: me.rerere.rikkahub.data.model.Avatar.Dummy,
                            loading = loading,
                        )
                    }
                }
            },
            "model_icon" to { info ->
                val sizeDp = info.node.avatarSizeDp.coerceAtLeast(1f).dp
                if (model != null) {
                    me.rerere.rikkahub.ui.components.ui.AutoAIIcon(
                        name = model.modelId,
                        modifier = info.modifier.size(sizeDp),
                        loading = loading,
                    )
                }
            },
            "author_name" to { info ->
                val defaultUser = stringResource(R.string.user_default_name)
                val defaultAssistant = stringResource(R.string.assistant_page_default_assistant)
                val authorText = if (message.role == MessageRole.USER) {
                    displaySetting.userNickname.ifEmpty { defaultUser }
                } else if (assistant?.useAssistantAvatar == true || model == null) {
                    assistant?.name?.ifEmpty { defaultAssistant } ?: defaultAssistant
                } else {
                    model.displayName.ifEmpty { model.modelId }
                }
                Text(
                    text = authorText,
                    style = MaterialTheme.typography.labelLargeEmphasized.merge(info.textStyle),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = info.modifier,
                )
            },
            "model_name" to { info ->
                val modelText = model?.displayName?.ifEmpty { model.modelId }
                    ?: assistant?.name?.ifEmpty { stringResource(R.string.assistant_page_default_assistant) }
                    ?: "AI"
                Text(
                    text = modelText,
                    style = MaterialTheme.typography.labelMedium.merge(info.textStyle),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = info.modifier,
                )
            },
            "timestamp" to { info ->
                val colorScheme = MaterialTheme.colorScheme
                val timeStr = remember(message.createdAt) {
                    message.createdAt.toJavaLocalDateTime().toMessageTimeString()
                }
                Text(
                    text = timeStr,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = if (info.textColor != Color.Unspecified) info.textColor
                        else colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                    ),
                    maxLines = 1,
                    modifier = info.modifier,
                )
            },
            "branch_pager" to { info ->
                ChatMessageBranchSelector(
                    node = node,
                    modifier = info.modifier,
                    onUpdate = onUpdate,
                )
            },
            "reasoning_block" to { info ->
                CompositionLocalProvider(LocalWorkspaceId provides workspaceId) {
                    Column(modifier = info.modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MessagePartsBlock(
                            assistant = assistant,
                            regexDepth = regexDepth,
                            isSubAgentConversation = isSubAgentConversation,
                            role = message.role,
                            model = model,
                            parts = message.parts,
                            annotations = emptyList(),
                            loading = loading,
                            renderMode = MessagePartsRenderMode.LEADING_REASONING_AND_TOOLS,
                            wrapTextInDefaultBubble = false,
                            onToolApproval = onToolApproval,
                            onToolAnswer = onToolAnswer,
                            onUserMessageClick = null,
                            onRegeneratePart = onRegeneratePart,
                            onEditToolCall = onEditToolCall,
                        )
                    }
                }
            },
            "markdown_body" to { info ->
                CompositionLocalProvider(LocalWorkspaceId provides workspaceId) {
                    Column(modifier = info.modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MessagePartsBlock(
                            assistant = assistant,
                            regexDepth = regexDepth,
                            isSubAgentConversation = isSubAgentConversation,
                            role = message.role,
                            model = model,
                            parts = message.parts,
                            annotations = message.annotations,
                            loading = loading,
                            renderMode = MessagePartsRenderMode.FROM_FIRST_CONTENT,
                            wrapTextInDefaultBubble = false,
                            onToolApproval = onToolApproval,
                            onToolAnswer = onToolAnswer,
                            onUserMessageClick = null,
                            onRegeneratePart = onRegeneratePart,
                            onEditToolCall = onEditToolCall,
                        )
                    }
                }
            },
            "message_parts" to { info ->
                CompositionLocalProvider(LocalWorkspaceId provides workspaceId) {
                    Column(modifier = info.modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MessagePartsBlock(
                            assistant = assistant,
                            regexDepth = regexDepth,
                            isSubAgentConversation = isSubAgentConversation,
                            role = message.role,
                            model = model,
                            parts = message.parts,
                            annotations = message.annotations,
                            loading = loading,
                            renderMode = MessagePartsRenderMode.ALL,
                            wrapTextInDefaultBubble = false,
                            onToolApproval = onToolApproval,
                            onToolAnswer = onToolAnswer,
                            onUserMessageClick = null,
                            onRegeneratePart = onRegeneratePart,
                            onEditToolCall = onEditToolCall,
                        )
                    }
                }
            },
            "translation" to { info ->
                message.translation?.let { translation ->
                    Box(modifier = info.modifier) {
                        CollapsibleTranslationText(
                            content = translation,
                            onClickCitation = {},
                        )
                    }
                }
            },
            "edited_files" to { info ->
                Box(modifier = info.modifier) {
                    EditedFilesList(
                        parts = message.parts,
                        assistant = assistant,
                    )
                }
            },
            "nerd_stats" to { info ->
                val colorScheme = MaterialTheme.colorScheme
                val statsColor = if (info.textColor != Color.Unspecified) {
                    info.textColor
                } else {
                    colorScheme.secondary.copy(alpha = 0.55f)
                }
                ChatMessageNerdLine(
                    message = message,
                    modifier = info.modifier,
                    color = statsColor,
                )
            },
            "action_bar" to { info ->
                CustomChatMessageActionButtons(
                    actionItems = info.node.actionItems,
                    message = message,
                    node = node,
                    onUpdate = onUpdate,
                    onRegenerate = onRegenerate,
                    onEdit = onEdit,
                    onOpenPartsEditor = onOpenPartsEditor,
                    onFork = onFork,
                    isFavorite = isFavorite,
                    onToggleFavorite = onToggleFavorite,
                    onWebViewPreview = onWebViewPreview,
                    onOpenActionSheet = onOpenActionSheet,
                    onTranslate = onTranslate,
                    onClearTranslation = onClearTranslation,
                    modifier = info.modifier,
                )
            },
        "plugin_footer" to { info ->
            Box(info.modifier) {
                me.rerere.rikkahub.ui.pages.extensions.plugin.PluginMessageFooterMounts(
                    message = message,
                    conversationId = null,
                    assistantId = assistant?.id?.toString(),
                )
            }
        },
    )
}

@Composable
internal fun RenderUICanvasPrimitive(
    drawType: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = size.minDimension / 2f
        when (drawType.lowercase()) {
            "circle", "dot" -> {
                drawCircle(color = color, radius = r * 0.8f, center = androidx.compose.ui.geometry.Offset(cx, cy))
            }
            "ring" -> {
                drawCircle(
                    color = color,
                    radius = r * 0.78f,
                    center = androidx.compose.ui.geometry.Offset(cx, cy),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = (r * 0.22f).coerceAtLeast(2f)),
                )
            }
            else -> Unit
        }
    }
}


