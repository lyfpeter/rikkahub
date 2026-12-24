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
import androidx.compose.runtime.rememberUpdatedState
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
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.VoiceMode
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.voice.LiveVoiceSessionController
import me.rerere.rikkahub.data.voice.LocalVoiceCallSession
import me.rerere.rikkahub.data.voice.VoicePlaybackController
import me.rerere.rikkahub.service.ChatError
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
    // M3 live 轮活动投影（null = 无流式轮，UI 回退既有渲染）
    val turnProjection by vm.turnProjection.collectAsStateWithLifecycle()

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
                .map { it.label to (it.displayName ?: "").ifBlank { it.label } }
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

    // 语音气泡回放：整个聊天页共享一个控制器（同一时刻只播一条语音）
    val voicePlayback = remember { VoicePlaybackController(context = context, scope = scope) }
    // GPT-Live 全双工（voice-live P2+P3）：SDP 经后端代理（key 不出后端），音频 WebRTC
    // 直连；工具委托经 /ws voice_delegate 流回 lyfclaw Agent（桥在 Controller 内随通话开合）。
    // 未登录时不构造控制器：Talk 入口置灰，避免启动通话时 requireContext 抛错。
    // remember key 只含登录态（不含 token/baseUrl）：token 刷新不应重建控制器挂断通话；
    // baseUrl/token 经 rememberUpdatedState 在真正拨号时读取最新值。
    val okHttpClient: okhttp3.OkHttpClient = koinInject()
    val isLyfclawLoggedIn = setting.isLyfclawLoggedIn
    val voiceMode = setting.lyfclawVoiceMode
    val latestSetting by rememberUpdatedState(setting)
    val liveVoiceController: LiveVoiceSessionController? = remember(okHttpClient, isLyfclawLoggedIn, voiceMode) {
        if (!isLyfclawLoggedIn) {
            null
        } else {
            var controllerRef: LiveVoiceSessionController? = null
            val requireLyfclawContext: () -> Pair<String, String> = {
                me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(latestSetting.lyfclawBaseUrl) to
                    (latestSetting.lyfclawToken ?: error("Not logged in to lyfclaw"))
            }
            val wsClient = me.rerere.rikkahub.data.voice.LyfclawWsClient(
                okHttpClient = okHttpClient,
                requireContext = requireLyfclawContext,
            )
            val controller = LiveVoiceSessionController(
                scope = scope,
                sessionFactory = { onError ->
                    if (voiceMode == VoiceMode.LIVE) {
                        // GPT-Live WebRTC（需服务端配置 live provider / OpenAI key）
                        me.rerere.rikkahub.data.voice.LiveVoiceSession(
                            context = context,
                            sdpExchange = { offer -> lyfclawChatService.exchangeLiveSdp(offer) },
                            onError = onError,
                            // 桥未就绪（Active 前后毫秒差）由 Controller 缓冲，不丢委托。
                            onEvent = { raw -> controllerRef?.onLiveEvent(raw) },
                            onRemoteLevel = { level -> controllerRef?.onRemoteLevel(level) },
                        )
                    } else {
                        // 默认：本地语音栈实时通话（lyfclaw voice_call WS 流，无需 OpenAI key）
                        LocalVoiceCallSession(
                            context = context,
                            okHttpClient = okHttpClient,
                            requireContext = requireLyfclawContext,
                            conversationId = conversation.id.toString(),
                            botLabel = latestSetting.lyfclawBotLabel,
                            onError = onError,
                            onRemoteLevel = { level -> controllerRef?.onRemoteLevel(level) },
                            onServerPhase = { phase -> controllerRef?.onServerPhase(phase) },
                        )
                    }
                },
                delegateBridgeFactory = {
                    if (voiceMode == VoiceMode.LIVE) {
                        me.rerere.rikkahub.data.voice.LiveVoiceDelegateBridge(wsClient)
                    } else {
                        // 本地语音通话在服务端 voice_call 流内直接走 Agent 委托，无需 Live 委托桥
                        null
                    }
                },
                delegateContextProvider = {
                    conversation.id.toString() to latestSetting.lyfclawBotLabel
                },
            )
            controllerRef = controller
            controller
        }
    }
    DisposableEffect(liveVoiceController) {
        onDispose { liveVoiceController?.stop() }
    }
    // TTS 播报开始时暂停气泡回放（互斥，2026-12-15）：播报是串行队列且
    // 会随新轮次打断；气泡是用户主动行为优先级更高——播报让路，播完可再点继续。
    val appEventBus: me.rerere.rikkahub.data.event.AppEventBus = koinInject()
    LaunchedEffect(Unit) {
        appEventBus.events.collect { event ->
            if (event is me.rerere.rikkahub.data.event.AppEvent.VoiceAnnouncementStarting) {
                voicePlayback.pause()
            }
        }
    }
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
                    liveVoiceController = liveVoiceController,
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
                turnProjection = turnProjection,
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
                    // lyfclaw 模式：左上角显示会话标题；空标题回落 bot 名称。
                    // 群会话沿用 groupConversationTitle（未命名回退成员名）。
                    val titleText = when {
                        !settings.isLyfclawLoggedIn -> conversation.title
                        groupMembers.isNotEmpty() ->
                            groupConversationTitle(conversation, groupMembers.toMap())
                                .ifBlank { settings.lyfclawBotLabel }
                        else -> conversation.title.ifBlank { settings.lyfclawBotLabel }
                    }
                    Text(
                        text = titleText.ifBlank {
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
            // 2026-12-13 精简：只保留历史会话搜索（previewMode 时间线）。群成员/服务端
            // 分支入口此前为 lyfclaw 运维型功能，移动端入口收敛（需要时走抽屉/网页管理台）。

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
