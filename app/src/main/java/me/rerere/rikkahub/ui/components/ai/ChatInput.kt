package me.rerere.rikkahub.ui.components.ai

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.core.content.ContextCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.Call02
import me.rerere.hugeicons.stroke.CallEnd01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CellularNetworkOffline
import me.rerere.hugeicons.stroke.Fullscreen
import me.rerere.hugeicons.stroke.Keyboard
import me.rerere.hugeicons.stroke.Voice
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getQuickMessagesOfAssistant
import me.rerere.rikkahub.data.voice.AndroidChatDictationRecognizer
import me.rerere.rikkahub.data.voice.ChatDictationController
import me.rerere.rikkahub.data.voice.ChatDictationFailure
import me.rerere.rikkahub.data.voice.ChatDictationState
import me.rerere.rikkahub.data.voice.FallbackChatDictationRecognizer
import me.rerere.rikkahub.data.voice.LiveVoiceSessionController
import me.rerere.rikkahub.data.voice.LiveVoiceStatusRow
import me.rerere.rikkahub.data.voice.ServerChatDictationRecognizer
import me.rerere.rikkahub.data.voice.VoiceAudioRecorder
import me.rerere.rikkahub.data.voice.VoiceAudioRecorderDictationRecorder
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.service.MessageQueueState
import me.rerere.rikkahub.service.QueuedMessage
import me.rerere.rikkahub.ui.components.ui.KeepScreenOn
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.PermissionRecordAudio
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import org.koin.compose.koinInject
import java.io.File
import kotlin.uuid.Uuid

@Composable
fun ChatInput(
    state: ChatInputState,
    loading: Boolean,
    settings: Settings,
    // 会话视角下的助手和模型：会话开始后以会话上固定的配置为准
    assistant: Assistant,
    chatModel: Model?,
    // 群会话成员（label → displayName）：非空时输入框上方显示 @ 提及条
    groupMembers: List<Pair<String, String>> = emptyList(),
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    onUpdateAssistant: (Assistant) -> Unit,
    onMoreClick: () -> Unit,
    onCancelClick: () -> Unit,
    onSendClick: () -> Unit,
    onLongSendClick: () -> Unit,
    messageQueue: MessageQueueState = MessageQueueState(),
    onRemoveQueuedMessage: (Uuid) -> Unit = {},
    onBeginEditQueuedMessage: (Uuid) -> QueuedMessage? = { null },
    onFinishEditQueuedMessage: (Uuid, List<UIMessagePart>?) -> Unit = { _, _ -> },
    onResumeMessageQueue: () -> Unit = {},
    // 录音条「发送」回调：把音频产出 + 转写文本作为一轮消息提交（音频供气泡回放，文本供后端）
    onVoiceMessageSend: (VoiceMessageSendRequest) -> Unit = {},
    // GPT-Live 全双工会话控制器（voice-live P2）：非空且模式为 Live 时麦克风按钮拨起实时通话
    liveVoiceController: LiveVoiceSessionController? = null,
    // 发件箱失败停牌（outbox FAILED）：输入区下方横幅，用户可重试 / 放弃
    failedOutbox: List<me.rerere.rikkahub.service.OutboxFailedItem> = emptyList(),
    onRetryFailedOutbox: (me.rerere.rikkahub.service.OutboxFailedItem) -> Unit = {},
    onDismissFailedOutbox: (Uuid) -> Unit = {},
) {
    val toaster = LocalToaster.current
    // 离线提示（2026-12-07 遗留 #5）：宽提示条（发送不禁——outbox 落库兜着）
    val networkAvailable by me.rerere.rikkahub.ui.hooks.rememberNetworkAvailable()
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow

    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current

    // 语音：本地录音 → 上传后端 → 后端 STT（客户端不做任何转写）
    val lyfclawChatService: me.rerere.rikkahub.service.LyfclawChatService = koinInject()
    val noBotError = stringResource(R.string.lyfclaw_no_available_bot)
    // 共享的「录音文件 → 后端转写文本」闭包：语音消息与回退听写共用
    val transcribeAudio: suspend (File) -> String = { file ->
        val botLabel = settings.lyfclawBotLabel.ifBlank {
            lyfclawChatService.fetchBots().firstOrNull()?.label.orEmpty()
        }
        if (botLabel.isBlank()) throw IllegalStateException(noBotError)
        val path = lyfclawChatService.uploadAudio(botLabel, file)
        lyfclawChatService.transcribe(path)
    }
    val dictationScope = rememberCoroutineScope()
    // 闭包随 settings/token 变化，但识别器只构造一次：包一层最新值，避免重建丢在飞会话
    val latestTranscribe by rememberUpdatedState(transcribeAudio)
    val latestInputState by rememberUpdatedState(state)
    val latestFallbackNotice by rememberUpdatedState {
        toaster.show(
            message = context.getString(R.string.composer_dictation_server_fallback),
            type = ToastType.Info,
        )
    }

    // 本地听写（对齐 openclaw）：partial 只展示，final 追加进输入框；
    // 端上识别不可用（无识别服务 / 语言包缺失 / 服务不可达）时自动回退后端 STT。
    val dictation = remember(dictationScope) {
        ChatDictationController(
            recognizer = FallbackChatDictationRecognizer(
                primary = AndroidChatDictationRecognizer(context),
                fallback = ServerChatDictationRecognizer(
                    recorder = VoiceAudioRecorderDictationRecorder(
                        VoiceAudioRecorder(
                            outputDir = File(context.cacheDir, "voice/dictation").apply { mkdirs() },
                            scope = dictationScope,
                        )
                    ),
                    transcribe = { file -> latestTranscribe(file) },
                    scope = dictationScope,
                ),
                onFallbackToServer = { latestFallbackNotice() },
            ),
            onFinalTranscript = { latestInputState.appendDictation(it) },
        )
    }
    val dictationState by dictation.state.collectAsState()
    DisposableEffect(dictation) {
        onDispose { dictation.destroy() }
    }
    LaunchedEffect(dictation) {
        dictation.failures.collect { failure ->
            toaster.show(message = context.getString(failure.messageRes()), type = ToastType.Error)
        }
    }
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    var pendingVoiceAction by remember { mutableStateOf<PendingVoiceAction?>(null) }

    val themeShape = MaterialTheme.shapes.largeIncreased
    val containerShape = RoundedCornerShape(
        topStart = themeShape.topStart,
        topEnd = themeShape.topEnd,
        bottomEnd = themeShape.bottomEnd,
        bottomStart = themeShape.bottomStart,
    )

    fun sendMessage() {
        if (dictationState.isActive) dictation.cancel()
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (loading && state.isEmpty()) onCancelClick() else onSendClick()
    }

    fun sendMessageWithoutAnswer() {
        if (dictationState.isActive) dictation.cancel()
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (loading && state.isEmpty()) onCancelClick() else onLongSendClick()
    }

    val voiceRecorder = rememberVoiceMessageRecorderState(transcribe = transcribeAudio)
    val asrPermission = rememberPermissionState(PermissionRecordAudio)
    PermissionManager(permissionState = asrPermission)
    // 蓝牙耳机路由需 BLUETOOTH_CONNECT（API 31+）；拨号时按需申请，未授权不影响内置听筒/扬声器。
    val btConnectLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    var voiceInputMode by remember { mutableStateOf(false) }
    // Live 全双工（voice-live P2）：Talk 常驻主按钮，不再由设置里的语音模式门控
    val liveController = liveVoiceController
    val talkActive = liveController?.phase == LiveVoiceSessionController.Phase.Connecting ||
        liveController?.phase == LiveVoiceSessionController.Phase.Active
    // 组件销毁时确保录音条释放麦克风
    DisposableEffect(voiceRecorder) {
        onDispose { voiceRecorder.dispose() }
    }
    // 进入语音消息模式即自动开录（权限已授予时）；未授予则等用户授权后点录音条
    LaunchedEffect(voiceInputMode, asrPermission.allRequiredPermissionsGranted) {
        if (voiceInputMode &&
            asrPermission.allRequiredPermissionsGranted &&
            voiceRecorder.phase == VoiceRecorderPhase.Idle
        ) {
            voiceRecorder.start()
        }
    }
    LaunchedEffect(voiceRecorder.errorMessage) {
        voiceRecorder.errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
            toaster.show(message = message, type = ToastType.Error)
        }
    }

    fun startDictationNow() {
        if (talkActive) return
        // 语音消息模式点「听写」：丢弃当前录音并退出录音条
        if (voiceInputMode) {
            voiceRecorder.delete()
            voiceInputMode = false
        }
        dictation.start()
    }

    fun startVoiceNoteNow() {
        dictation.cancel()
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        voiceInputMode = true
    }

    fun startTalkNow() {
        val live = liveController ?: return
        if (live.inSession) {
            live.stop()
            return
        }
        if (live.phase == LiveVoiceSessionController.Phase.Error) {
            // 错误态点电话按钮直接重拨：先清错误提示再继续 start（旧逻辑只 dismiss 后 return，
            // 用户要点两次才能重连，表现为「点了没反应/连接不上」）。
            live.dismissError()
        }
        dictation.cancel()
        if (voiceInputMode) {
            voiceRecorder.delete()
            voiceInputMode = false
        }
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { btConnectLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) }
        }
        live.start()
    }

    fun performVoiceAction(action: PendingVoiceAction) {
        pendingVoiceAction = null
        when (action) {
            PendingVoiceAction.Dictation -> startDictationNow()
            PendingVoiceAction.VoiceNote -> startVoiceNoteNow()
            PendingVoiceAction.Talk -> startTalkNow()
        }
    }

    fun requestVoiceAction(action: PendingVoiceAction) {
        if (asrPermission.allRequiredPermissionsGranted) {
            performVoiceAction(action)
        } else {
            pendingVoiceAction = action
            asrPermission.requestPermissions()
        }
    }

    // 授权弹窗返回后执行挂起的语音动作
    LaunchedEffect(asrPermission.allRequiredPermissionsGranted) {
        if (asrPermission.allRequiredPermissionsGranted) {
            pendingVoiceAction?.let { performVoiceAction(it) }
        }
    }

    // 底部渐变遮罩：从输入区顶部一直过渡到屏幕底部（键盘弹出时到键盘上沿），避免消息透到系统导航栏
    val scrimColor = MaterialTheme.colorScheme.background
    val imeInsets = WindowInsets.ime
    Surface(
        color = Color.Transparent,
        modifier = Modifier.drawWithCache {
            val brush = Brush.verticalGradient(
                colors = listOf(scrimColor.copy(alpha = 0f), scrimColor),
                startY = 0f,
                endY = (size.height - imeInsets.getBottom(this)).coerceAtLeast(1f),
            )
            onDrawBehind { drawRect(brush) }
        },
    ) {
        Column(
            modifier = modifier
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!networkAvailable) {
                Text(
                    stringResource(R.string.lyfclaw_offline_banner),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    maxLines = 1,
                )
            }
            if (failedOutbox.isNotEmpty()) {
                FailedOutboxBanner(
                    items = failedOutbox,
                    onRetry = onRetryFailedOutbox,
                    onDismiss = onDismissFailedOutbox,
                )
            }
            MessageQueuePanel(
                state = messageQueue,
                onRemove = onRemoveQueuedMessage,
                onBeginEdit = onBeginEditQueuedMessage,
                onFinishEdit = onFinishEditQueuedMessage,
                onResume = onResumeMessageQueue,
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(containerShape)
                    .chatInputHaze(
                        hazeState = hazeState,
                        displaySetting = settings.displaySetting,
                        containerColor = containerColor,
                        shape = containerShape,
                    ),
                shape = containerShape,
                tonalElevation = 0.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                color = if (settings.displaySetting.enableBlurEffect) Color.Transparent else containerColor,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (state.messageContent.isNotEmpty()) {
                        MediaFileInputRow(state = state)
                    }

                    if (liveController != null && liveController.phase != LiveVoiceSessionController.Phase.Idle) {
                        // Live 通话状态条：Connecting（拨号中）/ Active（通话中，可闭麦）/
                        // Error（挂断原因 + 手动关）。期间不进阶梯式录音条 / 键盘。
                        LiveVoiceStatusRow(
                            phase = liveController.phase,
                            wavePhase = liveController.wavePhase,
                            micMuted = liveController.micMuted,
                            speakerOn = liveController.speakerOn,
                            errorMessage = liveController.errorMessage,
                            onToggleMute = { liveController.toggleMute() },
                            onToggleSpeaker = { liveController.toggleSpeaker() },
                            onDismiss = {
                                liveController.stop()
                                liveController.dismissError()
                            },
                        )
                    } else if (voiceInputMode) {
                        VoiceMessageRecorder(
                            phase = voiceRecorder.phase,
                            elapsedMs = voiceRecorder.elapsedMs,
                            amplitudes = voiceRecorder.amplitudes,
                            transcript = voiceRecorder.transcript,
                            onStart = {
                                if (!asrPermission.allRequiredPermissionsGranted) {
                                    asrPermission.requestPermissions()
                                } else {
                                    voiceRecorder.start()
                                }
                            },
                            onStop = {
                                voiceRecorder.stop()
                            },
                            onDelete = {
                                voiceRecorder.delete()
                                voiceInputMode = false
                            },
                            onSend = {
                                val text = voiceRecorder.transcript.trim()
                                val recording = voiceRecorder.recording
                                if (text.isNotEmpty() && recording != null) {
                                    // 先把产出交给调用方（它会同步把音频复制进托管目录），
                                    // 复位会删掉 cache 里的临时录音，顺序不能反
                                    voiceInputMode = false
                                    onVoiceMessageSend(
                                        VoiceMessageSendRequest(recording = recording, transcript = text)
                                    )
                                    voiceRecorder.reset()
                                }
                            },
                        )
                    } else {
                        if (dictationState.isActive) {
                            DictationStatusRow(
                                state = dictationState,
                                onStop = { dictation.stopAndFinalize() },
                            )
                        }
                        TextInputRow(
                            state = state,
                            assistant = assistant,
                            groupMembers = groupMembers,
                            onSendMessage = { sendMessage() },
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        // 推理等级由后端按 bot 配置决定；客户端不再持有模型能力清单，这里不再显示本地切换入口
                        Spacer(modifier = Modifier.weight(1f))

                        // 附件「+」入口已对 lyfclaw 模式放开（12-08 direct-media）：
                        // 图片 parts 经 uploadImage 上传 bot 工作区、随 images 字段发给
                        // 后端 native 内联。语音走专用 upload 链不受影响。
                        ActionIconButton(
                            onClick = onMoreClick
                        ) {
                            Icon(
                                imageVector = HugeIcons.Add01,
                                contentDescription = stringResource(R.string.more_options)
                            )
                        }

                        // 麦克风（对齐 openclaw）：点击听写/停止，长按语音选项菜单；
                        // 通话中隐藏（挂断由状态行/主按钮负责）。
                        if (!talkActive) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .combinedClickable(
                                        onClick = {
                                            if (voiceInputMode) {
                                                // 退出语音消息模式：丢弃未发送的录音
                                                voiceRecorder.delete()
                                                voiceInputMode = false
                                            } else if (dictationState.isActive) {
                                                dictation.stopAndFinalize()
                                            } else {
                                                requestVoiceAction(PendingVoiceAction.Dictation)
                                            }
                                        },
                                        onLongClick = {
                                            if (!dictationState.isActive) voiceMenuExpanded = true
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (voiceInputMode) HugeIcons.Keyboard else HugeIcons.Voice,
                                    contentDescription = stringResource(
                                        when {
                                            voiceInputMode || dictationState.isActive ->
                                                R.string.composer_dictation_stop

                                            else -> R.string.composer_dictation_start
                                        }
                                    ),
                                    tint = if (voiceInputMode || dictationState.isActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                VoiceOptionsMenu(
                                    expanded = voiceMenuExpanded,
                                    onDismissRequest = { voiceMenuExpanded = false },
                                    dictationEnabled = !talkActive && !dictationState.isActive,
                                    voiceNoteEnabled = !talkActive && !dictationState.isActive && !voiceInputMode,
                                    talkEnabled = liveController != null && !talkActive &&
                                        !dictationState.isActive && !voiceInputMode,
                                    onDictation = { requestVoiceAction(PendingVoiceAction.Dictation) },
                                    onVoiceNote = { requestVoiceAction(PendingVoiceAction.VoiceNote) },
                                    onTalk = { requestVoiceAction(PendingVoiceAction.Talk) },
                                )
                            }
                        }

                        if (loading) {
                            KeepScreenOn()
                        }

                        val primaryAction = resolveChatComposerPrimaryAction(
                            talkActive = talkActive,
                            runActive = loading,
                            hasContent = !state.isEmpty(),
                            voiceNoteActive = voiceInputMode,
                        )
                        AnimatedVisibility(
                            visible = primaryAction != ChatComposerPrimaryAction.None,
                            enter = fadeIn() + scaleIn(),
                            exit = fadeOut() + scaleOut(),
                        ) {
                            when (primaryAction) {
                                ChatComposerPrimaryAction.Talk -> PrimaryRoundButton(
                                    icon = HugeIcons.Call02,
                                    contentDescription = stringResource(R.string.composer_primary_talk),
                                    testTag = "chat_primary_talk",
                                    containerColor = if (liveController != null) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    contentColor = if (liveController != null) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                    },
                                    onClick = {
                                        if (liveController == null) {
                                            toaster.show(
                                                message = context.getString(R.string.composer_voice_talk_unavailable),
                                                type = ToastType.Error,
                                            )
                                        } else {
                                            requestVoiceAction(PendingVoiceAction.Talk)
                                        }
                                    },
                                )

                                ChatComposerPrimaryAction.Stop -> if (talkActive) {
                                    PrimaryRoundButton(
                                        icon = HugeIcons.CallEnd01,
                                        contentDescription = stringResource(R.string.composer_primary_end_talk),
                                        testTag = "chat_primary_end_talk",
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                        onClick = { liveController.stop() },
                                    )
                                } else {
                                    SendButton(
                                        loading = true,
                                        empty = true,
                                        onClick = { sendMessage() },
                                        onLongClick = { sendMessageWithoutAnswer() },
                                    )
                                }

                                ChatComposerPrimaryAction.Send -> SendButton(
                                    loading = loading,
                                    empty = false,
                                    onClick = { sendMessage() },
                                    onLongClick = { sendMessageWithoutAnswer() },
                                )

                                ChatComposerPrimaryAction.None -> Unit
                            }
                        }
                    }
                }
            }

        }
    }
}

@Composable
private fun SendButton(
    loading: Boolean,
    empty: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showStop = loading && empty
    val containerColor = when {
        showStop -> MaterialTheme.colorScheme.errorContainer
        empty -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.primary
    }
    val contentColor = when {
        showStop -> MaterialTheme.colorScheme.onErrorContainer
        empty -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onPrimary
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(30.dp)
            .testTag("chat_send_button")
            .clip(CircleShape)
            .combinedClickable(
                enabled = showStop || !empty,
                onClick = onClick,
                onLongClick = onLongClick,
            )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            color = containerColor,
            content = {},
        )
        Icon(
            imageVector = if (showStop) HugeIcons.Cancel01 else HugeIcons.ArrowUp02,
            contentDescription = stringResource(if (showStop) R.string.stop else R.string.send),
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun DictationStatusRow(
    state: ChatDictationState,
    onStop: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = HugeIcons.Voice,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            val text = when {
                state.phase == ChatDictationState.Phase.Transcribing ->
                    stringResource(R.string.composer_dictation_transcribing)

                state.partialText.isNotBlank() -> state.partialText
                else -> stringResource(R.string.composer_dictation_listening)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (state.phase == ChatDictationState.Phase.Listening) {
                TextButton(onClick = onStop) {
                    Text(stringResource(R.string.composer_dictation_stop))
                }
            }
        }
    }
}

@Composable
private fun PrimaryRoundButton(
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(30.dp)
            .testTag(testTag)
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            color = containerColor,
            content = {},
        )
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = contentColor,
            modifier = Modifier.size(18.dp),
        )
    }
}

private enum class PendingVoiceAction { Dictation, VoiceNote, Talk }

private fun ChatDictationFailure.messageRes(): Int = when (this) {
    ChatDictationFailure.PermissionDenied -> R.string.composer_dictation_error_permission
    ChatDictationFailure.NoRecognizer,
    ChatDictationFailure.Unsupported -> R.string.composer_dictation_error_unavailable

    ChatDictationFailure.Busy -> R.string.composer_dictation_error_busy
    ChatDictationFailure.Audio -> R.string.composer_dictation_error_audio
    ChatDictationFailure.Network,
    ChatDictationFailure.Server -> R.string.composer_dictation_error_network

    ChatDictationFailure.NoMatch -> R.string.composer_dictation_error_no_match
    ChatDictationFailure.Backend -> R.string.composer_dictation_error_backend
    ChatDictationFailure.Unknown -> R.string.composer_dictation_error_unknown
}

@Composable
private fun ActionIconButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.size(30.dp),
        shape = CircleShape,
        tonalElevation = 0.dp,
        color = Color.Transparent,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
private fun TextInputRow(
    state: ChatInputState,
    assistant: Assistant,
    groupMembers: List<Pair<String, String>> = emptyList(),
    onSendMessage: () -> Unit,
) {
    val settings = LocalSettings.current
    val filesManager: FilesManager = koinInject()
    val quickMessages = remember(settings.quickMessages, assistant.quickMessageIds) {
        settings.getQuickMessagesOfAssistant(assistant)
    }

    var isEditingReasoning by remember { mutableStateOf(false) }

    // lyfclaw 直聊：`@` 工作区文件提及（2026-12-07 Top4）。
    // 已选 refs 存在 ChatInputState（发送链要用它展开）。
    val mentionRefs = state.lyfclawMentionRefs

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // 群会话：点成员芯片把 @名字 插进输入框，发送时解析为定向发言人
        if (groupMembers.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                groupMembers.forEach { (_, name) ->
                    Surface(
                        onClick = { state.appendText("@$name ") },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = "@$name",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
        // 直聊（非群）：`@` 文件建议条（群会话的 @ 语义是定向成员，不混用）
        if (groupMembers.isEmpty() && settings.isLyfclawLoggedIn) {
            LyfclawFileMentionBar(state = state, mentionRefs = mentionRefs)
        }
        if (state.isEditing()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = stringResource(R.string.editing))
                    Spacer(Modifier.weight(1f))
                    if (state.editingReasoning != null) {
                        TextButton(onClick = { isEditingReasoning = true }) {
                            Text(stringResource(R.string.chat_input_edit_reasoning))
                        }
                    }
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = stringResource(R.string.cancel_edit),
                        modifier = Modifier.clickable { state.clearInput() }
                    )
                }
            }
        }

        var isFocused by remember { mutableStateOf(false) }
        var isFullScreen by remember { mutableStateOf(false) }
        val receiveContentListener = remember(
            settings.displaySetting.pasteLongTextAsFile, settings.displaySetting.pasteLongTextThreshold
        ) {
            ReceiveContentListener { transferableContent ->
                when {
                    transferableContent.hasMediaType(MediaType.Image) -> {
                        transferableContent.consume { item ->
                            val uri = item.uri
                            if (uri != null) {
                                state.addImages(
                                    filesManager.createChatFilesByContents(
                                        listOf(uri)
                                    )
                                )
                            }
                            uri != null
                        }
                    }

                    settings.displaySetting.pasteLongTextAsFile && transferableContent.hasMediaType(MediaType.Text) -> {
                        transferableContent.consume { item ->
                            val text = item.text?.toString()
                            if (text != null && text.length > settings.displaySetting.pasteLongTextThreshold) {
                                val document = filesManager.createChatTextFile(text)
                                state.addFiles(listOf(document))
                                true
                            } else {
                                false
                            }
                        }
                    }

                    else -> transferableContent
                }
            }
        }


        TextField(
            state = state.textContent,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("chat_input")
                .contentReceiver(receiveContentListener)
                .onFocusChanged {
                    isFocused = it.isFocused
                },
            shape = MaterialTheme.shapes.largeIncreased,
            placeholder = {
                Text(stringResource(R.string.chat_input_placeholder))
            },
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = if (settings.displaySetting.sendOnEnter) ImeAction.Send else ImeAction.Default
            ),
            onKeyboardAction = {
                if (settings.displaySetting.sendOnEnter && !state.isEmpty()) {
                    onSendMessage()
                }
            },
            colors = TextFieldDefaults.colors().copy(
                unfocusedIndicatorColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
            trailingIcon = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isFocused) {
                        IconButton(
                            onClick = {
                                isFullScreen = !isFullScreen
                            }) {
                            Icon(HugeIcons.Fullscreen, null)
                        }
                    }
                }
            },
            leadingIcon = if (quickMessages.isNotEmpty()) {
                {
                    QuickMessageButton(quickMessages = quickMessages, state = state)
                }
            } else null,
        )
        if (isFullScreen) {
            FullScreenEditor(
                textState = state.textContent,
                placeholder = stringResource(R.string.chat_input_placeholder),
            ) {
                isFullScreen = false
            }
        }
        val reasoningState = state.editingReasoning
        if (isEditingReasoning && reasoningState != null) {
            FullScreenEditor(textState = reasoningState, placeholder = stringResource(R.string.chat_input_reasoning_placeholder)) {
                isEditingReasoning = false
            }
        }
    }
}


@Composable
private fun QuickMessageButton(
    quickMessages: List<QuickMessage>,
    state: ChatInputState,
) {
    var expanded by remember { mutableStateOf(false) }
    IconButton(
        onClick = {
            expanded = !expanded
        }) {
        Icon(HugeIcons.Zap, null)
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .widthIn(min = 200.dp, max = 360.dp)
        ) {
            quickMessages.forEach { quickMessage ->
                Surface(
                    onClick = {
                        state.appendText(quickMessage.content)
                        expanded = false
                    },
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp)
                    ) {
                        Text(
                            text = quickMessage.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = quickMessage.content,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FullScreenEditor(
    textState: TextFieldState,
    placeholder: String,
    onDone: () -> Unit
) {
    BasicAlertDialog(
        onDismissRequest = {
            onDone()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
            verticalArrangement = Arrangement.Bottom
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 800.dp)
                    .fillMaxHeight(0.9f),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .padding(8.dp)
                        .fillMaxSize(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row {
                        TextButton(
                            onClick = {
                                onDone()
                            }) {
                            Text(stringResource(R.string.chat_page_save))
                        }
                    }
                    TextField(
                        state = textState,
                        modifier = Modifier
                            .padding(bottom = 2.dp)
                            .fillMaxSize(),
                        shape = RoundedCornerShape(32.dp),
                        placeholder = {
                            Text(placeholder)
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                        ),
                        colors = TextFieldDefaults.colors().copy(
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                    )
                }
            }
        }
    }
}

/**
 * 发件箱失败停牌横幅（outbox FAILED，2026-12-06 闭环收口）：
 * 掉线/断流后停牌的消息在此给用户**显式裁决**——重试（新一轮，新幂等键）
 * 或放弃（清行）。不自动重放（后端可能已跑完整轮，自动重发=重复回复）。
 */
@Composable
private fun FailedOutboxBanner(
    items: List<me.rerere.rikkahub.service.OutboxFailedItem>,
    onRetry: (me.rerere.rikkahub.service.OutboxFailedItem) -> Unit,
    onDismiss: (Uuid) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (item in items) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                tonalElevation = 0.dp,
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = HugeIcons.CellularNetworkOffline,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                    ) {
                        Text(
                            stringResource(R.string.lyfclaw_outbox_banner_unsent, item.text)
                                .let { if (it.length > 40) it.take(40) + "…" else it },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 1,
                        )
                        item.error?.takeIf { it.isNotBlank() }?.let { reason ->
                            Text(
                                reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.7f),
                                maxLines = 1,
                            )
                        }
                    }
                    TextButton(
                        onClick = { onRetry(item) },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text(stringResource(R.string.lyfclaw_outbox_retry)) }
                    TextButton(
                        onClick = { onDismiss(item.id) },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text(stringResource(R.string.lyfclaw_outbox_dismiss)) }
                }
            }
        }
    }
}

/**
 * lyfclaw 直聊的 `@` 工作区文件提及条（2026-12-07 Top4）。
 *
 * 输入态：**文本以 `@query` 结尾**（光标在末尾的简化判定——移动端输入基本追尾；
 * `@` 前必须是行首/空白，`@` 与结尾之间无空白，与 web 端 `mentionQuery` 同判定）。
 * 选中后把尾部 token 替换为 `@<rel>`（refs 记进 [ChatInputState.lyfclawMentionRefs]，
 * 发送链 `expandMentions` 只展开「选过的」）。
 */
@Composable
private fun LyfclawFileMentionBar(
    state: ChatInputState,
    mentionRefs: SnapshotStateList<me.rerere.rikkahub.service.LyfclawMentionRef>,
) {
    val lyfclawChatService: me.rerere.rikkahub.service.LyfclawChatService = koinInject()
    val settings = LocalSettings.current
    val text = state.textContent.text.toString()
    val query = me.rerere.rikkahub.service.mentionQuery(text, text.length)

    val suggestions by androidx.compose.runtime.produceState(
        initialValue = emptyList<me.rerere.rikkahub.service.LyfclawChatService.LyfclawWorkspaceFile>(),
        key1 = query,
    ) {
        if (query == null) {
            value = emptyList()
            return@produceState
        }
        val botLabel = settings.lyfclawBotLabel
        if (botLabel.isBlank()) {
            value = emptyList()
            return@produceState
        }
        value = runCatching {
            lyfclawChatService.listWorkspaceFiles(botLabel, q = query.removePrefix("@"))
        }.getOrDefault(emptyList())
    }

    if (query == null || suggestions.isEmpty()) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        suggestions.take(8).forEach { file ->
            Surface(
                onClick = {
                    val ref = me.rerere.rikkahub.service.LyfclawMentionRef(
                        rel = file.rel, path = file.path
                    )
                    val (next, _) = me.rerere.rikkahub.service.applyMention(
                        text, text.length, ref
                    )
                    state.textContent.edit {
                        replace(0, length, next)
                        placeCursorBeforeCharAt(next.length)
                    }
                    // 同 rel 不重复记（重选只是改了位置）；token 被删后 refs 残留
                    // 无害（expandMentions 对不存在的 token 原样保留）。
                    if (mentionRefs.none { it.rel == file.rel }) mentionRefs.add(ref)
                },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = "@${file.rel}",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}
