package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiChat02
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.GitBranch
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.UserGroup
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.voice.VoicePlaybackController
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.LyfclawBot
import me.rerere.rikkahub.service.LyfclawBranch
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.FilesPicker
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.LocalVoicePlayback
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.readStringPreference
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

    // 新会话发出第一条消息前，跟随抽屉当前选中的文件夹（#2133）
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = LocalContext.current as ComponentActivity)
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    LaunchedEffect(selectedFolderId) {
        vm.updateDraftFolder(selectedFolderId)
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // Handle back press when drawer is open
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch {
            drawerState.close()
        }
    }

    // lyfclaw 模式：返回固定回主页；历史中若残留重复聊天页也一次退回。
    BackHandler(enabled = setting.isLyfclawLoggedIn) {
        if (!navController.popTo(Screen.Home)) navController.clearAndNavigate(Screen.Home)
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
    LaunchedEffect(nodeId, conversation.messageNodes.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            if (nodeId != null) {
                val index = conversation.messageNodes.indexOfFirst { it.id == nodeId }
                if (index >= 0) {
                    chatListState.scrollToItem(index)
                }
            } else {
                chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    // lyfclaw 模式：微信式布局，抽屉已由主页（Screen.Home 底栏四 tab）取代，
    // 聊天页只负责展示当前会话，返回键/返回按钮回主页。
    if (setting.isLyfclawLoggedIn) {
        ChatPageContent(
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
        return
    }

    when {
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
                        settings = setting,
                        drawerState = drawerState,
                    )
                }
            ) {
                ChatPageContent(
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
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val context = LocalContext.current
    val filesManager: FilesManager = koinInject()

    // 群会话：成员 label → displayName（用于输入框 @ 提及）
    val groupMemberLabels = conversation.config?.groupMemberBotLabels.orEmpty()
    val lyfclawChatService: LyfclawChatService = koinInject()
    val groupMembers: List<Pair<String, String>> by androidx.compose.runtime.produceState(
        initialValue = emptyList<Pair<String, String>>(),
        groupMemberLabels,
    ) {
        value = if (groupMemberLabels.isEmpty()) {
            emptyList()
        } else {
            runCatching { lyfclawChatService.fetchBots() }.getOrDefault(emptyList())
                .filter { it.label in groupMemberLabels }
                .map { it.label to it.displayName.ifBlank { it.label } }
        }
    }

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

    // 语音气泡回放：整个聊天页共享一个控制器（同一时刻只播一条语音）
    val voicePlayback = remember { VoicePlaybackController(context = context, scope = scope) }
    DisposableEffect(voicePlayback) {
        onDispose { voicePlayback.release() }
    }

    CompositionLocalProvider(LocalVoicePlayback provides voicePlayback) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize()
        ) {
        AssistantBackground(setting = setting, modifier = Modifier.hazeSource(hazeState))
        Scaffold(
            topBar = {
                TopBar(
                    settings = setting,
                    assistant = assistant,
                    chatModel = currentChatModel,
                    conversation = conversation,
                    groupMembers = groupMembers,
                    bigScreen = bigScreen,
                    drawerState = drawerState,
                    previewMode = previewMode,
                    navController = navController,
                    onNewChat = {
                        navigateToChatPage(navController)
                    },
                    onClickMenu = {
                        previewMode = !previewMode
                    },
                    onUpdateTitle = {
                        vm.updateTitle(it)
                    },
                    onUpdateGroupMembers = {
                        vm.updateGroupMembers(it)
                    },
                    onFetchLyfclawBranches = {
                        vm.listLyfclawBranches()
                    },
                    onSwitchLyfclawBranch = { branchId, onResult ->
                        vm.switchLyfclawBranch(branchId, onResult)
                    },
                )
            },
            bottomBar = {
                val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
                val failedOutbox by vm.failedOutbox.collectAsStateWithLifecycle(initialValue = emptyList())
                ChatInput(
                    state = inputState,
                    messageQueue = messageQueue,
                    onRemoveQueuedMessage = vm::removeQueuedMessage,
                    onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
                    onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
                    onResumeMessageQueue = vm::resumeMessageQueue,
                    failedOutbox = failedOutbox,
                    onRetryFailedOutbox = vm::retryFailedOutbox,
                    onDismissFailedOutbox = vm::dismissFailedOutbox,
                    loading = loadingJob != null,
                    settings = setting,
                    assistant = assistant,
                    chatModel = currentChatModel,
                    groupMembers = groupMembers,
                    hazeState = hazeState,
                    onCancelClick = {
                        vm.stopGeneration()
                    },
                    onSendClick = {
                        if (inputState.isEditing()) {
                            vm.handleMessageEdit(
                                parts = inputState.getContents(),
                                messageId = inputState.editingMessage!!,
                            )
                        } else {
                            vm.handleMessageSend(expandLyfclawMentions(inputState))
                            scope.launch {
                                delay(100.milliseconds)
                                chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
                            }
                        }
                        inputState.clearInput()
                    },
                    onLongSendClick = {
                        if (inputState.isEditing()) {
                            vm.handleMessageEdit(
                                parts = inputState.getContents(),
                                messageId = inputState.editingMessage!!,
                            )
                        } else {
                            vm.handleMessageSend(content = expandLyfclawMentions(inputState), answer = false)
                            scope.launch {
                                chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
                            }
                        }
                        inputState.clearInput()
                    },
                    onUpdateAssistant = vm::updateAssistant,
                    onMoreClick = {
                        showFilesSheet = true
                    },
                    onVoiceMessageSend = { request ->
                        // 复制必须同步完成：回调返回后录音条会删掉 cache 里的临时录音。
                        // 音频进托管目录供气泡回放；复制失败则退化为「只有转写文本」的一轮。
                        val audioPart = runCatching {
                            filesManager.createChatVoiceFile(
                                sourceFile = request.recording.file,
                                durationMs = request.recording.durationMs,
                                amplitudes = request.recording.amplitudes,
                            )
                        }.getOrNull()
                        val parts = buildList {
                            audioPart?.let { add(it) }
                            add(UIMessagePart.Text(request.transcript))
                        }
                        vm.handleMessageSend(parts)
                        scope.launch {
                            delay(100.milliseconds)
                            chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
                        }
                    },
                )
            },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            ChatList(
                innerPadding = innerPadding,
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
                onRegenerate = { msg ->
                    vm.regenerateAtMessage(msg)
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
                onDelete = {
                    if (loadingJob != null) {
                        vm.showDeleteBlockedWhileGeneratingError()
                    } else {
                        vm.deleteMessage(it)
                    }
                },
                onUpdateMessage = { newNode ->
                    vm.selectMessageNode(newNode.id, newNode.selectIndex)
                },
                onClickSuggestion = { suggestion ->
                    inputState.editingMessage = null
                    inputState.setMessageText(suggestion)
                },
                onJumpToMessage = { index ->
                    previewMode = false
                    scope.launch {
                        chatListState.requestScrollToItem(index)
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
                    vm.updateConversationSystemPrompt(newPrompt)
                },
            )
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
                onDismiss = { showFilesSheet = false },
            )
        }
    }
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
    onDismiss: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    fun dismissAll() {
        onDismiss()
    }

    val filesSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(
        sheetState = filesSheetState,
        onDismissRequest = { dismissAll() },
    ) {
        FilesPicker(
            conversation = conversation,
            state = inputState,
            assistant = assistant,
            chatModel = chatModel,
            onUpdateAssistant = vm::updateAssistant,
            onDismiss = { dismissAll() },
            onTakePic = attachmentPickerActions.onTakePicture,
            onPickImage = attachmentPickerActions.onPickImage,
            onPickVideo = attachmentPickerActions.onPickVideo,
            onPickAudio = attachmentPickerActions.onPickAudio,
            onPickFile = attachmentPickerActions.onPickFile,
            onSketch = attachmentPickerActions.onSketch,
        )
    }
}

@Composable
private fun TopBar(
    settings: Settings,
    assistant: Assistant,
    chatModel: Model?,
    conversation: Conversation,
    groupMembers: List<Pair<String, String>>,
    drawerState: DrawerState,
    bigScreen: Boolean,
    previewMode: Boolean,
    navController: Navigator,
    onClickMenu: () -> Unit,
    onNewChat: () -> Unit,
    onUpdateTitle: (String) -> Unit,
    onUpdateGroupMembers: (List<String>) -> Unit = {},
    onFetchLyfclawBranches: suspend () -> List<LyfclawBranch> = { emptyList() },
    onSwitchLyfclawBranch: (String, (Boolean) -> Unit) -> Unit = { _, _ -> },
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val titleState = useEditState<String> {
        onUpdateTitle(it)
    }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            if (settings.isLyfclawLoggedIn) {
                // 微信式布局：聊天页返回主页，不再有抽屉
                IconButton(
                    onClick = {
                        if (!navController.popTo(Screen.Home)) navController.clearAndNavigate(Screen.Home)
                    }
                ) {
                    Icon(HugeIcons.ArrowLeft01, stringResource(R.string.back))
                }
            } else if (!bigScreen) {
                IconButton(
                    onClick = {
                        scope.launch { drawerState.open() }
                    }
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
                    // lyfclaw 模式：左上角一律显示「机器名（bot）」而非自动生成的会话标题
                    // （标题派生自首条消息，会把机器名顶掉）。群会话优先显示群名，未命名回退成员名。
                    val lyfclawTitle = when {
                        !settings.isLyfclawLoggedIn -> null
                        groupMembers.isNotEmpty() ->
                            groupConversationTitle(conversation, groupMembers.toMap())
                        else -> settings.lyfclawBotLabel.ifBlank { null }
                    }
                    Text(
                        text = lyfclawTitle ?: conversation.title.ifBlank {
                            stringResource(R.string.chat_page_new_chat)
                        },
                        maxLines = 1,
                        style = MaterialTheme.typography.bodyMedium,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (chatModel != null && provider != null) {
                        // lyfclaw 模式：模型行可点（三轮对比 P1 模型热切换）
                        var showModelPicker by remember { mutableStateOf(false) }
                        val modelLine = if (settings.isLyfclawLoggedIn) {
                            "${chatModel.displayName} (${provider.name})"
                        } else {
                            "${assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }} / ${chatModel.displayName} (${provider.name})"
                        }
                        if (settings.isLyfclawLoggedIn && groupMembers.isEmpty()) {
                            Text(
                                text = "$modelLine ⌄",
                                overflow = TextOverflow.Ellipsis,
                                maxLines = 1,
                                color = LocalContentColor.current.copy(0.65f),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                                modifier = Modifier.clickable(
                                    indication = null, interactionSource = remember { MutableInteractionSource() },
                                ) { showModelPicker = true },
                            )
                            if (showModelPicker) {
                                LyfclawModelPickerSheet(
                                    current = chatModel.modelId,
                                    onDismiss = { showModelPicker = false },
                                )
                            }
                        } else {
                            Text(
                                text = modelLine,
                                overflow = TextOverflow.Ellipsis,
                                maxLines = 1,
                                color = LocalContentColor.current.copy(0.65f),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                            )
                        }
                    }
                }
            }
        },
        actions = {
            // 子 Agent 运行进度（2026-12-07 三轮对比 P2）：lyfclaw 模式入口
            var showSubagents by remember { mutableStateOf(false) }
            if (settings.isLyfclawLoggedIn) {
                IconButton(onClick = { showSubagents = true }) {
                    Icon(HugeIcons.AiChat02, "Subagent runs")
                }
            }
            if (showSubagents) {
                SubagentRunsSheet(onDismiss = { showSubagents = false })
            }

            // 群成员管理（2026-12-07 遗留 #3）：群会话顶栏入口
            var showGroupManager by remember { mutableStateOf(false) }
            if (groupMembers.isNotEmpty() || settings.isLyfclawLoggedIn) {
                IconButton(
                    onClick = { showGroupManager = true }
                ) {
                    Icon(HugeIcons.UserGroup, "Group Members")
                }
            }
            if (showGroupManager) {
                // 仅 bot 固定单聊窗口允许清空成员退回单聊；其他群解散请到抽屉群列表删除
                val context = LocalContext.current
                val fixedBotConversationId = context.readStringPreference(
                    "lyfclaw_bot_conversation:${settings.lyfclawBotLabel}"
                )
                val allowEmpty = fixedBotConversationId != null &&
                    conversation.id.toString() == fixedBotConversationId
                GroupMemberManagerSheet(
                    currentMembers = groupMembers.map { it.first },
                    allowEmpty = allowEmpty,
                    onDismiss = { showGroupManager = false },
                    onUpdate = { labels ->
                        onUpdateGroupMembers(labels)
                        showGroupManager = false
                    },
                )
            }

            // 服务端分支切换（2026-12-07 Top2）：仅 lyfclaw 直聊（群会话无服务端分支链）
            var showBranches by remember { mutableStateOf(false) }
            if (settings.isLyfclawLoggedIn && groupMembers.isEmpty()) {
                IconButton(
                    onClick = { showBranches = true }
                ) {
                    Icon(HugeIcons.GitBranch, "Server Branches")
                }
            }
            if (showBranches) {
                BranchSwitcherSheet(
                    fetchBranches = onFetchLyfclawBranches,
                    onDismiss = { showBranches = false },
                    onSwitch = onSwitchLyfclawBranch,
                )
            }

            IconButton(
                onClick = {
                    onClickMenu()
                }
            ) {
                Icon(if (previewMode) HugeIcons.Cancel01 else HugeIcons.LeftToRightListBullet, "Chat Options")
            }

            // 新增会话按钮：lyfclaw 模式下隐藏（通过侧边栏 bot 列表新建）
            if (!settings.isLyfclawLoggedIn) {
                IconButton(
                    onClick = {
                        onNewChat()
                    }
                ) {
                    Icon(HugeIcons.MessageAdd01, "New Message")
                }
            }
        },
    )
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

/**
 * 群成员管理（2026-12-07 遗留 #3）：拉全部 bot 复选成员；确认写回
 * [ConversationConfig.groupMemberBotLabels]（空 = 转回单聊）。
 *
 * [allowEmpty] 仅 bot 固定单聊窗口为 true：空选提交等于退回该 bot 单聊；
 * 其他群必须保留至少 1 人（解散走抽屉群列表删除，避免产生无法再进入的孤儿会话）。
 */
@Composable
private fun GroupMemberManagerSheet(
    currentMembers: List<String>,
    allowEmpty: Boolean,
    onDismiss: () -> Unit,
    onUpdate: (List<String>) -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    var selected by remember(currentMembers) { mutableStateOf(currentMembers.toSet()) }
    val allBots by androidx.compose.runtime.produceState(initialValue = emptyList<LyfclawBot>()) {
        value = runCatching { lyfclawChatService.fetchBots() }.getOrDefault(emptyList())
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(me.rerere.rikkahub.R.string.lyfclaw_group_manage_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(
                    if (allowEmpty) me.rerere.rikkahub.R.string.lyfclaw_group_manage_hint_fixed
                    else me.rerere.rikkahub.R.string.lyfclaw_group_manage_hint
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(allBots) { bot ->
                    val checked = bot.label in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { selected = if (checked) selected - bot.label else selected + bot.label }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(
                            bot.displayName.ifBlank { bot.label },
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(me.rerere.rikkahub.R.string.chat_page_cancel)) }
                Button(
                    onClick = { onUpdate(selected.toList()) },
                    // 首位是群主；固定单聊窗口允许空选（退回单聊），其他群至少 1 人
                    enabled = selected.isNotEmpty() || allowEmpty,
                ) { Text(stringResource(me.rerere.rikkahub.R.string.send)) }
            }
        }
    }
}

/**
 * 服务端分支列表 + 切换（2026-12-07 Top2，客户端分支 UI）。
 *
 * - 拉不到分支（无会话键 / 旧库 / 网络失败）或只有一条 → 显示空态并提示，
 *   不假装能切换；
 * - 分支名沿用服务端口径：`main` / `edit_<msg_id>_<unix秒>`（编辑重发生成）；
 * - 切换成功 → 调用方已在 ChatService 内触发全量回拉，本地窗口随即对齐新链。
 */
@Composable
private fun BranchSwitcherSheet(
    fetchBranches: suspend () -> List<LyfclawBranch>,
    onDismiss: () -> Unit,
    onSwitch: (String, (Boolean) -> Unit) -> Unit,
) {
    val toaster = LocalToaster.current
    val switchingFailText = stringResource(R.string.lyfclaw_branch_switch_failed)
    val loadedEmptyText = stringResource(R.string.lyfclaw_branch_none)
    // sheet 每次打开都是新组合：拉一次即可（会话键未落库 / 拉取失败 → 空表空态）。
    val branchesState = androidx.compose.runtime.produceState(initialValue = emptyList<LyfclawBranch>()) {
        value = runCatching { fetchBranches() }.getOrElse { emptyList() }
    }
    val branches = branchesState.value
    var switching by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.lyfclaw_branch_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(R.string.lyfclaw_branch_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (branches.isEmpty()) {
                Text(
                    loadedEmptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(branches) { branch ->
                        val busy = switching == branch.branchId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !branch.active && !busy) {
                                    switching = branch.branchId
                                    onSwitch(branch.branchId) { ok ->
                                        switching = null
                                        if (!ok) toaster.show(switchingFailText, type = ToastType.Error)
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = branch.active,
                                onClick = null,
                                enabled = !busy,
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(
                                    branch.branchId,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                if (branch.parentBranchId.isNotBlank()) {
                                    Text(
                                        "← ${branch.parentBranchId}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

/**
 * 发送前展开 lyfclaw `@` 文件提及（2026-12-07 Top4）：
 * 把「菜单选过的」`@rel` token 换成绝对路径（agent 可直接读）。
 * 非 lyfclaw / 无选中引用时原样返回（零回归）。
 */
private fun expandLyfclawMentions(
    inputState: me.rerere.rikkahub.ui.hooks.ChatInputState,
): List<UIMessagePart> {
    val parts = inputState.getContents()
    val refs = inputState.lyfclawMentionRefs
    if (refs.isEmpty()) return parts
    return parts.map { part ->
        if (part is UIMessagePart.Text) {
            part.copy(text = me.rerere.rikkahub.service.expandMentions(part.text, refs))
        } else {
            part
        }
    }
}

/**
 * lyfclaw 模型热切换（2026-12-07 三轮对比 P1）：候选来自 `GET /api/tenant/models`
 * （已选租户时有效；未选租户 / 403 → 空候选提示）。切换调 `POST /chat/direct/model`
 * 写租户覆盖层；失败（env 钉住 409 / 候选越界 400）toast 原因。
 */
@Composable
private fun LyfclawModelPickerSheet(
    current: String,
    onDismiss: () -> Unit,
) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    val settingsStore: me.rerere.rikkahub.data.datastore.SettingsStore = koinInject()
    val botLabel = settingsStore.settingsFlow.value.lyfclawBotLabel
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val entriesState = androidx.compose.runtime.produceState(
        initialValue = null as List<me.rerere.rikkahub.service.LyfclawChatService.LyfclawModelEntry>?,
    ) {
        value = runCatching { lyfclawChatService.listModels() }.getOrNull()
    }
    val entries = entriesState.value
    var switching by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("切换模型", style = MaterialTheme.typography.titleMedium)
            when {
                entries == null -> CircularProgressIndicator(
                    modifier = Modifier
                        .padding(vertical = 16.dp)
                        .size(24.dp),
                )
                entries!!.isEmpty() -> Text(
                    "无法获取模型目录（未选择租户或服务不可用）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
                else -> LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(entries!!) { entry ->
                        val selected = entry.name == current || entry.id == current
                        val busy = switching == entry.name
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !selected && !busy) {
                                    switching = entry.name
                                    scope.launch {
                                        runCatching {
                                            lyfclawChatService.switchModel(botLabel, entry.name)
                                        }.onSuccess {
                                            toaster.show("已切换为 ${entry.name}")
                                            onDismiss()
                                        }.onFailure { e ->
                                            toaster.show(
                                                "切换失败: ${e.message?.take(120)}",
                                                type = ToastType.Error,
                                            )
                                        }
                                        switching = null
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null, enabled = !busy)
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(entry.name.ifBlank { entry.id })
                                if (entry.provider.isNotBlank()) {
                                    Text(
                                        entry.provider,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

/**
 * 子 Agent 运行进度（2026-12-07 三轮对比 P2）：最近 N 条 run（状态点 + 任务摘要 +
 * 步数/耗时 + 错误/答案预览），按创建时间倒序。数据源 `GET /api/tenant/subagents/runs`
 * 已按归属过滤；`ENABLE_SUBAGENT_PERSISTENCE` 关闭时服务端回空——空态如实提示。
 */
@Composable
private fun SubagentRunsSheet(onDismiss: () -> Unit) {
    val lyfclawChatService: LyfclawChatService = koinInject()
    val runsState = androidx.compose.runtime.produceState(
        initialValue = null as List<me.rerere.rikkahub.service.LyfclawChatService.LyfclawSubagentRun>?,
    ) {
        value = runCatching { lyfclawChatService.listSubagentRuns(limit = 30) }.getOrNull()
    }
    val runs = runsState.value

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("子 Agent 运行", style = MaterialTheme.typography.titleMedium)
            when {
                runs == null -> CircularProgressIndicator(
                    modifier = Modifier
                        .padding(vertical = 16.dp)
                        .size(24.dp),
                )
                runs!!.isEmpty() -> Text(
                    "没有子 Agent 运行记录（未启用持久化或尚未调度）",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                else -> LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(runs!!) { run ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // 状态点：running 转圈；completed 绿；failed/timeout/killed 红
                                val color = when (run.status) {
                                    "completed" -> MaterialTheme.colorScheme.primary
                                    "running" -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.error
                                }
                                androidx.compose.foundation.Canvas(
                                    modifier = Modifier.size(10.dp),
                                ) {
                                    drawCircle(color = color)
                                }
                                Text(
                                    run.task.ifBlank { run.runId.take(12) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(start = 8.dp).weight(1f),
                                    maxLines = 2,
                                )
                                Text(
                                    if (run.status == "running") "···"
                                    else "%.1fs".format(run.elapsedSeconds),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val detail = run.error.takeIf { it.isNotBlank() }
                                ?: run.answerPreview.takeIf { it.isNotBlank() } ?: ""
                            if (detail.isNotBlank()) {
                                Text(
                                    detail.take(140),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                )
                            }
                            if (run.stepsUsed > 0) {
                                Text(
                                    "depth ${run.depth} · ${run.stepsUsed} 步",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
