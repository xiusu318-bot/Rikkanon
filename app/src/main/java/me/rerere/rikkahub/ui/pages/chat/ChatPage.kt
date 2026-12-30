package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.allChildConversationIds
import me.rerere.rikkahub.data.model.hierarchicalSubAgentLabel
import me.rerere.rikkahub.data.model.resolveLogicalSubAgentId
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.ui.components.DotLoading
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceTerminalSessionManager
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceTerminalTab
import me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspaceTerminalTabInfo
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.SubAgentState
import me.rerere.rikkahub.service.canContinueGenerationFromToolTail
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.FilesPickerSheet
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.completion.WorkspaceCompletionProvider
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.custom.LocalActiveUIPreset
import me.rerere.rikkahub.ui.custom.LocalChatHazeState
import me.rerere.rikkahub.ui.custom.resolveActiveUIPreset
import me.rerere.rikkahub.ui.custom.resolveUIColor
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

@Composable
fun ChatPage(id: Uuid, text: String?, files: List<Uri>, nodeId: Uuid? = null) {
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(id.toString())
        }
    )
    val filesManager: FilesManager = koinInject()
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()

    val setting by vm.settings.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val currentChatModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // Handle back press when drawer is open
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch {
            drawerState.close()
        }
    }

    // Clear input focus so popup transitions cannot reopen the keyboard.
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
        }
    }

    val windowAdaptiveInfo = currentWindowDpSize()
    val isBigScreen =
        windowAdaptiveInfo.width > windowAdaptiveInfo.height && windowAdaptiveInfo.width >= 1100.dp

    // 进入大屏（永久抽屉）模式时重置抽屉状态为关闭，
    // 避免从横屏旋转回竖屏后，模态抽屉残留为打开状态且无法关闭（#1304）
    LaunchedEffect(isBigScreen) {
        if (isBigScreen && drawerState.isOpen) {
            drawerState.close()
        }
    }

    val startVoiceMode = rememberVoiceModeStarter(vm, setting)

    val inputState = vm.inputState

    // 初始化输入状态（处理传入的 files 和 text 参数）
    LaunchedEffect(files, text) {
        if (files.isNotEmpty()) {
            val localFiles = filesManager.createChatFilesByContents(files)
            val contentTypes = files.mapNotNull { file ->
                filesManager.getFileMimeType(file)
            }
            val parts = buildList {
                localFiles.forEachIndexed { index, file ->
                    val type = contentTypes.getOrNull(index)
                    if (type?.startsWith("image/") == true) {
                        add(UIMessagePart.Image(url = file.toString()))
                    } else if (type?.startsWith("video/") == true) {
                        add(UIMessagePart.Video(url = file.toString()))
                    } else if (type?.startsWith("audio/") == true) {
                        add(UIMessagePart.Audio(url = file.toString()))
                    }
                }
            }
            inputState.messageContent = parts
        }
        text?.base64Decode()?.let { decodedText ->
            if (decodedText.isNotEmpty()) {
                inputState.setMessageText(decodedText)
            }
        }
    }

    val chatListState = rememberLazyListState()
    LaunchedEffect(id, nodeId, conversation.messageNodes.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            if (nodeId != null) {
                val index = conversation.messageNodes.indexOfFirst { it.id == nodeId }
                if (index >= 0) {
                    chatListState.scrollToItem(index)
                }
            } else {
                chatListState.scrollToItem(conversation.messageNodes.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    val activeUIPreset = remember(setting) {
        setting.resolveActiveUIPreset()
    }
    val hasCustomLayout = activeUIPreset?.hasSlot("chat.layout") == true
    var customDrawerOpen by rememberSaveable(id) { mutableStateOf(false) }

    if (hasCustomLayout) {
        BackHandler(enabled = customDrawerOpen) {
            customDrawerOpen = false
        }
        LaunchedEffect(customDrawerOpen) {
            if (customDrawerOpen) {
                focusManager.clearFocus(force = true)
                softwareKeyboardController?.hide()
            }
        }
        ChatPageContent(
            onStartVoiceMode = startVoiceMode,
            inputState = inputState,
            loadingJob = loadingJob,
            processingStatus = processingStatus,
            setting = setting,
            conversation = conversation,
            drawerState = drawerState,
            navController = navController,
            vm = vm,
            chatListState = chatListState,
            assistant = assistant,
            currentChatModel = currentChatModel,
            bigScreen = isBigScreen,
            errors = errors,
            onDismissError = { vm.dismissError(it) },
            onClearAllErrors = { vm.clearAllErrors() },
            customLayoutActive = true,
            customDrawerOpen = customDrawerOpen,
            onSetCustomDrawerOpen = { customDrawerOpen = it },
        )
    } else when {
        isBigScreen -> {
            PermanentNavigationDrawer(
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = true,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
        }

        else -> {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = false,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
            BackHandler(drawerState.isOpen) {
                scope.launch { drawerState.close() }
            }
        }
    }
}

@Composable
private fun ChatPageContent(
    onStartVoiceMode: () -> Unit,
    inputState: ChatInputState,
    loadingJob: Job?,
    processingStatus: String? = null,
    setting: Settings,
    bigScreen: Boolean,
    conversation: Conversation,
    drawerState: DrawerState,
    navController: Navigator,
    vm: ChatVM,
    chatListState: LazyListState,
    assistant: Assistant,
    currentChatModel: Model?,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
    customLayoutActive: Boolean = false,
    customDrawerOpen: Boolean = false,
    onSetCustomDrawerOpen: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val workspaceRepository: WorkspaceRepository = koinInject()
    val pluginBridge: me.rerere.rikkahub.data.plugin.PluginBridge = koinInject()
    // 插件在主路上出错被跳过时给一条提示（错误详情在插件详情页）
    LaunchedEffect(pluginBridge) {
        pluginBridge.notices.collect { toaster.show(it, type = ToastType.Warning) }
    }
    val latestConversation by androidx.compose.runtime.rememberUpdatedState(conversation)

    var previewMode by rememberSaveable { mutableStateOf(false) }
    val hazeState = rememberHazeState()
    var showFilesSheet by remember { mutableStateOf(false) }
    val attachmentPickerActions = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = setting,
        onAttachmentAdded = { showFilesSheet = false },
    )
    val allowAudioVideoAttachments =
        currentChatModel?.findProvider(setting.providers) is ProviderSetting.Google

    val pluginSlashProvider = me.rerere.rikkahub.ui.components.ai.completion.rememberPluginSlashCompletionProvider(
        conversationId = conversation.id.toString(),
        assistantId = assistant.id.toString(),
    )
    val completionProviders = remember(assistant.workspaceId, conversation.workspaceCwd, workspaceRepository, pluginSlashProvider) {
        buildList {
            assistant.workspaceId?.let { workspaceId ->
                add(
                    WorkspaceCompletionProvider(
                        workspaceId = workspaceId.toString(),
                        repository = workspaceRepository,
                        currentCwd = conversation.workspaceCwd,
                    )
                )
            }
            add(pluginSlashProvider)
        }
    }

    TTSAutoPlay(vm = vm, setting = setting, conversation = conversation)

    val rootUIPreset = LocalActiveUIPreset.current
    val activeUIPreset = remember(setting) {
        setting.resolveActiveUIPreset()
    }
    val renderTopBar: @Composable (Boolean, (() -> Unit)?) -> Unit = { inCustom, onOpenDrawer ->
        TopBar(
            settings = setting,
            assistant = assistant,
            chatModel = currentChatModel,
            conversation = conversation,
            workspaceRepository = workspaceRepository,
            vm = vm,
            navController = navController,
            bigScreen = bigScreen,
            drawerState = drawerState,
            previewMode = previewMode,
            onNewChat = {
                onSetCustomDrawerOpen(false)
                navigateToChatPage(navController)
            },
            onClickMenu = {
                previewMode = !previewMode
            },
            onUpdateTitle = {
                vm.updateTitle(it)
            },
            inCustomLayout = inCustom,
            onOpenDrawer = onOpenDrawer,
        )
    }
    val renderChatInput: @Composable (Boolean, Modifier) -> Unit = { inCustom, inputModifier ->
        val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
        val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
        ChatInput(
            onStartVoiceMode = onStartVoiceMode,
            voiceState = voiceState,
            onStopVoiceMode = vm.voiceSession::stop,
            inCustomLayout = inCustom,
            modifier = inputModifier,
            state = inputState,
            messageQueue = messageQueue,
            onRemoveQueuedMessage = vm::removeQueuedMessage,
            onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
            onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
            onResumeMessageQueue = vm::resumeMessageQueue,
            loading = loadingJob != null,
            canContinueGeneration = canContinueGenerationFromToolTail(conversation),
            onContinueClick = {
                vm.continueGeneration()
                scope.launch {
                    delay(100.milliseconds)
                    chatListState.scrollToItem(latestConversation.messageNodes.size + 5)
                }
            },
            settings = setting,
            assistant = assistant,
            chatModel = currentChatModel,
            conversationId = conversation.id.toString(),
            hazeState = hazeState,
            completionProviders = completionProviders,
            onCancelClick = {
                vm.stopGeneration()
            },
            onUpdateSearchMode = { mode ->
                vm.updateSearch(
                    enableWebSearch = mode == SearchMode.LOCAL,
                    builtInSearch = mode == SearchMode.BUILT_IN,
                )
            },
            onSendClick = {
                if (currentChatModel == null) {
                    toaster.show("请先选择模型", type = ToastType.Error)
                } else {
                    if (inputState.isEditing()) {
                        vm.handleMessageEdit(
                            parts = inputState.getContents(),
                            messageId = inputState.editingMessage!!,
                        )
                    } else {
                        vm.handleMessageSend(inputState.getContents())
                        scope.launch {
                            delay(100.milliseconds)
                            chatListState.scrollToItem(latestConversation.messageNodes.size + 5)
                        }
                    }
                    inputState.clearInput()
                }
            },
            onLongSendClick = {
                if (inputState.isEditing()) {
                    vm.handleMessageEdit(
                        parts = inputState.getContents(),
                        messageId = inputState.editingMessage!!,
                    )
                } else {
                    vm.handleMessageSend(content = inputState.getContents(), answer = false)
                    scope.launch {
                        chatListState.scrollToItem(latestConversation.messageNodes.size + 5)
                    }
                }
                inputState.clearInput()
            },
            onUpdateChatModel = vm::setChatModel,
            onUpdateAssistant = vm::updateAssistant,
            onUpdateSearchService = { index ->
                vm.updateSettings { it.copy(searchServiceSelected = index) }
            },
            onMoreClick = {
                showFilesSheet = true
            },
        )
    }
    val renderChatList: @Composable (androidx.compose.foundation.layout.PaddingValues, Modifier) -> Unit = { listPadding, listModifier ->
        ChatList(
            innerPadding = listPadding,
            modifier = listModifier,
            conversation = conversation,
            state = chatListState,
            loading = loadingJob != null,
            processingStatus = processingStatus,
            previewMode = previewMode,
            settings = setting,
            hazeState = hazeState,
            errors = errors,
            onDismissError = onDismissError,
            onClearAllErrors = onClearAllErrors,
            onRegenerate = {
                vm.regenerateAtMessage(it)
            },
            onEdit = {
                inputState.editingMessage = it.id
                inputState.setContents(it.parts)
            },
            onForkMessage = {
                scope.launch {
                    val fork = vm.forkMessage(message = it)
                    navigateToChatPage(navController, chatId = fork.id)
                }
            },
            onForkMinimalMessage = {
                scope.launch {
                    val fork = vm.forkMinimalMessage(message = it)
                    navigateToChatPage(navController, chatId = fork.id)
                }
            },
            onDelete = {
                if (loadingJob != null) {
                    vm.showDeleteBlockedWhileGeneratingError()
                } else {
                    vm.deleteMessage(it)
                }
            },
            onUpdateMessage = { newNode ->
                vm.updateConversation(
                    conversation.copy(
                        messageNodes = conversation.messageNodes.map { node ->
                            if (node.id == newNode.id) {
                                newNode
                            } else {
                                node
                            }
                        }
                    ))
                vm.saveConversationAsync()
            },
            onClickSuggestion = { suggestion ->
                inputState.editingMessage = null
                inputState.setMessageText(suggestion)
            },
            onTranslate = { message, locale ->
                vm.translateMessage(message, locale)
            },
            onClearTranslation = { message ->
                vm.clearTranslationField(message.id)
            },
            onJumpToMessage = { index ->
                previewMode = false
                scope.launch {
                    chatListState.scrollToItem(index)
                }
            },
            onToolApproval = { toolCallId, approved, reason ->
                vm.handleToolApproval(toolCallId, approved, reason)
            },
            onToolAnswer = { toolCallId, answer ->
                vm.handleToolAnswer(toolCallId, answer)
            },
            onToggleFavorite = { node ->
                vm.toggleMessageFavorite(node)
            },
            onConversationSystemPromptChange = { newPrompt ->
                vm.updateConversation(conversation.copy(customSystemPrompt = newPrompt))
                vm.saveConversationAsync()
            },
        )
    }
    val defaultMainScaffold: @Composable () -> Unit = {
        AssistantBackground(setting = setting, modifier = Modifier.hazeSource(hazeState), assistant = assistant)
        Scaffold(
            topBar = { renderTopBar(false, null) },
            bottomBar = { renderChatInput(false, Modifier) },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            renderChatList(innerPadding, Modifier)
        }
    }
    val renderEmbeddedPage: @Composable (Modifier, @Composable () -> Unit) -> Unit = { mod, page ->
        androidx.compose.runtime.CompositionLocalProvider(
            me.rerere.rikkahub.ui.components.nav.LocalUIEmbeddedPage provides true,
        ) {
            Box(modifier = mod) { page() }
        }
    }
    val chatContent: @Composable () -> Unit = {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalChatHazeState provides hazeState,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize()
            ) {
                if (customLayoutActive) {
                    val customNewChatTitle = stringResource(R.string.chat_page_new_chat)
                    val customDefaultAssistant = stringResource(R.string.assistant_page_default_assistant)
                    val layoutProvider = currentChatModel?.findProvider(providers = setting.providers, checkOverwrite = false)
                    me.rerere.rikkahub.ui.custom.UISlot(
                        name = "chat.layout",
                        data = mapOf(
                            "title" to conversation.title.ifBlank { customNewChatTitle },
                            "assistant" to assistant.name.ifBlank { customDefaultAssistant },
                            "assistantId" to assistant.id.toString(),
                            "model" to currentChatModel?.displayName.orEmpty(),
                            "provider" to layoutProvider?.name.orEmpty(),
                            "bigScreen" to bigScreen,
                            "drawerOpen" to customDrawerOpen,
                            "previewMode" to previewMode,
                            "loading" to (loadingJob != null),
                            "hasMessages" to conversation.messageNodes.isNotEmpty(),
                            "messageCount" to conversation.messageNodes.size,
                            "empty" to inputState.isEmpty(),
                        ),
                        parts = mapOf(
                            "background" to { info ->
                                AssistantBackground(
                                    setting = setting,
                                    modifier = info.modifier.fillMaxSize().hazeSource(hazeState),
                                    assistant = assistant,
                                )
                            },
                            "topbar" to { info ->
                                Box(info.modifier) {
                                    renderTopBar(true) { onSetCustomDrawerOpen(!customDrawerOpen) }
                                }
                            },
                            "messages" to { info ->
                                val n = info.node
                                val pad = androidx.compose.foundation.layout.PaddingValues(
                                    start = n.paddingStartDp.coerceAtLeast(0f).dp,
                                    top = n.paddingTopDp.coerceAtLeast(0f).dp,
                                    end = n.paddingEndDp.coerceAtLeast(0f).dp,
                                    bottom = n.paddingBottomDp.coerceAtLeast(0f).dp,
                                )
                                renderChatList(pad, info.modifierWithoutPadding)
                            },
                            "input" to { info ->
                                renderChatInput(true, info.modifier)
                            },
                            "drawer" to { info ->
                                val n = info.node
                                val hasBg = n.backgroundColorHex.isNotBlank() || n.gradientEndColorHex.isNotBlank() || n.enableHazeBlur
                                ChatDrawerContent(
                                    navController = navController,
                                    current = conversation,
                                    vm = vm,
                                    settings = setting,
                                    asSheet = false,
                                    modifier = info.modifier,
                                    hasExplicitBg = hasBg,
                                    onDismissDrawer = { onSetCustomDrawerOpen(false) },
                                )
                            },
                            "page:Assistant" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.assistant.AssistantPage() } },
                            "page:History" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.history.HistoryPage() } },
                            "page:Favorite" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.favorite.FavoritePage() } },
                            "page:Stats" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.stats.StatsPage() } },
                            "page:Setting" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.setting.SettingPage() } },
                            "page:Workspaces" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.extensions.workspace.WorkspacePage() } },
                            "page:Plugins" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.extensions.plugin.PluginsPage() } },
                            "page:Skills" to { info -> renderEmbeddedPage(info.modifier) { me.rerere.rikkahub.ui.pages.extensions.skills.SkillsPage() } },
                        ),
                        actions = mapOf(
                            "open_drawer" to { onSetCustomDrawerOpen(true) },
                            "close_drawer" to { onSetCustomDrawerOpen(false) },
                            "toggle_drawer" to { onSetCustomDrawerOpen(!customDrawerOpen) },
                            "new_chat" to {
                                onSetCustomDrawerOpen(false)
                                navigateToChatPage(navController)
                            },
                            "toggle_preview" to { previewMode = !previewMode },
                            "chat_options" to { previewMode = !previewMode },
                            "open_files" to { showFilesSheet = true },
                            "more" to { showFilesSheet = true },
                            "stop" to { vm.stopGeneration() },
                            "scroll_bottom" to {
                                scope.launch { chatListState.scrollToItem(conversation.messageNodes.size + 5) }
                            },
                            "scroll_top" to {
                                scope.launch { chatListState.scrollToItem(0) }
                            },
                        ),
                        modifier = Modifier.fillMaxSize(),
                        whenReplaced = {
                            if (showFilesSheet) {
                                ChatFilesPickerSheet(
                                    inputState = inputState,
                                    setting = setting,
                                    conversation = conversation,
                                    assistant = assistant,
                                    chatModel = currentChatModel,
                                    vm = vm,
                                    attachmentPickerActions = attachmentPickerActions,
                                    onStartVoiceMode = onStartVoiceMode,
                                    onDismiss = { showFilesSheet = false },
                                )
                            }
                        },
                    ) {
                        if (bigScreen) {
                            PermanentNavigationDrawer(
                                drawerContent = {
                                    ChatDrawerContent(
                                        navController = navController,
                                        current = conversation,
                                        vm = vm,
                                        settings = setting,
                                    )
                                }
                            ) {
                                defaultMainScaffold()
                            }
                        } else {
                            ModalNavigationDrawer(
                                drawerState = drawerState,
                                drawerContent = {
                                    ChatDrawerContent(
                                        navController = navController,
                                        current = conversation,
                                        vm = vm,
                                        settings = setting,
                                    )
                                }
                            ) {
                                defaultMainScaffold()
                            }
                        }
                        if (showFilesSheet) {
                            ChatFilesPickerSheet(
                                inputState = inputState,
                                setting = setting,
                                conversation = conversation,
                                assistant = assistant,
                                chatModel = currentChatModel,
                                vm = vm,
                                attachmentPickerActions = attachmentPickerActions,
                                onStartVoiceMode = onStartVoiceMode,
                                onDismiss = { showFilesSheet = false },
                            )
                        }
                    }
                } else {
                    defaultMainScaffold()
                    if (showFilesSheet) {
                        ChatFilesPickerSheet(
                            inputState = inputState,
                            setting = setting,
                            conversation = conversation,
                            assistant = assistant,
                            chatModel = currentChatModel,
                            vm = vm,
                            attachmentPickerActions = attachmentPickerActions,
                            onStartVoiceMode = onStartVoiceMode,
                            onDismiss = { showFilesSheet = false },
                        )
                    }
                }
            }
        }
    }
    // 当前会话助手绑定的 UI 预设与全局预设不同时，叠加该预设的完整全局外观（配色、字体、形状、动效）
    val chatOverlayOverride = me.rerere.rikkahub.ui.custom.LocalUIChatOverlayOverride.current
    val hasIndependentPreset = activeUIPreset != rootUIPreset
    val conversationIdStr = conversation.id.toString()
    androidx.compose.runtime.DisposableEffect(chatOverlayOverride, hasIndependentPreset, conversationIdStr) {
        if (hasIndependentPreset && chatOverlayOverride != null) {
            chatOverlayOverride.retain(conversationIdStr)
            onDispose { chatOverlayOverride.release(conversationIdStr) }
        } else {
            onDispose {}
        }
    }
    if (hasIndependentPreset) {
        me.rerere.rikkahub.ui.theme.UIPresetThemeOverlay(
            preset = activeUIPreset,
            displaySetting = setting.displaySetting,
            updateSystemBars = true,
        ) {
            if (activeUIPreset?.hasSlot("overlay") == true) {
                Box(modifier = Modifier.fillMaxSize()) {
                    chatContent()
                    me.rerere.rikkahub.ui.custom.UIGlobalOverlay("Chat")
                }
            } else {
                chatContent()
            }
        }
    } else {
        chatContent()
    }
}

@Composable
private fun ChatFilesPickerSheet(
    inputState: ChatInputState,
    setting: Settings,
    conversation: Conversation,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onStartVoiceMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var showCompressDialog by remember { mutableStateOf(false) }

    fun dismissAll() {
        showCompressDialog = false
        onDismiss()
    }

    val filesSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    me.rerere.rikkahub.ui.components.ai.FilesPickerSheet(
        sheetState = filesSheetState,
        conversation = conversation,
        state = inputState,
        assistant = assistant,
        chatModel = chatModel,
        mcpManager = vm.mcpManager,
        onCompressContext = { additionalPrompt, keepRecentMessages ->
            vm.handleCompressContext(additionalPrompt, keepRecentMessages)
        },
        onUpdateAssistant = vm::updateAssistant,
        onUpdateConversation = {
            vm.updateConversation(it)
            vm.saveConversationAsync()
        },
        showCompressDialog = showCompressDialog,
        onShowCompressDialogChange = { showCompressDialog = it },
        onDismiss = { dismissAll() },
        onTakePic = attachmentPickerActions.onTakePicture,
        onPickImage = attachmentPickerActions.onPickImage,
        onPickVideo = attachmentPickerActions.onPickVideo,
        onPickAudio = attachmentPickerActions.onPickAudio,
        onPickFile = attachmentPickerActions.onPickFile,
        onSketch = attachmentPickerActions.onSketch,
        onStartVoiceMode = if (
            setting.getSelectedASRProvider()?.supportsServerVadVoiceMode == true &&
            voiceState.phase == VoicePhase.Off
        ) {
            {
                dismissAll()
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
                onStartVoiceMode()
            }
        } else null,
    )
}

@Composable
private fun TopBar(
    settings: Settings,
    assistant: Assistant,
    chatModel: Model?,
    conversation: Conversation,
    workspaceRepository: WorkspaceRepository,
    vm: ChatVM,
    navController: Navigator,
    drawerState: DrawerState,
    bigScreen: Boolean,
    previewMode: Boolean,
    onClickMenu: () -> Unit,
    onNewChat: () -> Unit,
    onUpdateTitle: (String) -> Unit,
    inCustomLayout: Boolean = false,
    onOpenDrawer: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val titleState = useEditState<String> {
        onUpdateTitle(it)
    }
    val triggerOpenDrawer: () -> Unit = onOpenDrawer ?: { scope.launch { drawerState.open() } }

    // 界面自定义：主题可用 ui.slot("chat.topbar", ...) 接管顶栏；没写时绘制下面的原版 TopAppBar
    val topBarSlotActive = me.rerere.rikkahub.ui.custom.LocalActiveUIPreset.current?.hasSlot("chat.topbar") == true
    val customEditTitleWarning = stringResource(R.string.chat_page_edit_title_warning)
    val customNewChatTitle = stringResource(R.string.chat_page_new_chat)
    val customDefaultAssistant = stringResource(R.string.assistant_page_default_assistant)
    val provider = if (topBarSlotActive) chatModel?.findProvider(providers = settings.providers, checkOverwrite = false) else null
    val editTitle = {
        if (conversation.messageNodes.isNotEmpty()) titleState.open(conversation.title)
        else toaster.show(customEditTitleWarning, type = ToastType.Warning)
    }
    me.rerere.rikkahub.ui.custom.UISlot(
        name = "chat.topbar",
        data = if (topBarSlotActive) mapOf(
            "title" to conversation.title.ifBlank { customNewChatTitle },
            "assistant" to assistant.name.ifBlank { customDefaultAssistant },
            "model" to chatModel?.displayName.orEmpty(),
            "provider" to provider?.name.orEmpty(),
            "bigScreen" to bigScreen,
            "hasMessages" to conversation.messageNodes.isNotEmpty(),
            "previewMode" to previewMode,
        ) else emptyMap(),
        parts = if (topBarSlotActive) mapOf(
            "drawer_button" to { info ->
                if (inCustomLayout || !bigScreen) {
                    IconButton(onClick = triggerOpenDrawer, modifier = info.modifier) {
                        Icon(HugeIcons.Menu03, "Messages")
                    }
                }
            },
            "title" to { info ->
                Text(
                    text = conversation.title.ifBlank { customNewChatTitle },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = info.textStyle,
                    modifier = info.modifier.clickable { editTitle() },
                )
            },
            "subtitle" to { info ->
                if (chatModel != null && provider != null) {
                    Text(
                        text = "${assistant.name.ifBlank { customDefaultAssistant }} / ${chatModel.displayName} (${provider.name})",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = info.textStyle,
                        modifier = info.modifier,
                    )
                }
            },
            "assistant_avatar" to { info ->
                me.rerere.rikkahub.ui.components.ui.UIAvatar(
                    name = assistant.name.ifBlank { customDefaultAssistant },
                    value = assistant.avatar,
                    modifier = info.modifier.size(info.node.avatarSizeDp.dp),
                )
            },
            "follower_capsules" to { info ->
                Row(info.modifier, verticalAlignment = Alignment.CenterVertically) {
                    TopBarFollowerActions(
                        conversation = conversation,
                        assistant = assistant,
                        settings = settings,
                        workspaceRepository = workspaceRepository,
                        vm = vm,
                        navController = navController,
                    )
                }
            },
            "plugin_buttons" to { info ->
                Row(info.modifier, verticalAlignment = Alignment.CenterVertically) {
                    me.rerere.rikkahub.ui.pages.extensions.plugin.PluginChatTopBarMounts(
                        conversationId = conversation.id.toString(),
                        assistantId = assistant.id.toString(),
                    )
                }
            },
            "options_button" to { info ->
                IconButton(onClick = { onClickMenu() }, modifier = info.modifier) {
                    Icon(if (previewMode) HugeIcons.Cancel01 else HugeIcons.LeftToRightListBullet, "Chat Options")
                }
            },
            "new_chat_button" to { info ->
                IconButton(onClick = { onNewChat() }, modifier = info.modifier) {
                    Icon(HugeIcons.MessageAdd01, "New Message")
                }
            },
        ) else emptyMap(),
        actions = mapOf(
            "open_drawer" to triggerOpenDrawer,
            "edit_title" to editTitle,
            "chat_options" to onClickMenu,
            "new_chat" to onNewChat,
        ),
        // 默认在顶部时自动延伸铺满状态栏；在 chat.layout 内自由摆放（如挪到底部）时由节点的 insets 属性决定
        rootContentInsets = if (inCustomLayout) Modifier else Modifier.statusBarsPadding(),
    ) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            windowInsets = if (inCustomLayout) androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0) else TopAppBarDefaults.windowInsets,
            navigationIcon = {
                if (inCustomLayout || !bigScreen) {
                    IconButton(
                        onClick = triggerOpenDrawer
                    ) {
                        Icon(HugeIcons.Menu03, "Messages")
                    }
                }
            },
            title = {
                val editTitleWarning = stringResource(R.string.chat_page_edit_title_warning)
                Surface(
                    onClick = {
                        if (conversation.messageNodes.isNotEmpty()) {
                            titleState.open(conversation.title)
                        } else {
                            toaster.show(editTitleWarning, type = ToastType.Warning)
                        }
                    },
                    color = Color.Transparent,
                ) {
                    Column {
                        val provider = chatModel?.findProvider(providers = settings.providers, checkOverwrite = false)
                        Text(
                            text = conversation.title.ifBlank { stringResource(R.string.chat_page_new_chat) },
                            maxLines = 1,
                            style = MaterialTheme.typography.bodyMedium,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (chatModel != null && provider != null) {
                            Text(
                                text = "${assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }} / ${chatModel.displayName} (${provider.name})",
                                overflow = TextOverflow.Ellipsis,
                                maxLines = 1,
                                color = LocalContentColor.current.copy(0.65f),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 8.sp,
                                )
                            )
                        }
                    }
                }
            },
            actions = {
                TopBarFollowerActions(
                    conversation = conversation,
                    assistant = assistant,
                    settings = settings,
                    workspaceRepository = workspaceRepository,
                    vm = vm,
                    navController = navController,
                )
                me.rerere.rikkahub.ui.pages.extensions.plugin.PluginChatTopBarMounts(
                    conversationId = conversation.id.toString(),
                    assistantId = assistant.id.toString(),
                )

                IconButton(
                    onClick = {
                        onClickMenu()
                    }
                ) {
                    Icon(if (previewMode) HugeIcons.Cancel01 else HugeIcons.LeftToRightListBullet, "Chat Options")
                }

                IconButton(
                    onClick = {
                        onNewChat()
                    }
                ) {
                    Icon(HugeIcons.MessageAdd01, "New Message")
                }
            },
        )
    }
    titleState.EditStateContent { title, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                titleState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_title))
            },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        titleState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        titleState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }
}

private data class SubAgentItemStatus(
    val childId: Uuid,
    val logicalId: String?,
    val title: String,
    val assistantName: String,
    val modelName: String?,
    val isRunning: Boolean,
    val pendingUserApprovalCount: Int,
    // 1 = 子代理，2 = 嵌套子代理（仅在开启嵌套后出现）
    val level: Int = 1,
    // 统一三值判据（含后代 rollup），与主代理侧 conversation_read 总览共用
    val state: SubAgentState = SubAgentState.Active,
    // 该条目自己派发的嵌套子代理（level 1 才有）；空表示没有嵌套
    val nestedIds: List<Uuid> = emptyList(),
)

/**
 * 聊天页顶栏右侧（`TopAppBar.actions`）的紧凑收起态入口与点击展开面板：
 * - 彻底移除顶栏下方的悬浮横条，避免长标题撑满屏幕或遮挡聊天区顶部渐隐文字；
 * - 当处于子代理对话页时，展示紧凑的 `⬅ 主对话` 胶囊按钮；
 * - 当绑定的工作区有活跃 PTY 终端时，展示极简 `[🟢 🖥 N]` 胶囊，点击展开终端列表面板或实时窥屏小窗；
 * - 当当前对话拥有子代理时，展示极简 `[🟢 🤖 N]` / `[⏳ 🤖 N]` / `[⚠️ 🤖 N]` 胶囊，
 *   点击展开圆角卡片列表面板（完整展示长标题、模型信息与快捷停止/全屏/删除操作），点击任意子代理条目再进入实时窥屏小窗（`SubAgentPeekSheet`）。
 */
@Composable
private fun TopBarFollowerActions(
    conversation: Conversation,
    assistant: Assistant,
    settings: Settings,
    workspaceRepository: WorkspaceRepository,
    vm: ChatVM,
    navController: Navigator,
) {
    val parentId = conversation.config?.parentConversationId
    val lastMainToolCount = conversation.messageNodes.lastOrNull()?.currentMessage?.finishedToolCountCached() ?: 0
    val childIds = remember(
        conversation.id,
        conversation.config,
        conversation.messageNodes.size,
        lastMainToolCount,
    ) {
        conversation.allChildConversationIds.toList()
    }
    LaunchedEffect(conversation.id, parentId) {
        if (parentId == null) {
            vm.reconcileSubAgents()
        }
    }
    val conversationJobs by vm.conversationJobs.collectAsStateWithLifecycle(initialValue = emptyMap())
    var showSubAgentPanel by remember(conversation.id) { mutableStateOf(false) }
    var showTerminalPanel by remember(conversation.id) { mutableStateOf(false) }
    var peekingChildId by remember(conversation.id) { mutableStateOf<Uuid?>(null) }
    var peekingTerminalTabId by remember(conversation.id) { mutableStateOf<Long?>(null) }

    val terminalSessionManager: WorkspaceTerminalSessionManager = koinInject()
    val workspacesFlow = remember(workspaceRepository) { workspaceRepository.listFlow() }
    val workspaces by workspacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val boundWorkspace = remember(workspaces, assistant.workspaceId) {
        workspaces.find { it.id == assistant.workspaceId?.toString() }
    }
    val allTerminalStates by terminalSessionManager.allWorkspaceStates.collectAsStateWithLifecycle()
    val activeWorkspaceTabs = remember(boundWorkspace?.root, allTerminalStates) {
        boundWorkspace?.root?.let { root ->
            allTerminalStates[root]?.tabs?.filterNot { it.finished }.orEmpty()
        }.orEmpty()
    }

    val mcpServerNameToId = remember(settings.mcpServers) {
        settings.mcpServers.associate { it.commonOptions.name to it.id }
    }

    // 仅对正在运行中的子代理建立实时流订阅，避免 50+ 个空闲 [Fork] 副本全量常驻堆内存并在切回前台时集体重新订阅
    val runningChildIds = remember(childIds, conversationJobs) {
        childIds.filter { it in conversationJobs }
    }
    val liveRunningConvs = buildMap<Uuid, Conversation>(runningChildIds.size) {
        runningChildIds.forEach { childId ->
            androidx.compose.runtime.key(childId) {
                val childFlow = remember(childId) { vm.getSubConversationFlow(childId) }
                val childConv by childFlow.collectAsStateWithLifecycle()
                put(childId, childConv)
            }
        }
    }
    var subAgentSummaries by remember(conversation.id) {
        mutableStateOf<Map<Uuid, Conversation>>(emptyMap())
    }
    LaunchedEffect(childIds, runningChildIds, showSubAgentPanel, peekingChildId) {
        if (childIds.isEmpty()) {
            if (subAgentSummaries.isNotEmpty()) subAgentSummaries = emptyMap()
        } else {
            subAgentSummaries = vm.getSubConversationSummaries(childIds)
        }
    }

    // 嵌套子代理（子代理自己派发的子代理）：仅在主代理授权了「再派发」且真的派发过之后才非空
    val nestedSubIds = remember(childIds, liveRunningConvs, subAgentSummaries) {
        buildSet {
            childIds.forEach { childId ->
                val childConv = liveRunningConvs[childId] ?: subAgentSummaries[childId] ?: return@forEach
                childConv.allChildConversationIds
                    .minus(childConv.config?.deletedChildConversationIds.orEmpty())
                    .forEach { add(it) }
            }
        }.toList()
    }
    val runningNestedSubIds = remember(nestedSubIds, conversationJobs) {
        nestedSubIds.filter { it in conversationJobs }
    }
    val liveRunningNestedConvs = buildMap<Uuid, Conversation>(runningNestedSubIds.size) {
        runningNestedSubIds.forEach { nestedSubId ->
            androidx.compose.runtime.key(nestedSubId) {
                val nestedSubFlow = remember(nestedSubId) { vm.getSubConversationFlow(nestedSubId) }
                val nestedSubConv by nestedSubFlow.collectAsStateWithLifecycle()
                put(nestedSubId, nestedSubConv)
            }
        }
    }
    var nestedSubSummaries by remember(conversation.id) {
        mutableStateOf<Map<Uuid, Conversation>>(emptyMap())
    }
    LaunchedEffect(nestedSubIds, runningNestedSubIds, showSubAgentPanel, peekingChildId) {
        nestedSubSummaries = if (nestedSubIds.isEmpty()) {
            emptyMap()
        } else {
            vm.getSubConversationSummaries(nestedSubIds)
        }
    }

    fun buildSubAgentItem(
        id: Uuid,
        conv: Conversation?,
        parentConv: Conversation,
        parentLabel: String?,
        level: Int,
        state: SubAgentState,
        nestedIds: List<Uuid> = emptyList(),
    ): SubAgentItemStatus {
        val itemAssistant = if (conv != null) settings.getAssistantOf(conv) else assistant
        val itemModel = conv?.let { settings.getChatModelOf(it) }
        val pendingUserApprovalCount = if (conv != null && conv.messageNodes.isNotEmpty()) {
            var count = 0
            for (node in conv.messageNodes) {
                val msg = node.messages.getOrNull(node.selectIndex) ?: continue
                for (tool in msg.pendingToolsCached()) {
                    if (itemAssistant.requiresSubAgentUserApproval(tool.toolName, mcpServerNameToId) ||
                        !itemAssistant.requiresSubAgentAgentApproval(tool, mcpServerNameToId)
                    ) {
                        count++
                    }
                }
            }
            count
        } else {
            0
        }
        val rawTitle = conv?.title?.trim().orEmpty()
        val baseTitle = when {
            rawTitle.isBlank() || rawTitle.startsWith("Sub-", ignoreCase = true) ->
                "子代理-${id.toString().take(4)}"
            else -> rawTitle
        }
        // 层级编号：子代理 sub_1、嵌套子代理 sub_1.1，避免不同父会话下的 sub_1 撞名
        val logicalId = hierarchicalSubAgentLabel(parentLabel, parentConv.resolveLogicalSubAgentId(id))
            .takeIf { it.startsWith("sub_") }
        return SubAgentItemStatus(
            childId = id,
            logicalId = logicalId,
            title = baseTitle,
            assistantName = itemAssistant.name.ifBlank { "默认助手" },
            modelName = itemModel?.displayName,
            isRunning = id in conversationJobs,
            pendingUserApprovalCount = pendingUserApprovalCount,
            level = level,
            state = state,
            nestedIds = nestedIds,
        )
    }

    // 统一三值判据（含后代 rollup）：与主代理侧 conversation_read 总览走同一个 ChatService 实现。
    // 判据是 suspend 的（可能需要读库），所以单独用 LaunchedEffect 算，不塞进下面的 remember。
    var subAgentStates by remember(conversation.id) { mutableStateOf<Map<Uuid, SubAgentState>>(emptyMap()) }
    LaunchedEffect(
        childIds,
        nestedSubIds,
        liveRunningConvs,
        subAgentSummaries,
        liveRunningNestedConvs,
        nestedSubSummaries,
        conversationJobs,
    ) {
        val states = mutableMapOf<Uuid, SubAgentState>()
        childIds.forEach { childId ->
            states[childId] = vm.getSubAgentTreeState(
                childId,
                liveRunningConvs[childId] ?: subAgentSummaries[childId],
                nestedSubSummaries,
            )
        }
        // 嵌套最多到父子孙三层，嵌套子代理自己不会再有后代
        nestedSubIds.forEach { nestedSubId ->
            states[nestedSubId] = vm.getSubAgentTreeState(
                nestedSubId,
                liveRunningNestedConvs[nestedSubId] ?: nestedSubSummaries[nestedSubId],
            )
        }
        subAgentStates = states
    }

    // 嵌套子代理按「它的直接父」分组：展开后要紧跟父卡片，而不是像以前那样全堆在列表末尾
    val nestedIdsByParent = remember(nestedSubIds, liveRunningNestedConvs, nestedSubSummaries) {
        buildMap<Uuid, MutableList<Uuid>> {
            nestedSubIds.forEach { nestedSubId ->
                val parentId = (liveRunningNestedConvs[nestedSubId] ?: nestedSubSummaries[nestedSubId])
                    ?.config?.parentConversationId ?: return@forEach
                getOrPut(parentId) { mutableListOf() }.add(nestedSubId)
            }
        }
    }

    val rootSubAgentItems = remember(
        childIds,
        liveRunningConvs,
        subAgentSummaries,
        nestedIdsByParent,
        subAgentStates,
        conversationJobs,
        settings,
        mcpServerNameToId,
        conversation.config,
        assistant,
    ) {
        childIds.map { childId ->
            buildSubAgentItem(
                id = childId,
                conv = liveRunningConvs[childId] ?: subAgentSummaries[childId],
                parentConv = conversation,
                parentLabel = null,
                level = 1,
                state = subAgentStates[childId] ?: SubAgentState.Active,
                nestedIds = nestedIdsByParent[childId].orEmpty(),
            )
        }
    }

    val nestedSubAgentItems = remember(
        nestedIdsByParent,
        liveRunningConvs,
        subAgentSummaries,
        liveRunningNestedConvs,
        nestedSubSummaries,
        subAgentStates,
        conversationJobs,
        settings,
        mcpServerNameToId,
        conversation.config,
        assistant,
    ) {
        nestedIdsByParent.mapValues { (parentId, ids) ->
            val parentConv = liveRunningConvs[parentId] ?: subAgentSummaries[parentId]
                ?: return@mapValues emptyList()
            ids.mapNotNull { nestedSubId ->
                val nestedSubConv = liveRunningNestedConvs[nestedSubId] ?: nestedSubSummaries[nestedSubId]
                buildSubAgentItem(
                    id = nestedSubId,
                    conv = nestedSubConv,
                    parentConv = parentConv,
                    parentLabel = conversation.resolveLogicalSubAgentId(parentId).takeIf { it.startsWith("sub_") },
                    level = 2,
                    state = subAgentStates[nestedSubId] ?: SubAgentState.Active,
                )
            }
        }
    }

    // 需要你 / 还没干完的（活跃 + 失败）与已经正常结束的分开摆；后者默认折起来
    val activeSubAgentItems = rootSubAgentItems.filter { it.state != SubAgentState.Done }
    val inactiveSubAgentItems = rootSubAgentItems.filter { it.state == SubAgentState.Done }

    LaunchedEffect(childIds.size) {
        if (childIds.isEmpty()) {
            showSubAgentPanel = false
        }
    }
    LaunchedEffect(activeWorkspaceTabs.size) {
        if (activeWorkspaceTabs.isEmpty()) {
            showTerminalPanel = false
        }
    }

    if (parentId == null && childIds.isEmpty() && activeWorkspaceTabs.isEmpty()) return

    Row(
        modifier = Modifier.padding(end = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (parentId != null) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { navigateToChatPage(navController, chatId = parentId) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "⬅ 主对话",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                    )
                }
            }
        }

        if (boundWorkspace != null && activeWorkspaceTabs.isNotEmpty()) {
            Box {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { showTerminalPanel = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.extendColors.green6)
                        )
                        Text(
                            text = "🖥 ${activeWorkspaceTabs.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 1,
                        )
                    }
                }

                DropdownMenu(
                    expanded = showTerminalPanel,
                    onDismissRequest = { showTerminalPanel = false },
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 330.dp)
                        .heightIn(max = 420.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "🖥 工作区终端 (${activeWorkspaceTabs.size})",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        terminalSessionManager.createTab(
                                            boundWorkspace.root,
                                            boundWorkspace.shellCompatibilityMode,
                                        )
                                    },
                            ) {
                                Text(
                                    text = "+ 新建",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        showTerminalPanel = false
                                        navController.navigate(Screen.WorkspaceTerminal(boundWorkspace.id))
                                    },
                            ) {
                                Text(
                                    text = "全屏 ↗",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
                    activeWorkspaceTabs.forEach { tab ->
                        val tabTitle = (tab.customTitle ?: tab.title)?.takeIf { it.isNotBlank() } ?: "终端 #${tab.number}"
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    showTerminalPanel = false
                                    peekingTerminalTabId = tab.id
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.extendColors.green6)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "#${tab.id} $tabTitle",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "点击实时窥屏与发送指令",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            terminalSessionManager.closeTab(boundWorkspace.root, tab.id)
                                        },
                                ) {
                                    Text(
                                        text = "关闭",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (rootSubAgentItems.isNotEmpty()) {
            val runningCount = activeSubAgentItems.count { it.isRunning }
            val pendingApprovalSubAgents = activeSubAgentItems.count { it.pendingUserApprovalCount > 0 }
            val expandedNestedIds = settings.subAgentPanelExpandedNestedIds
            val showInactive = settings.subAgentPanelShowInactive
            val toggleNested: (Uuid) -> Unit = { childId ->
                vm.updateSettings { s ->
                    s.copy(
                        subAgentPanelExpandedNestedIds = if (childId in s.subAgentPanelExpandedNestedIds) {
                            s.subAgentPanelExpandedNestedIds - childId
                        } else {
                            s.subAgentPanelExpandedNestedIds + childId
                        }
                    )
                }
            }
            val peek: (Uuid) -> Unit = { childId ->
                showSubAgentPanel = false
                peekingChildId = childId
            }
            val openFullPage: (Uuid) -> Unit = { childId ->
                showSubAgentPanel = false
                navigateToChatPage(navController, chatId = childId)
            }
            Box {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = when {
                        // 待你审批是「轮到你了」不是「出错了」：用琥珀色，不用 errorContainer
                        pendingApprovalSubAgents > 0 -> MaterialTheme.extendColors.orange6.copy(alpha = 0.22f)
                        runningCount > 0 -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { showSubAgentPanel = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        when {
                            pendingApprovalSubAgents > 0 -> {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.extendColors.orange6)
                                )
                            }
                            runningCount > 0 -> {
                                DotLoading(
                                    size = 8.dp,
                                    color = MaterialTheme.extendColors.green6,
                                    animationDuration = 1000,
                                )
                            }
                            else -> {
                                // 空心环 = 这个位置没人在跑。用形状而不是灰色实心点，避免「灯灭了」的观感
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .border(
                                            width = 1.5.dp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                            shape = CircleShape,
                                        )
                                )
                            }
                        }
                        // 只数「还需要你 / 还没干完」的；已正常结束的折在面板底部，不占胶囊
                        Text(
                            text = if (pendingApprovalSubAgents > 0) {
                                "⚠️ ${activeSubAgentItems.size}"
                            } else {
                                "🤖 ${activeSubAgentItems.size}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                pendingApprovalSubAgents > 0 -> MaterialTheme.colorScheme.onSurface
                                runningCount > 0 -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                        )
                    }
                }

                DropdownMenu(
                    expanded = showSubAgentPanel,
                    onDismissRequest = { showSubAgentPanel = false },
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .widthIn(min = 290.dp, max = 336.dp)
                        .heightIn(max = 440.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "🤖 子代理 (${activeSubAgentItems.size})",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        val summaryText = when {
                            pendingApprovalSubAgents > 0 -> "⚠️ $pendingApprovalSubAgents 个待审批"
                            runningCount > 0 -> "$runningCount 个运行中"
                            activeSubAgentItems.isEmpty() -> "全部已结束"
                            else -> "点击卡片窥屏"
                        }
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                pendingApprovalSubAgents > 0 -> MaterialTheme.colorScheme.error
                                runningCount > 0 -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
                    activeSubAgentItems.forEach { item ->
                        SubAgentPanelCard(
                            item = item,
                            nestedItems = nestedSubAgentItems[item.childId].orEmpty(),
                            nestedExpanded = item.childId in expandedNestedIds,
                            onToggleNested = toggleNested,
                            onPeek = peek,
                            onOpenFullPage = openFullPage,
                            onStop = { vm.stopSubAgent(it) },
                            onDelete = { vm.deleteSubAgent(it) },
                        )
                    }
                    if (inactiveSubAgentItems.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    vm.updateSettings { it.copy(subAgentPanelShowInactive = !it.subAgentPanelShowInactive) }
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (showInactive) "▾" else "▸",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "空闲 / 已结束 (${inactiveSubAgentItems.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (showInactive) {
                            inactiveSubAgentItems.forEach { item ->
                                SubAgentPanelCard(
                                    item = item,
                                    nestedItems = nestedSubAgentItems[item.childId].orEmpty(),
                                    nestedExpanded = item.childId in expandedNestedIds,
                                    onToggleNested = toggleNested,
                                    onPeek = peek,
                                    onOpenFullPage = openFullPage,
                                    onStop = { vm.stopSubAgent(it) },
                                    onDelete = { vm.deleteSubAgent(it) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    peekingChildId?.let { targetChildId ->
        SubAgentPeekSheet(
            childId = targetChildId,
            settings = settings,
            vm = vm,
            onDismiss = { peekingChildId = null },
            // 「回到列表」只在列表里还有别的东西可看时才有意义：多于一个根，或某个根带嵌套子代理
            onBackToList = if (rootSubAgentItems.size > 1 || rootSubAgentItems.any { it.nestedIds.isNotEmpty() }) {
                {
                    peekingChildId = null
                    showSubAgentPanel = true
                }
            } else null,
            onOpenFullPage = {
                peekingChildId = null
                navigateToChatPage(navController, chatId = targetChildId)
            },
        )
    }

    if (peekingTerminalTabId != null && boundWorkspace != null) {
        WorkspaceTerminalsPeekSheet(
            workspaceName = boundWorkspace.name,
            workspaceRoot = boundWorkspace.root,
            shellCompatibilityMode = boundWorkspace.shellCompatibilityMode,
            initialTabId = peekingTerminalTabId!!,
            tabs = activeWorkspaceTabs,
            terminalSessionManager = terminalSessionManager,
            onDismiss = { peekingTerminalTabId = null },
            onOpenFullTerminalPage = {
                val selectedId = peekingTerminalTabId
                if (selectedId != null) {
                    terminalSessionManager.selectTab(boundWorkspace.root, selectedId)
                }
                peekingTerminalTabId = null
                navController.navigate(Screen.WorkspaceTerminal(boundWorkspace.id))
            },
        )
    }
}

/**
 * 顶栏子代理面板里的一张卡片。
 *
 * - 折叠态只显示一行标题 + 一行元信息；有嵌套子代理时在 `sub_N` 旁边给 `▸ N` / `▾ N` 开关（默认折叠）。
 * - 展开后嵌套子代理卡片紧跟在父卡片下方，而不是像以前那样全部堆在列表末尾。
 * - 单击进窥屏半窗，长按出菜单（进入完整对话 / 删除）；卡片上只留「停止」「全屏」两个非破坏性按钮。
 * - 回调都带 [Uuid]，这样嵌套层可以复用同一组回调，不需要再往里传 lambda 闭包。
 */
@Composable
private fun SubAgentPanelCard(
    item: SubAgentItemStatus,
    nestedItems: List<SubAgentItemStatus>,
    nestedExpanded: Boolean,
    onToggleNested: (Uuid) -> Unit,
    onPeek: (Uuid) -> Unit,
    onOpenFullPage: (Uuid) -> Unit,
    onStop: (Uuid) -> Unit,
    onDelete: (Uuid) -> Unit,
) {
    val isFailed = item.state == SubAgentState.Failed
    var showMenu by remember(item.childId) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Box {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = when {
                    // 待你审批是「轮到你了」：琥珀色；失败才是 error
                    item.pendingUserApprovalCount > 0 ->
                        MaterialTheme.extendColors.orange6.copy(alpha = 0.25f)
                    isFailed ->
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                    item.isRunning ->
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    else ->
                        MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        // 单击进窥屏半窗；长按才出菜单（与抽屉树状行一致），破坏性操作不再是单击直达
                        onClick = { onPeek(item.childId) },
                        onLongClick = { showMenu = true },
                    ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (item.isRunning) {
                            DotLoading(
                                size = 8.dp,
                                color = MaterialTheme.extendColors.green6,
                                animationDuration = 1000,
                            )
                        } else if (item.pendingUserApprovalCount > 0) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.extendColors.orange6)
                            )
                        } else if (isFailed) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error)
                            )
                        } else {
                            // 空心环 = 没人在跑；用形状区分，避免「灰色实心点 = 灯灭了」的观感
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .border(
                                        width = 1.5.dp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                        shape = CircleShape,
                                    )
                            )
                        }
                        if (item.logicalId != null) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = item.logicalId,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                        // 折叠开关紧跟 sub_N：层级信息归一组，右边缘只留给操作按钮
                        if (nestedItems.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onToggleNested(item.childId) },
                            ) {
                                Text(
                                    text = "${if (nestedExpanded) "▾" else "▸"} ${nestedItems.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = if (isFailed) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val subMeta = buildString {
                            append(item.assistantName)
                            if (!item.modelName.isNullOrBlank()) {
                                append(" · ${item.modelName}")
                            }
                            if (item.pendingUserApprovalCount > 0) {
                                append(" · ⚠️待审批(${item.pendingUserApprovalCount})")
                            }
                            if (isFailed) {
                                append(" · ⚠️未完成")
                            }
                        }
                        Text(
                            text = subMeta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 6.dp),
                        )

                        // 卡片上只留非破坏性操作：停止可恢复（conversation_send 能把它叫回来），删除不可逆
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (item.isRunning) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onStop(item.childId) },
                                ) {
                                    Text(
                                        text = "停止",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onOpenFullPage(item.childId) },
                            ) {
                                Text(
                                    text = "↗ 全屏",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
            ) {
                DropdownMenuItem(
                    text = { Text("进入完整对话 ↗") },
                    onClick = {
                        showMenu = false
                        onOpenFullPage(item.childId)
                    },
                )
                DropdownMenuItem(
                    text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        showMenu = false
                        onDelete(item.childId)
                    },
                )
            }
        }

        if (nestedExpanded) {
            nestedItems.forEach { nested ->
                Box(modifier = Modifier.padding(start = 18.dp)) {
                    SubAgentPanelCard(
                        item = nested,
                        // 嵌套最多到父子孙三层，嵌套子代理自己不会再有后代
                        nestedItems = emptyList(),
                        nestedExpanded = false,
                        onToggleNested = onToggleNested,
                        onPeek = onPeek,
                        onOpenFullPage = onOpenFullPage,
                        onStop = onStop,
                        onDelete = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceTerminalsPeekSheet(
    workspaceName: String,
    workspaceRoot: String,
    shellCompatibilityMode: Boolean,
    initialTabId: Long,
    tabs: List<WorkspaceTerminalTab>,
    terminalSessionManager: WorkspaceTerminalSessionManager,
    onDismiss: () -> Unit,
    onOpenFullTerminalPage: () -> Unit,
) {
    var selectedTabId by remember(initialTabId) { mutableStateOf(initialTabId) }
    val currentTab = tabs.firstOrNull { it.id == selectedTabId } ?: tabs.firstOrNull()
    var tabInfos by remember(workspaceRoot, tabs) {
        mutableStateOf(terminalSessionManager.listActiveTabs(workspaceRoot))
    }
    var screenSnapshot by remember(workspaceRoot, currentTab?.id) {
        mutableStateOf(
            currentTab?.let { terminalSessionManager.readTabScreenSnapshot(workspaceRoot, it.id) }.orEmpty()
        )
    }
    var commandInput by remember(currentTab?.id) { mutableStateOf("") }

    LaunchedEffect(workspaceRoot, currentTab?.id, tabs.size) {
        if (tabs.isEmpty()) {
            onDismiss()
            return@LaunchedEffect
        }
        if (currentTab != null && currentTab.id != selectedTabId) {
            selectedTabId = currentTab.id
        }
        while (true) {
            tabInfos = terminalSessionManager.listActiveTabs(workspaceRoot)
            val activeId = currentTab?.id
            if (activeId != null) {
                screenSnapshot = terminalSessionManager.readTabScreenSnapshot(workspaceRoot, activeId)
            }
            kotlinx.coroutines.delay(400)
        }
    }

    me.rerere.rikkahub.ui.custom.UIModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Expanded,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        val currentInfo: WorkspaceTerminalTabInfo? = tabInfos.firstOrNull { it.id == currentTab?.id }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.8f)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "🖥 工作区「$workspaceName」活跃终端 (${tabs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (currentInfo != null) {
                        val statusText = when {
                            currentInfo.finished -> "已退出"
                            currentInfo.isAtPrompt -> "● 就绪 (PID ${currentInfo.shellPid})"
                            !currentInfo.foregroundCommand.isNullOrBlank() -> "◐ 运行中: ${currentInfo.foregroundCommand} (PGID ${currentInfo.foregroundPgid})"
                            else -> "◐ 运行中 / 等待输入 (PID ${currentInfo.shellPid})"
                        }
                        Text(
                            text = "终端 #${currentInfo.id} (${currentInfo.title ?: "shell"}) · $statusText",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (currentInfo.isAtPrompt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            terminalSessionManager.createTab(workspaceRoot, shellCompatibilityMode)
                        }
                    ) {
                        Text("+ 新建", style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton(onClick = onOpenFullTerminalPage) {
                        Text("进入全屏终端 ↗", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // 终端标签切换栏（支持直接查看多个终端、单独关闭某个终端）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { tab ->
                    val info = tabInfos.firstOrNull { it.id == tab.id }
                    val isSelected = tab.id == currentTab?.id
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { selectedTabId = tab.id },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val titleText = (tab.customTitle ?: tab.title)?.takeIf { it.isNotBlank() } ?: "终端 #${tab.number}"
                            val cmdSuffix = info?.foregroundCommand?.let { " ($it)" }.orEmpty()
                            Text(
                                text = "#${tab.id} $titleText$cmdSuffix",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Text(
                                text = "×",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        terminalSessionManager.closeTab(workspaceRoot, tab.id)
                                    }
                                    .padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            }

            // 终端实时屏幕快照预览
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF121212),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = screenSnapshot.ifBlank { "(终端屏幕暂无输出)" },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        ),
                        color = Color(0xFFE5E5E5),
                    )
                }
            }

            // 底部快捷输入与控制栏
            if (currentTab != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = commandInput,
                        onValueChange = { commandInput = it },
                        placeholder = { Text("向终端 #${currentTab.id} 发送命令 (如 ls, exit)...") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            terminalSessionManager.writeToTab(
                                root = workspaceRoot,
                                tabId = currentTab.id,
                                text = "\u0003",
                                appendEnter = false,
                            )
                        }
                    ) {
                        Text("Ctrl+C", style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton(
                        enabled = commandInput.isNotBlank(),
                        onClick = {
                            val cmd = commandInput
                            commandInput = ""
                            terminalSessionManager.writeToTab(
                                root = workspaceRoot,
                                tabId = currentTab.id,
                                text = cmd,
                                appendEnter = true,
                            )
                        }
                    ) {
                        Text("发送")
                    }
                }
            }
        }
    }
}

private const val SUB_AGENT_PEEK_TEXT_PREVIEW_CHARS = 3_000

@Composable
private fun SubAgentPeekSheet(
    childId: Uuid,
    settings: Settings,
    vm: ChatVM,
    onDismiss: () -> Unit,
    onBackToList: (() -> Unit)? = null,
    onOpenFullPage: () -> Unit,
) {
    androidx.compose.runtime.DisposableEffect(childId) {
        vm.addSubConversationReference(childId)
        onDispose {
            vm.removeSubConversationReference(childId)
        }
    }
    var isLoaded by remember(childId) { mutableStateOf(false) }
    LaunchedEffect(childId) {
        vm.ensureSubConversationLoaded(childId)
        isLoaded = true
    }

    val childFlow = remember(childId) { vm.getSubConversationFlow(childId) }
    val childConv by childFlow.collectAsStateWithLifecycle()
    val statusFlow = remember(childId) { vm.getSubConversationProcessingStatusFlow(childId) }
    val procStatus by statusFlow.collectAsStateWithLifecycle()
    val conversationJobs by vm.conversationJobs.collectAsStateWithLifecycle(initialValue = emptyMap())
    val isRunning = childId in conversationJobs
    var followUpInput by remember(childId) { mutableStateOf("") }
    val childAssistant = remember(settings, childConv.assistantId, childConv.config) {
        settings.getAssistantOf(childConv)
    }
    val childModel = remember(settings, childConv.assistantId, childConv.config) {
        settings.getChatModelOf(childConv)
    }
    val mcpServerNameToId = remember(settings.mcpServers) {
        settings.mcpServers.associate { it.commonOptions.name to it.id }
    }
    val messages = remember(childConv.messageNodes) {
        childConv.currentMessages
    }
    // 仅筛选出允许【用户审批】的待审批工具（只开主代理审批的工具不对用户弹出审批卡片）
    val userApprovablePendingTools = remember(messages, childAssistant, mcpServerNameToId) {
        buildList {
            for (msg in messages) {
                for (tool in msg.pendingToolsCached()) {
                    if (childAssistant.requiresSubAgentUserApproval(tool.toolName, mcpServerNameToId) ||
                        !childAssistant.requiresSubAgentAgentApproval(tool, mcpServerNameToId)
                    ) {
                        add(tool)
                    }
                }
            }
        }
    }
    val peekListState = rememberLazyListState()

    me.rerere.rikkahub.ui.custom.UIModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Expanded,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.8f)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 标题 / 助手 / 状态独占整行：和按钮挤在同一行时会被砍成「[Sub] 嵌套…」「助手: de…」
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = childConv.title.trim().takeIf { it.isNotEmpty() && !it.startsWith("Sub-", ignoreCase = true) }
                        ?: "子代理-${childId.toString().take(4)}",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append("助手: ${childAssistant.name.ifBlank { "默认助手" }}")
                        if (childModel != null) append(" · 模型: ${childModel.displayName}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append(if (isRunning) "🟢 运行中" else "⚪ 已就绪/空闲")
                        if (!procStatus.isNullOrBlank()) append(" · $procStatus")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 按钮单独一行：左侧操作、右侧只放「全屏」，不再挤压标题
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (onBackToList != null) {
                    TextButton(onClick = onBackToList) {
                        Text("← 列表")
                    }
                }
                if (isRunning) {
                    TextButton(onClick = { vm.stopSubAgent(childId) }) {
                        Text("停止", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(
                    onClick = {
                        onDismiss()
                        vm.deleteSubAgent(childId)
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
                Spacer(modifier = Modifier.weight(1f))
                FilledTonalButton(onClick = onOpenFullPage) {
                    Text("全屏 ↗", style = MaterialTheme.typography.labelSmall)
                }
            }

            if (messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    Text(
                        text = if (!isLoaded) "正在加载子代理消息…" else "暂无消息",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    state = peekListState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = messages,
                        key = { it.id },
                    ) { msg ->
                        SubAgentPeekMessageCard(msg = msg)
                    }
                }
            }

            if (userApprovablePendingTools.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "⚠️ 待你审批的工具调用 (${userApprovablePendingTools.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        userApprovablePendingTools.forEach { tool ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = tool.toolName,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(
                                        text = tool.input.take(300),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                        ),
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TextButton(
                                            onClick = {
                                                vm.handleSubAgentToolApproval(
                                                    targetConversationId = childId,
                                                    toolCallId = tool.toolCallId,
                                                    approved = false,
                                                    reason = "Denied by user",
                                                )
                                            }
                                        ) {
                                            Text("拒绝", color = MaterialTheme.colorScheme.error)
                                        }
                                        FilledTonalButton(
                                            onClick = {
                                                vm.handleSubAgentToolApproval(
                                                    targetConversationId = childId,
                                                    toolCallId = tool.toolCallId,
                                                    approved = true,
                                                )
                                            }
                                        ) {
                                            Text("批准执行")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = followUpInput,
                    onValueChange = { followUpInput = it },
                    placeholder = { Text("向该子代理发送补充指令...") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                FilledTonalButton(
                    enabled = followUpInput.isNotBlank(),
                    onClick = {
                        val textToSend = followUpInput
                        followUpInput = ""
                        vm.sendToSubAgent(
                            targetConversationId = childId,
                            message = textToSend,
                            interrupt = isRunning,
                        )
                    }
                ) {
                    Text(if (isRunning) "打断并发送" else "发送")
                }
            }
        }
    }
}

@Composable
private fun SubAgentPeekMessageCard(msg: UIMessage) {
    val tools = remember(msg) { msg.getTools() }
    val body = remember(msg) { msg.toText().trim() }
    var expanded by remember(msg.id) { mutableStateOf(false) }
    val isTruncated = body.length > SUB_AGENT_PEEK_TEXT_PREVIEW_CHARS
    val displayedBody = remember(body, expanded, isTruncated) {
        if (!isTruncated || expanded) {
            body
        } else {
            body.substring(0, SUB_AGENT_PEEK_TEXT_PREVIEW_CHARS) + "…"
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (msg.role == MessageRole.USER) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (msg.role == MessageRole.USER) "主代理/用户指令" else "子代理回复",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (tools.isNotEmpty()) {
                Text(
                    text = "调用工具 (${tools.size}): " + tools.joinToString(", ") {
                        "${it.toolName}${if (it.isExecuted) "✓" else "…"}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            if (displayedBody.isNotEmpty()) {
                Text(
                    text = displayedBody,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (isTruncated) {
                Text(
                    text = if (expanded) "收起长文本" else "展开全文（共 ${body.length} 字）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { expanded = !expanded }
                        .padding(vertical = 2.dp),
                )
            }
        }
    }
}

