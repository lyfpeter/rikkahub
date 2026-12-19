package me.rerere.rikkahub.service

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant as _toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.ui.SpeakerSnapshot
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.ToolPartStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.common.android.Logging
import me.rerere.rikkahub.data.remote.LyfclawSseAuthException
import me.rerere.rikkahub.data.remote.isLyfclawAuthFailure
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.model.cancelInterruptedTools
import me.rerere.rikkahub.data.model.deleteMessage
import me.rerere.rikkahub.data.model.editMessage
import me.rerere.rikkahub.data.model.fillModelSnapshots
import me.rerere.rikkahub.data.model.fork
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import me.rerere.rikkahub.data.model.insertContextCheckpoint
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.data.model.localFileUrls
import me.rerere.rikkahub.data.model.replaceUserRegexes
import me.rerere.rikkahub.data.model.selectBranch
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.model.withAssistantUpdate
import me.rerere.rikkahub.data.model.withNodeFavorite
import me.rerere.rikkahub.data.model.withToolApproval
import me.rerere.rikkahub.data.model.withoutConversationFields
import me.rerere.rikkahub.data.model.withoutUnresumableToolCalls
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import kotlin.uuid.Uuid

private const val TAG = "ChatService"

/** 轮次完成后权威对账的 debounce：合并 Done 与完成快照的连续触发。 */
private const val LYFCLAW_RECONCILE_DEBOUNCE_MS = 1_500L

data class ChatError(
    val id: Uuid = Uuid.random(),
    val title: String? = null,
    val error: Throwable,
    val conversationId: Uuid? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val solution: ChatErrorSolution? = null,
)

enum class ChatErrorSolution {
    CheckFastModelSettings,
}

class ChatService(
    private val context: Application,
    private val appScope: AppScope,
    private val appEventBus: AppEventBus,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val filesManager: FilesManager,
    private val folderRepository: FolderRepository,
    // lyfclaw 后端对话服务（唯一生成通道）
    private val lyfclawChatService: LyfclawChatService? = null,
    // 后台推送管理器——通过 Koin 懒加载避免循环依赖
    private val lazyPushManager: kotlin.Lazy<LyfclawPushManager>? = null,
    // 持久发件箱：掉线/被杀不丢轮（openclaw 对齐 2026-12-06）
    private val outboxManager: OutboxManager? = null,
    // lyfclaw 快照缓存 DAO：历史回拉按指纹按需拉取（2026-12-14）
    private val lyfclawSnapshotCacheDao: me.rerere.rikkahub.data.db.dao.LyfclawSnapshotCacheDAO? = null,
    // TTS 播报队列（2026-12-15：修连续叠播/不随轮次打断；可选注入便于单测）
    private val voiceAnnouncementManager: me.rerere.rikkahub.data.voice.VoiceAnnouncementManager? = null,
) {
    init {
        // 冷启动：把上次进程被杀时未派发的消息回灌内存队列。
        // OutboxManager 回调走 IO 线程，sendMessage 线程安全（synchronized(session)）。
        outboxManager?.restorePending { conversationId, parts, answer ->
            appScope.launch { sendMessage(conversationId, parts, answer) }
        }
    }
    /** 一轮生成的结果 */
    private sealed interface TurnResult {
        data class Finished(val awaitingApproval: Boolean) : TurnResult

        /** 没能完成：错误已经报告给用户，消息队列也已暂停 */
        data object Failed : TurnResult
    }

    private val conversationStore = object : ConversationStore {
        override suspend fun prepareWrite(): (Conversation) -> Conversation {
            // 会话落库即视为开始，此时把助手的配置固定到会话上
            val settings = settingsStore.awaitLoaded()
            return { it.bindConfig(settings).fillModelSnapshots(settings) }
        }

        override suspend fun write(previous: Conversation?, current: Conversation) {
            if (previous == null && !conversationRepo.existsConversationById(current.id)) {
                conversationRepo.insertConversation(current)
            } else {
                conversationRepo.updateConversation(current)
            }
            if (previous != null && previous.messageNodes !== current.messageNodes) {
                withContext(Dispatchers.IO) { deleteUnreferencedFiles(previous, current) }
            }
        }
    }

    private val sessionManager = ConversationSessionManager(
        scope = appScope,
        store = conversationStore,
        createInitialConversation = { id ->
            Conversation.ofId(id, assistantId = settingsStore.settingsFlow.value.getCurrentAssistant().id)
        },
        onGenerationFinished = ::onSessionGenerationFinished,
    )

    // 错误状态
    private val _errors = MutableStateFlow<List<ChatError>>(emptyList())
    val errors: StateFlow<List<ChatError>> = _errors.asStateFlow()

    fun addError(
        error: Throwable,
        conversationId: Uuid? = null,
        title: String? = null,
        solution: ChatErrorSolution? = null,
    ) {
        if (error is CancellationException) return
        _errors.update {
            it + ChatError(title = title, error = error, conversationId = conversationId, solution = solution)
        }
    }

    fun dismissError(id: Uuid) {
        _errors.update { list -> list.filter { it.id != id } }
    }

    fun clearAllErrors() {
        _errors.value = emptyList()
    }

    // 生成完成流
    private val _generationDoneFlow = MutableSharedFlow<Uuid>()
    val generationDoneFlow: SharedFlow<Uuid> = _generationDoneFlow.asSharedFlow()

    fun cleanup() = runCatching { sessionManager.cleanup() }

    private fun onSessionGenerationFinished(session: ConversationSession, cause: Throwable?) {
        // 取消只来自停止（已自行暂停）或删除，这里再暂停会盖掉停止后用户发送时恢复的队列
        if (cause != null && cause !is CancellationException) session.messageQueue.pause()
        if (session.state.value.isAwaitingToolApproval) {
            session.messageQueue.failReplyWaiters(context.getString(R.string.chat_page_voice_tool_approval))
        }
        appScope.launch { dispatchNextQueuedMessage(session.id) }
    }

    // 保留 UI/Web 的入口，生命周期和状态查询统一交给 SessionManager。
    fun addConversationReference(conversationId: Uuid) {
        sessionManager.acquire(conversationId)
    }

    fun removeConversationReference(conversationId: Uuid) {
        sessionManager.release(conversationId)
    }

    fun getConversationFlow(conversationId: Uuid): StateFlow<Conversation> =
        sessionManager.getConversationFlow(conversationId)

    /** 会话的最新内容：已加载的以内存为准，否则读数据库 */
    suspend fun getConversation(conversationId: Uuid): Conversation? =
        sessionManager.get(conversationId)?.takeIf { it.isInitialized }?.state?.value
            ?: conversationRepo.getConversationById(conversationId)

    fun getGenerationJobStateFlow(conversationId: Uuid): Flow<Job?> =
        sessionManager.getGenerationJobStateFlow(conversationId)

    fun getProcessingStatusFlow(conversationId: Uuid): StateFlow<String?> =
        sessionManager.getProcessingStatusFlow(conversationId)

    fun getProjectionFlow(conversationId: Uuid): StateFlow<me.rerere.ai.ui.projection.ChatProjection?> =
        sessionManager.getProjectionFlow(conversationId)

    fun getReplyMessageIdFlow(conversationId: Uuid): StateFlow<Uuid?> =
        sessionManager.getReplyMessageIdFlow(conversationId)

    fun getGenerationStartedAtFlow(conversationId: Uuid): StateFlow<Long?> =
        sessionManager.getGenerationStartedAtFlow(conversationId)

    fun getConversationJobs(): Flow<Map<Uuid, Job?>> = sessionManager.getConversationJobs()

    private fun launchGenerationJob(
        conversationId: Uuid,
        keepAliveInBackground: Boolean = true,
        block: suspend () -> Unit,
    ): Job {
        if (!keepAliveInBackground) return appScope.launch(start = CoroutineStart.LAZY) { block() }

        return appScope.launch(start = CoroutineStart.LAZY) {
            val generationId = Uuid.random()
            val foregroundStarted = ChatGenerationForegroundService.acquire(
                context = context,
                generationId = generationId,
                conversationId = conversationId,
            )
            try {
                block()
            } finally {
                if (foregroundStarted) {
                    ChatGenerationForegroundService.release(context, generationId)
                }
            }
        }
    }

    // ---- 初始化对话 ----

    suspend fun initializeConversation(conversationId: Uuid) {
        withLoadedSession(conversationId) { session ->
            settingsStore.selectAssistant(session.state.value.assistantId)
        }
    }

    private suspend fun ensureInitialized(session: ConversationSession) {
        session.initialize(
            load = { loadConversation(session.id) },
            create = { newConversation(session.id) },
        )
    }

    /** 持有会话引用并确保已加载后执行 [block]；[createIfMissing] 为 false 时数据库里没有就抛异常 */
    private suspend fun <T> withLoadedSession(
        conversationId: Uuid,
        createIfMissing: Boolean = true,
        block: suspend (ConversationSession) -> T,
    ): T = sessionManager.withSession(conversationId) { session ->
        session.initialize(
            load = { loadConversation(conversationId) },
            create = {
                if (!createIfMissing) throw IllegalStateException("Conversation not found")
                newConversation(conversationId)
            },
        )
        block(session)
    }

    // 新建对话, 并添加预设消息
    private suspend fun newConversation(conversationId: Uuid): Conversation {
        val assistant = settingsStore.awaitLoaded().getCurrentAssistant()
        return Conversation.ofId(
            id = conversationId,
            assistantId = assistant.id,
            newConversation = true
        ).updateCurrentMessages(assistant.presetMessages)
    }

    // 引入会话配置之前创建的会话没有固定配置，加载时按助手当前的值补上，之后不再随助手变化。
    private suspend fun loadConversation(conversationId: Uuid): Conversation? {
        val conversation = conversationRepo.getConversationById(conversationId) ?: return null
        // settingsFlow 在启动初期还是占位值，固定配置必须基于真实设置
        val bound = conversation.bindConfig(settingsStore.awaitLoaded())
        if (bound !== conversation) conversationRepo.updateConversationConfig(bound)
        return bound
    }

    /**
     * 加载会话后在最新状态上修改并落库。
     * 删除消息或切换分支也可能解除工具审批阻塞，落库后重新检查队列。
     */
    private suspend fun mutate(conversationId: Uuid, transform: (Conversation) -> Conversation): Conversation =
        withLoadedSession(conversationId) { session ->
            session.update(transform)
            session.flush().also { dispatchNextQueuedMessage(conversationId) }
        }

    // 只删上次落库时引用、这次落库不再引用的文件；只在内存里出现过的文件宁可漏删也不误删
    private fun deleteUnreferencedFiles(previous: Conversation, current: Conversation) {
        val session = sessionManager.get(current.id)
        val queuedFiles = (session?.messageQueue?.state?.value?.messages.orEmpty() +
            listOfNotNull(session?.submittingMessage))
            .flatMap { it.parts }.localFileUrls().map { it.toUri() }
        val retainedFiles = (current.files + queuedFiles).toSet()
        val deletedFiles = previous.files.filter { it !in retainedFiles }
        if (deletedFiles.isNotEmpty()) {
            filesManager.deleteChatFiles(deletedFiles)
            Log.w(TAG, "deleteUnreferencedFiles: $deletedFiles")
        }
    }

    // ---- 发送消息 ----

    fun getMessageQueueFlow(conversationId: Uuid): StateFlow<MessageQueueState> =
        sessionManager.getMessageQueueFlow(conversationId)

    /** 发件箱失败停牌消息流（outbox FAILED 行：UI 横幅消费，2026-12-06 闭环收口）。 */
    fun getFailedOutboxFlow(conversationId: Uuid): Flow<List<OutboxFailedItem>> =
        outboxManager?.failedItemsOf(conversationId) ?: kotlinx.coroutines.flow.flowOf(emptyList())

    /** 放弃一条失败停牌消息（清行；重试走 [retryFailedOutbox]）。 */
    fun dismissFailedOutbox(conversationId: Uuid, id: Uuid) {
        outboxManager?.clearFailed(id)
    }

    /** 重试：清旧行 + 重新入队（新 outbox 行 = 新幂等键 = 服务端新轮次，语义同首次发送）。 */
    fun retryFailedOutbox(conversationId: Uuid, item: OutboxFailedItem) {
        outboxManager?.clearFailed(item.id)
        appScope.launch { sendMessage(conversationId, listOf(UIMessagePart.Text(item.text)), item.answer) }
    }

    fun removeQueuedMessage(conversationId: Uuid, messageId: Uuid) {
        sessionManager.get(conversationId)?.messageQueue?.remove(messageId)?.let(::cleanupQueuedAttachments)
        dispatchNextQueuedMessage(conversationId)
    }

    fun beginEditQueuedMessage(conversationId: Uuid, messageId: Uuid): QueuedMessage? =
        sessionManager.get(conversationId)?.messageQueue?.beginEdit(messageId)

    fun finishEditQueuedMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>? = null
    ) {
        sessionManager.get(conversationId)?.messageQueue?.finishEdit(messageId, parts)
            ?.let(::cleanupQueuedAttachments)
        dispatchNextQueuedMessage(conversationId)
    }

    private fun cleanupQueuedAttachments(previous: QueuedMessage) {
        val candidates = previous.parts.localFileUrls()
        if (candidates.isEmpty()) return
        appScope.launch {
            try {
                // 未打开的会话及未选中的分支也可能引用同一附件。
                val persistedReferences =
                    candidates.filter { conversationRepo.hasFileReference(it) }.toSet()
                // 数据库查询挂起期间队列可能已推进，删除前重新读取内存引用。
                val currentSessions = sessionManager.snapshot()
                val unusedFiles = unreferencedQueuedAttachmentUrls(
                    previous = previous,
                    conversations = currentSessions.map { it.state.value },
                    pendingMessages = currentSessions.flatMap {
                        it.messageQueue.state.value.messages + listOfNotNull(it.submittingMessage)
                    },
                ) - persistedReferences
                if (unusedFiles.isNotEmpty()) {
                    filesManager.deleteChatFiles(unusedFiles.map { it.toUri() })
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // 无法确认引用时保留文件，避免误删。
                Log.w(TAG, "Failed to clean queued attachments", e)
            }
        }
    }

    fun resumeMessageQueue(conversationId: Uuid) {
        sessionManager.get(conversationId)?.messageQueue?.resume()
        dispatchNextQueuedMessage(conversationId)
    }

    fun sendMessage(conversationId: Uuid, content: List<UIMessagePart>, answer: Boolean = true) {
        if (content.isEmptyInputMessage()) return
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            if (session.messageQueue.state.value.messages.isEmpty()) session.messageQueue.resume()
            val queuedId = Uuid.random()
            // 落件箱（PENDING）——离线/被杀后冷启动可恢复；
            // 只记纯文本轮次（语音/附件轮的目标文本在此处取不到稳定序列化）
            content.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }.takeIf { it.isNotBlank() }
                ?.let { outboxManager?.record(conversationId, queuedId, it, answer) }
            session.messageQueue.enqueue(content, answer, id = queuedId)
            dispatchNextQueuedMessage(conversationId)
        }
    }

    /** Enqueue immediately; the result belongs to this item even after edits or later turns. */
    fun enqueueVoiceMessage(conversationId: Uuid, text: String): Deferred<String?> {
        val session = sessionManager.getOrCreate(conversationId)
        val reply = CompletableDeferred<String?>()
        synchronized(session) {
            check(text.isNotBlank()) { context.getString(R.string.chat_page_voice_empty) }
            check(!session.messageQueue.state.value.paused || session.messageQueue.state.value.messages.isEmpty()) {
                context.getString(R.string.chat_page_voice_resume_queue)
            }
            check(!session.state.value.isAwaitingToolApproval) {
                context.getString(R.string.chat_page_voice_tools_before_resume)
            }
            if (session.messageQueue.state.value.messages.isEmpty()) session.messageQueue.resume()
            session.messageQueue.enqueue(listOf(UIMessagePart.Text(text)), reply = reply)
            dispatchNextQueuedMessage(conversationId)
        }
        return reply
    }

    private fun dispatchNextQueuedMessage(conversationId: Uuid): Job? {
        val session = sessionManager.get(conversationId) ?: return null
        synchronized(session) {
            // A pending tool approval is still part of the current turn.
            if (session.getJob() != null || session.state.value.isAwaitingToolApproval) return null
            val next = session.messageQueue.takeNext() ?: return null
            session.submittingMessage = next
            return sendQueuedMessage(session, next)
        }
    }

    private fun sendQueuedMessage(session: ConversationSession, queued: QueuedMessage): Job {
        val conversationId = session.id
        // 新消息开始初始化前就清掉旧回复，初始化失败或任务启动前取消也不能留下旧预览。
        session.replyMessageId.value = null
        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = queued.answer,
        ) {
            try {
                ensureInitialized(session)
                finishInterruptedPendingTools(session)

                val assistant = settingsStore.awaitLoaded().getStoredAssistantOf(session.state.value)
                val processedContent = queued.parts.replaceUserRegexes(assistant)

                // 添加消息到列表
                val previousIds = session.state.value.currentMessages.mapTo(HashSet()) { it.id }
                session.update {
                    it.copy(
                        messageNodes = it.messageNodes + UIMessage(
                            role = MessageRole.USER,
                            parts = processedContent,
                        ).toMessageNode(),
                    )
                }
                session.flush()
                session.submittingMessage = null

                // 开始补全：生成统一由 lyfclaw 后端负责（SSE 流式）
                val result = if (queued.answer) {
                    runLyfclawTurn(session, processedContent)
                } else {
                    null
                }

                // 标题由后端能力接管后不再本地生成，这里只在完成后刷新一次列表态
                if (result is TurnResult.Finished) {
                    sessionManager.launchWithSession(conversationId) { generateTitle(conversationId) }
                }
                // 发件箱收口：完成（含 Finished / answer=false 旁路轮）即视为已投递
                if (result != TurnResult.Failed) {
                    outboxManager?.markDelivered(queued.id)
                } else {
                    // 停为 FAILED 永不自动重放：SSE 断流后后端可能已开跑，
                    // 自动重发会造成重复轮次——重不重发由用户决定。
                    outboxManager?.markFailed(queued.id, context.getString(R.string.error_title_send_message))
                }

                queued.reply?.completeWith(runCatching {
                    check(result != TurnResult.Failed) { context.getString(R.string.chat_page_voice_generation_failed) }
                    check((result as? TurnResult.Finished)?.awaitingApproval != true) {
                        context.getString(R.string.chat_page_voice_tool_approval)
                    }
                    session.state.value.currentMessages
                        .filter { it.id !in previousIds && it.role == MessageRole.ASSISTANT }
                        .joinToString("\n") { it.toText() }
                })
                // Voice owns playback, including when its observer has already left the page.
                // The ordinary autoplay collector must not read a late voice reply again.
                if (queued.reply == null) _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                queued.reply?.completeExceptionally(e)
                e.printStackTrace()
                // 未走完 runLyfclawTurn 的失败（初始化炸/被取消后用户重发）：同样停牌
                outboxManager?.markFailed(queued.id, e.message ?: e::class.simpleName)
                reportFailure(session, e, R.string.error_title_send_message)
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) queued.reply?.completeExceptionally(cause)
            synchronized(session) {
                if (session.submittingMessage?.id == queued.id) session.submittingMessage = null
            }
        }
        session.setJob(job)
        return job
    }

    // 发送、重新生成和审批失败时报告错误并暂停队列，排队的消息等用户处理完再继续
    private fun reportFailure(session: ConversationSession, error: Exception, @StringRes title: Int) {
        if (error is CancellationException) throw error
        session.messageQueue.pause()
        addError(error, session.id, title = context.getString(title))
    }

    // ---- 重新生成消息 ----

    /** 重新生成用户消息时去掉它之后的节点再回复；重新生成助手消息时在它的节点上新开一个分支 */
    fun regenerateAtMessage(conversationId: Uuid, messageId: Uuid) {
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            val previousJob = session.getJob()
            val job = launchGenerationJob(conversationId = conversationId) {
                try {
                    previousJob?.join()
                    session.replyMessageId.value = null
                    ensureInitialized(session)
                    val node = session.state.value.getMessageNodeByMessageId(messageId)
                        ?: return@launchGenerationJob

                    if (node.role == MessageRole.USER) {
                        session.tryUpdate { conversation ->
                            val index = conversation.messageNodes.indexOfFirst { it.id == node.id }
                            // 查找之后这条消息被删掉了
                            if (index == -1) return@tryUpdate null
                            conversation.copy(messageNodes = conversation.messageNodes.take(index + 1))
                        } ?: return@launchGenerationJob
                        session.flush()
                        runLyfclawTurn(session, node.currentMessage.parts)
                    } else {
                        // 重新生成助手消息：找到它对应的用户消息内容
                        val conversation = session.state.value
                        val nodeIndex = conversation.messageNodes.indexOfFirst { it.id == node.id }
                        val userNode = conversation.messageNodes
                            .take(nodeIndex)
                            .lastOrNull { it.role == MessageRole.USER }
                        val userContent = userNode?.currentMessage?.parts ?: emptyList()
                        // 群会话 v1 只支持「整轮重跑」：丢掉该用户消息之后的所有发言人节点，再整组重跑
                        val isGroup = conversation.config?.groupMemberBotLabels.orEmpty().isNotEmpty()
                        if (isGroup && userNode != null) {
                            session.tryUpdate { conv ->
                                val userIdx = conv.messageNodes.indexOfFirst { it.id == userNode.id }
                                if (userIdx == -1) null
                                else conv.copy(messageNodes = conv.messageNodes.take(userIdx + 1))
                            } ?: return@launchGenerationJob
                            session.flush()
                        }
                        runLyfclawTurn(session, userContent)
                    }

                    _generationDoneFlow.emit(conversationId)
                } catch (e: Exception) {
                    reportFailure(session, e, R.string.error_title_regenerate_message)
                }
            }

            session.setJob(job)
        }
    }

    // ---- 处理工具调用审批 ----

    fun handleToolApproval(
        conversationId: Uuid,
        toolCallId: String,
        approved: Boolean,
        reason: String = "",
        answer: String? = null,
    ) {
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            val previousJob = session.getJob()

            val hasOtherPendingTools = session.state.value.currentMessages.any { message ->
                message.getTools().any { it.isPending && it.toolCallId != toolCallId }
            }

            val job = launchGenerationJob(
                conversationId = conversationId,
                keepAliveInBackground = !hasOtherPendingTools,
            ) {
                try {
                    afterPreviousGeneration(previousJob) {
                        ensureInitialized(session)
                        val newApprovalState = when {
                            answer != null -> ToolApprovalState.Answered(answer)
                            approved -> ToolApprovalState.Approved
                            else -> ToolApprovalState.Denied(reason)
                        }

                        val updated = session.tryUpdate { it.withToolApproval(toolCallId, newApprovalState) }
                            ?: return@afterPreviousGeneration
                        session.flush()

                        // 决策回传服务端（2026-12-06 闭环）：服务端审批核还挂起在
                        // await_approval_decision——不回传它会一直等到超时（fail-closed
                        // 拒绝执行），本地重发的轮次也会在 lane 上排队。幂等（重复/
                        // 过期 → ok=false 不算异常），网络失败记日志不阻断本地继续。
                        runCatching {
                            val sid = withLoadedSession(conversationId, createIfMissing = false) {
                                it.state.value.config?.lyfclawSessionId
                            }
                            if (!sid.isNullOrBlank()) {
                                val ok = lyfclawChatService?.submitToolApproval(
                                    sessionId = sid,
                                    toolCallId = toolCallId,
                                    approved = approved,
                                    reason = reason,
                                )
                                if (ok != true) {
                                    Log.w(TAG, "tool-approval 回传未接受 toolCallId=$toolCallId（可能已决策/过期）")
                                }
                            }
                        }.onFailure {
                            Log.w(TAG, "tool-approval 回传失败（本地态已更新，继续本轮）: ${it.message}")
                        }

                        // 审批结果写回后，把这一轮重新交给后端继续；本地不再执行 Agent 循环
                        if (!updated.isAwaitingToolApproval) {
                            val conversation = session.state.value
                            val userContent = conversation.messageNodes
                                .lastOrNull { it.role == MessageRole.USER }
                                ?.currentMessage?.parts
                                ?: emptyList()
                            runLyfclawTurn(session, userContent)
                        }

                        _generationDoneFlow.emit(conversationId)
                    }
                } catch (e: Exception) {
                    reportFailure(session, e, R.string.error_title_tool_approval)
                }
            }

            session.setJob(job, cancelPrevious = false)
        }
    }

    private suspend fun finishInterruptedPendingTools(session: ConversationSession) {
        session.tryUpdate { it.cancelInterruptedTools() }
        session.flush()
    }

    /**
     * 解析发消息要用的 lyfclaw bot 标签。
     * 优先用已保存的；为空时向后端拉 bot 列表取第一个并落盘缓存。
     */
    private suspend fun resolveLyfclawBotLabel(): String {
        val saved = settingsStore.awaitLoaded().lyfclawBotLabel
        if (saved.isNotBlank()) return saved
        val bots = lyfclawChatService?.fetchBots().orEmpty()
        val label = bots.firstOrNull()?.label
            ?: throw IllegalStateException(context.getString(R.string.lyfclaw_no_available_bot))
        settingsStore.update { it.copy(lyfclawBotLabel = label) }
        return label
    }

    /**
     * 图片附件上传（12-08 direct-media）：Image part 的 Url（本地 content/file Uri 或
     * http）→ FilesManager 拷成 `files/uploads/` 下的真实 File → 上传 bot 工作区，
     * 返回绝对路径列表（供 [LyfclawChatRequest.images]）。
     *
     * http(s) 来源无需落盘重传——直接把 URL 交给服务端（省一次带宽）。
     */
    private suspend fun uploadLyfclawImages(
        botLabel: String,
        imageParts: List<me.rerere.ai.ui.UIMessagePart.Image>,
    ): List<String> = imageParts.map { part ->
        val url = part.url
        if (url.startsWith("http://") || url.startsWith("https://")) {
            url
        } else {
            val localUri = url.toUri()
            val file = filesManager.createChatFilesByContents(listOf(localUri)).firstOrNull()
                ?.let { java.io.File(it.toString()) }
                ?: throw IllegalStateException("Failed to copy image: $url")
            lyfclawChatService!!.uploadImage(botLabel, file)
        }
    }.takeIf { it.isNotEmpty() } ?: emptyList()

    /**
     * T7: lyfclaw 后端对话轮次。
     *
     * 把用户消息发到 lyfclaw /api/tenant/chat/direct/stream，解析 SSE 事件流，
     * 将回复文本增量更新到 session 的 assistant 消息中。
     * Agent 循环/工具执行/记忆管理全部由后端负责。
     */
    private suspend fun runLyfclawTurn(
        session: ConversationSession,
        userContent: List<me.rerere.ai.ui.UIMessagePart>,
    ): TurnResult {
        // 语音播报随轮次打断（2026-12-15）：新一轮开始即停播并清队列——
        // 用户已在对话，旧播报失义（此前连续消息叠播、永不打断）。
        voiceAnnouncementManager?.interruptForNewTurn()
        // 群会话：成员非空时走多 bot 串行编排路径（带发言人边界）
        val groupMembers = session.state.value.config?.groupMemberBotLabels.orEmpty()
        if (groupMembers.isNotEmpty()) {
            return runLyfclawGroupTurn(session, userContent, groupMembers)
        }

        val text = userContent.filterIsInstance<me.rerere.ai.ui.UIMessagePart.Text>().joinToString("") { it.text }
        // 图片附件（12-08 direct-media）：Image parts 先拷到临时文件上传 bot 工作区，
        // 拿绝对路径后经请求 images 字段交给服务端 native 内联。上传失败抛错（不静默丢弃）。
        val imageParts = userContent.filterIsInstance<me.rerere.ai.ui.UIMessagePart.Image>()
        // 后端会话键 = 稳定的 `dm-<uuid>`（首次生成并落 config，之后复用）。
        // 不能用会话「标题」：标题会随自动命名 / 用户改名变化，键变则历史裂开（见本次修复）。
        val convId = ensureLyfclawConversationId(session)

        try {
            // 解析可用的 bot 标签（后端要求 bot_label 归属当前用户）
            val botLabel = resolveLyfclawBotLabel()

            // 上传图片附件（content Uri → 临时文件 → 工作区路径）
            val imagePaths = if (imageParts.isEmpty()) null else uploadLyfclawImages(botLabel, imageParts)

            // 创建 assistant 消息占位
            val assistantId = Uuid.random()
            session.update {
                it.copy(
                    messageNodes = it.messageNodes + me.rerere.ai.ui.UIMessage(
                        id = assistantId,
                        role = MessageRole.ASSISTANT,
                        parts = listOf(me.rerere.ai.ui.UIMessagePart.Text("")),
                    ).toMessageNode(),
                )
            }

            // 幂等键 = outbox 幂等键（同键穿透服务端去重；无 outbox 行的旁路轮不带）
            val idemKey = outboxManager?.keyFor(session.id, userContent)
            val flow = lyfclawChatService!!.sendMessage(botLabel, text, convId, idempotencyKey = idemKey, images = imagePaths)
            val accumulatedText = StringBuilder()
            // node_update 是渲染的权威来源（含 reasoning/tool/text parts）。收到过它之后
            // 就不再拿 delta 拼正文，避免两条路径叠加重复。
            var lastNodeParts: List<UIMessagePart>? = null

            // 用给定 parts 覆盖末尾的 assistant 占位消息（流开始前已插入）
            fun renderParts(parts: List<UIMessagePart>) {
                session.tryUpdate { conv ->
                    val nodes = conv.messageNodes.toMutableList()
                    val lastNode = nodes.lastOrNull() ?: return@tryUpdate conv
                    val msgs = lastNode.messages.toMutableList()
                    val lastMsg = msgs.lastOrNull() ?: return@tryUpdate conv
                    if (lastMsg.role != MessageRole.ASSISTANT) return@tryUpdate conv
                    msgs[msgs.lastIndex] = lastMsg.copy(parts = parts)
                    nodes[nodes.lastIndex] = lastNode.copy(messages = msgs)
                    conv.copy(messageNodes = nodes)
                }
            }

            // M3 投影层：node parts 另行喂给 Projector 产出「活动摘要 + 卡片」快照到
            // session.projection（live 轮 UI 消费 headline，防高频工具走马灯）。
            // renderParts 主路径不动——投影流被清 null 时 UI 自动回退既有逐卡渲染
            //（回退开关语义：无需配置项，projection==null 即回退）。
            val projector = me.rerere.ai.ui.projection.ChatEventProjector(
                clock = { SystemClock.elapsedRealtime() },
            )
            fun publishProjection() {
                session.projection.value = projector.snapshot()
            }

            flow.collect { event ->
                when (event) {
                    is LyfclawSseEvent.Meta -> {
                        persistLyfclawSession(session, event.sessionId, event.conversationId)
                    }
                    is LyfclawSseEvent.Delta -> {
                        // 临时进度帧（转圈 / 当前步骤提示）可原地替换，不并入正文
                        if (!event.transient) {
                            accumulatedText.append(event.text)
                            // 尚未收到 node_update 时，退化为纯文本流式渲染
                            if (lastNodeParts == null) {
                                renderParts(listOf(UIMessagePart.Text(accumulatedText.toString())))
                            }
                        }
                        // 节律驱动：delta 帧高频到达，顺带推进 headline 状态机时钟
                        if (projector.tick()) publishProjection()
                    }
                    is LyfclawSseEvent.Tool -> {
                        // 工具进度由 node_update 承载（结构化 part），此处无需单独处理
                    }
                    is LyfclawSseEvent.NodeUpdate -> {
                        // agent 执行过程（推理 / 工具卡 / 正文）全部来自 node_update
                        val parts = mapLyfclawNodeParts(event.node)
                        if (parts.isNotEmpty()) {
                            lastNodeParts = parts
                            renderParts(parts)
                        }
                        // 未知 part type 观测（M3-e）：node 原始 parts 的 type 清单
                        val rawTypes = event.node?.get("messages")?.jsonArray
                            ?.flatMap { msg -> msg.jsonObject["parts"]?.jsonArray ?: emptyList() }
                            ?.mapNotNull { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull }
                            .orEmpty()
                        val diff = projector.ingestTurnParts(
                            turnId = event.nodeId,
                            parts = parts,
                            rawPartTypes = rawTypes,
                        )
                        if (diff.projectionChanged) publishProjection()
                    }
                    is LyfclawSseEvent.Done -> {
                        // 优先用最后一份 node parts；否则退回最终文本
                        val parts = lastNodeParts?.takeIf { it.isNotEmpty() }
                            ?: listOf(UIMessagePart.Text(
                                if (event.text.isNotBlank()) event.text else accumulatedText.toString()
                            ))
                        renderParts(parts)
                        // 轮结束：投影转终态收尾后清空（UI 回退既有的 ChainOfThought 渲染）
                        projector.endTurn()
                        // M3-e 观测：未知 part 类型计数（服务端新增 part type 的演进数据）
                        projector.unknownPartTypeCounts().takeIf { it.isNotEmpty() }?.let { counts ->
                            Log.i(TAG, "lyfclaw unknown part types this turn: $counts")
                        }
                        publishProjection()
                        session.projection.value = null
                        // 回复已渲染到本地，推进水位把它挡在订阅快照之外，防止重复并入
                        persistLyfclawSession(session, event.sessionId)
                        session.flush()
                        // 语音播报（12-08 direct-media）：开关开启时把最终正文交给后端
                        // TTS 合成并播放。失败静默跳过（不打断正常收尾）。
                        maybeSpeakLyfclawReply(
                            text = parts.filterIsInstance<UIMessagePart.Text>()
                                .joinToString("\n") { it.text }
                                .ifBlank { event.text },
                        )
                    }
                    is LyfclawSseEvent.Error -> {
                        reportFailure(session, Exception(event.message), R.string.error_title_send_message)
                        session.projection.value = null
                        return@collect
                    }
                    is LyfclawSseEvent.Cancelled -> {
                        session.projection.value = null
                        session.flush()
                        return@collect
                    }
                    is LyfclawSseEvent.Snapshot -> {
                        // 全量快照（当前阶段忽略）
                    }
                    is LyfclawSseEvent.Speaker -> {
                        // 群会话专属：1:1 直达流不会发发言人边界
                    }
                    is LyfclawSseEvent.Approval -> {
                        // 发送流内不下发审批事件（走订阅流通道），防御兼容
                    }
                    is LyfclawSseEvent.SessionUpdated -> Unit
                    is LyfclawSseEvent.Keepalive -> Unit // 心跳已用于流内断流归因，UI 无需渲染
                }
            }
            // lyfclaw 后端不跑本地工具审批，这一轮到此结束
            return TurnResult.Finished(awaitingApproval = false)
        } catch (e: Exception) {
            e.printStackTrace()
            // 异常路径同样清投影（防 live 头条残留阻塞 UI 回退）
            session.projection.value = null
            reportFailure(session, e, R.string.error_title_send_message)
            return TurnResult.Failed
        }
    }

    /**
     * T7 群会话：多 bot 串行编排轮次。
     *
     * 后端按成员顺序串行跑成员 bot，每个发言人前发一个 `speaker` 边界事件。这里为每个
     * speaker 插入一条独立的 assistant 节点（带 [SpeakerSnapshot]），其后到下一个 speaker
     * 之前的 delta/node_update/done 都渲染到该节点，从而每条回复各自归属发言人。
     *
     * 用户 @ 了部分成员 → 只它们回（[resolveGroupTargets]）；未 @ → 全员按顺序回。
     */
    private suspend fun runLyfclawGroupTurn(
        session: ConversationSession,
        userContent: List<UIMessagePart>,
        members: List<String>,
    ): TurnResult {
        val text = userContent.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }
        try {
            val groupConvId = ensureGroupConversationId(session)
            val targets = resolveGroupTargets(text, members)
            // 幂等键 = outbox 键（与 1:1 同一登记处；群服务端在编排入口整轮去重）
            val idemKey = outboxManager?.keyFor(session.id, userContent)
            val stream = lyfclawChatService!!.groupStream(members, targets, text, groupConvId, idempotencyKey = idemKey)

            // 当前发言人节点：Speaker 事件到达时切换；其后帧都渲染到该节点
            var currentSpeakerNodeId: Uuid? = null
            var lastNodeParts: List<UIMessagePart>? = null
            val accumulatedText = StringBuilder()

            // M3 投影层（群聊版）：Speaker 事件为轮边界——旧发言人 turn 冻结、新 turn
            // 带 speakerName。单发言人 Done 不清投影（后面可能还有下一位）；整轮
            // collect 结束 / 异常才清 null（UI 回退既有渲染）
            val projector = me.rerere.ai.ui.projection.ChatEventProjector(
                clock = { SystemClock.elapsedRealtime() },
            )
            var currentSpeakerName: String? = null
            fun publishProjection() {
                session.projection.value = projector.snapshot()
            }

            // 用给定 parts 覆盖指定节点的 assistant 消息
            fun renderInto(nodeId: Uuid, parts: List<UIMessagePart>) {
                session.tryUpdate { conv ->
                    val nodes = conv.messageNodes.toMutableList()
                    val idx = nodes.indexOfLast { it.id == nodeId }
                    if (idx < 0) return@tryUpdate conv
                    val node = nodes[idx]
                    val msgs = node.messages.toMutableList()
                    val lastMsg = msgs.lastOrNull() ?: return@tryUpdate conv
                    if (lastMsg.role != MessageRole.ASSISTANT) return@tryUpdate conv
                    msgs[msgs.lastIndex] = lastMsg.copy(parts = parts)
                    nodes[idx] = node.copy(messages = msgs)
                    conv.copy(messageNodes = nodes)
                }
            }

            stream.collect { event ->
                when (event) {
                    is LyfclawSseEvent.Speaker -> {
                        // 新发言人：插入独立 assistant 节点，后续帧渲染到它
                        val nodeId = Uuid.random()
                        currentSpeakerNodeId = nodeId
                        lastNodeParts = null
                        accumulatedText.setLength(0)
                        val name = event.displayName.ifBlank { resolveBotDisplayName(event.botLabel) }
                        currentSpeakerName = name
                        // M3：新发言人 = 新投影轮（末位 speaker 名标注 TurnRow）
                        projector.ingestTurnParts(
                            turnId = "speaker-$nodeId",
                            parts = emptyList(),
                            speakerName = name,
                        )
                        publishProjection()
                        session.update {
                            it.copy(
                                messageNodes = it.messageNodes + UIMessage(
                                    id = nodeId,
                                    role = MessageRole.ASSISTANT,
                                    parts = listOf(UIMessagePart.Text("")),
                                    speaker = SpeakerSnapshot(botLabel = event.botLabel, displayName = name),
                                ).toMessageNode(),
                            )
                        }
                    }
                    is LyfclawSseEvent.Meta -> {
                        persistLyfclawSession(session, event.sessionId, event.conversationId)
                    }
                    is LyfclawSseEvent.Delta -> {
                        val nodeId = currentSpeakerNodeId ?: return@collect
                        if (!event.transient) {
                            accumulatedText.append(event.text)
                            // 尚未收到 node_update 时退化为纯文本流式渲染
                            if (lastNodeParts == null) {
                                renderInto(nodeId, listOf(UIMessagePart.Text(accumulatedText.toString())))
                            }
                        }
                        // 节律驱动：delta 帧推进 headline 状态机时钟
                        if (projector.tick()) publishProjection()
                    }
                    is LyfclawSseEvent.Tool -> Unit
                    is LyfclawSseEvent.NodeUpdate -> {
                        val nodeId = currentSpeakerNodeId ?: return@collect
                        val parts = mapLyfclawNodeParts(event.node)
                        if (parts.isNotEmpty()) {
                            lastNodeParts = parts
                            renderInto(nodeId, parts)
                        }
                        val rawTypes = event.node?.get("messages")?.jsonArray
                            ?.flatMap { msg -> msg.jsonObject["parts"]?.jsonArray ?: emptyList() }
                            ?.mapNotNull { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull }
                            .orEmpty()
                        val diff = projector.ingestTurnParts(
                            turnId = "speaker-$nodeId",
                            parts = parts,
                            speakerName = currentSpeakerName,
                            rawPartTypes = rawTypes,
                        )
                        if (diff.projectionChanged) publishProjection()
                    }
                    is LyfclawSseEvent.Done -> {
                        currentSpeakerNodeId?.let { nodeId ->
                            val parts = lastNodeParts?.takeIf { it.isNotEmpty() }
                                ?: listOf(UIMessagePart.Text(
                                    if (event.text.isNotBlank()) event.text else accumulatedText.toString()
                                ))
                            renderInto(nodeId, parts)
                        }
                        // 单个发言人的 done 不清空当前节点：后面可能还有下一个 speaker
                        persistLyfclawSession(session, event.sessionId)
                    }
                    is LyfclawSseEvent.Error -> {
                        // 单个成员失败不中断其余：把错误写进该成员节点，继续收下一个 speaker
                        val nodeId = currentSpeakerNodeId
                        if (nodeId != null) {
                            renderInto(
                                nodeId,
                                listOf(
                                    UIMessagePart.Text(
                                        context.getString(R.string.lyfclaw_group_member_error, event.message)
                                    )
                                ),
                            )
                        } else {
                            addError(Exception(event.message), session.id, title = context.getString(R.string.error_title_send_message))
                        }
                    }
                    is LyfclawSseEvent.Cancelled -> Unit
                    is LyfclawSseEvent.Snapshot -> Unit
                    is LyfclawSseEvent.Approval -> Unit
                    is LyfclawSseEvent.SessionUpdated -> Unit
                    is LyfclawSseEvent.Keepalive -> Unit // 心跳无渲染语义，仅保活信号
                }
            }
            // 整轮编排结束：Final projection closure (the last speaker also enters wrap-up), then clear to null to fall back to rendering
            projector.endTurn()
            session.projection.value = null
            session.flush()
            return TurnResult.Finished(awaitingApproval = false)
        } catch (e: Exception) {
            e.printStackTrace()
            session.projection.value = null
            reportFailure(session, e, R.string.error_title_send_message)
            return TurnResult.Failed
        }
    }

    /**
     * 1:1 会话的后端裸 id（`dm-<uuid>`）：首次生成并写入 config，之后复用。
     *
     * 之前用会话「标题」当键（`title.ifBlank { null }`），标题一被自动命名 / 用户改名，
     * 后端 scoped 键 `bot:<bot_id>:conv:<键>` 就跟着变 ⇒ 历史裂开 / 会话串。改用一次性
     * 生成的稳定 id（与该 bot 的群会话键 `grp-<uuid>` 隔离、互不污染）。
     */
    private suspend fun ensureLyfclawConversationId(session: ConversationSession): String {
        val existing = session.state.value.config?.lyfclawConversationId
        if (!existing.isNullOrBlank()) return existing
        val generated = "dm-${Uuid.random()}"
        session.updateMetadata(
            transform = { conv ->
                val config = conv.config ?: return@updateMetadata conv
                conv.copy(config = config.copy(lyfclawConversationId = generated))
            },
            persist = conversationRepo::updateConversationConfig,
            expectedIncarnation = session.incarnation,
        )
        return generated
    }

    /**
     * 群会话的后端裸 id（`grp-<uuid>`）：首次生成并写入 config，之后复用。
     * 与 1:1 会话键隔离，故群内 transcript 不污染该 bot 的直达会话。
     */
    private suspend fun ensureGroupConversationId(session: ConversationSession): String {
        val existing = session.state.value.config?.lyfclawGroupConversationId
        if (!existing.isNullOrBlank()) return existing
        val generated = "grp-${Uuid.random()}"
        session.updateMetadata(
            transform = { conv ->
                val config = conv.config ?: return@updateMetadata conv
                conv.copy(config = config.copy(lyfclawGroupConversationId = generated))
            },
            persist = conversationRepo::updateConversationConfig,
            expectedIncarnation = session.incarnation,
        )
        return generated
    }

    /** label → displayName 缓存（TTL 兜底，2026-12-07 遗留 #8：此前只判 isEmpty 永不失效）。 */
    @Volatile
    private var botDisplayNameCache: Map<String, String> = emptyMap()

    @Volatile
    private var botsCache: List<me.rerere.rikkahub.service.LyfclawBot>? = null

    @Volatile
    private var botsCacheAt: Long = 0L

    /** fetchBots 的 TTL 缓存（5 分钟）：显示名 / botId 解析 / 群成员名共用一份拉取。 */
    private suspend fun cachedBots(): List<me.rerere.rikkahub.service.LyfclawBot> {
        val now = android.os.SystemClock.elapsedRealtime()
        botsCache?.takeIf { now - botsCacheAt < 5 * 60_000 }?.let { return it }
        return runCatching {
            lyfclawChatService?.fetchBots().orEmpty()
        }.getOrElse {
            botsCache ?: emptyList() // 拉失败回退旧缓存（即便过期），不再裸奔
        }.also {
            botsCache = it
            botsCacheAt = now
            botDisplayNameCache = it.associate { b -> (b.label) to (b.displayName ?: "").ifBlank { b.label } }
        }
    }

    private suspend fun resolveBotDisplayName(label: String): String {
        if (botDisplayNameCache.isEmpty()) cachedBots()
        return botDisplayNameCache[label] ?: label
    }

    /**
     * 从用户文本里解析本轮要发言的成员（@提及）。让后端只跑这些目标；
     * 未 @ 任何成员 → 返回空表，后端按「全员依次回」处理。
     */
    private suspend fun resolveGroupTargets(text: String, members: List<String>): List<String> {
        return members.filter { label ->
            val name = resolveBotDisplayName(label)
            text.contains("@$name") || text.contains("@$label")
        }
    }

    /**
     * 把 lyfclaw 的 `node_update` 快照里的 assistant 消息 parts 映射成本地 [UIMessagePart]。
     *
     * 后端 node 结构：`{ messages: [ { role, parts: [...] } ] }`，
     * parts 的 `type` 为 text / reasoning / tool，tool 的 output 又是嵌套的 parts 数组。
     *
     * 实时 node_update 单条 assistant 时 [LyfclawNodeAggregate] 无损直通；若服务端
     * 未来在一条 node 里 flush 多条 assistant（幂等回放帧同快照形状），同样聚成一条
     * ——实时与回放口径统一（2026-12-13 刷屏修复）。
     */
    private fun mapLyfclawNodeParts(node: JsonObject?): List<UIMessagePart> {
        val candidates = LyfclawNodeAggregate.candidates(
            node,
            mapPart = ::mapLyfclawPart,
            parseEpoch = { raw ->
                // 实时帧不要求 createdAt（缺省 0.0 即可通过聚合器），聚合结果不受影响
                parseEpochSeconds(raw) ?: 0.0
            },
            isMeaningful = { true },
            nodeSource = NodeSource.REALTIME,
        )
        return candidates.lastOrNull { it.message.role == MessageRole.ASSISTANT }?.message?.parts
            ?: emptyList()
    }

    private fun mapLyfclawPart(part: JsonObject): UIMessagePart? =
        when (part["type"]?.jsonPrimitive?.contentOrNull) {
            "text" -> UIMessagePart.Text(
                text = part["text"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            // 用户消息里的图片 part（12-08 direct-media）：回显用户发的图（http/data URL
            // 直接渲染；本地工作区路径在移动端无服务端 URL 可映射，跳过不猜）。
            // 出站 send_file/send_image 的图片也是 image part：必须和白名单里的媒体一样
            // 走 mediaPartUrl（rel 优先），否则快照历史重建会退回旧 LAN 绝对 URL 死链
            // （2026-12-13 Android 实测：更新客户端后图片历史全部不可见）。
            "image" -> mediaPartUrl(part)?.let { UIMessagePart.Image(url = it) }
            // 出站媒体 part（12-10-direct-media）：send_file / send_image 在 direct 上
            // 以 image/video/document/audio 下发，URL 指向签名下载链接；
            // 有 rel（相对路径）时优先拼自身 base（隧道 / IP 漂移不死链）。
            "video" -> mediaPartUrl(part)?.let { UIMessagePart.Video(url = it) }
            "audio" -> mediaPartUrl(part)?.let { UIMessagePart.Audio(url = it) }
            "document" -> mediaPartUrl(part)?.let { url ->
                    UIMessagePart.Document(
                        url = url,
                        fileName = part["fileName"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                            ?: url.substringAfterLast('/').substringBefore('?').ifBlank { "文件" },
                        mime = part["mime"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                            ?: "application/octet-stream",
                    )
                }
            "reasoning" -> UIMessagePart.Reasoning(
                reasoning = part["reasoning"]?.jsonPrimitive?.contentOrNull ?: "",
                finishedAt = part.parseInstant("finishedAt"),
            )
            "tool" -> UIMessagePart.Tool(
                toolCallId = part["toolCallId"]?.jsonPrimitive?.contentOrNull ?: "",
                toolName = part["toolName"]?.jsonPrimitive?.contentOrNull ?: "",
                input = part["input"]?.jsonPrimitive?.contentOrNull ?: "",
                output = (part["output"]?.jsonArray ?: emptyList())
                    .mapNotNull { out -> (out as? JsonObject)?.let(::mapLyfclawPart) },
                approvalState = mapLyfclawApproval(part["approvalState"]?.jsonPrimitive?.contentOrNull),
                metadata = part["metadata"] as? JsonObject,
                // 服务端状态（running/ok/failed/interrupted）——失败在步骤卡直接标红，
                // 不再靠 output 文本判别（2026-12-06 任务链三端对齐）
                status = part["status"]?.jsonPrimitive?.contentOrNull ?: ToolPartStatus.OK,
            )
            else -> null
        }

    /** 客户端可渲染/可下载的媒体 URL：http(s) 或 data URL（本地路径不猜）。 */
    private fun String.isRenderableMediaUrl(): Boolean =
        startsWith("http://") || startsWith("https://") || startsWith("data:")

    /**
     * 媒体 part 的最终渲染 URL：优先 `rel`（相对下载路径）拼自身 lyfclaw base。
     * 服务端签发的绝对 `url` 可能指向 LAN IP / 旧主机名——adb reverse、IP 漂移、
     * HTTPS 反代场景下全是死链；`rel` 与聊天接口同源，聊天可达则媒体必可达
     * （2026-12-13 服务端事故）。rel 存在但 base 缺失时回落绝对 url。
     */
    private fun mediaPartUrl(part: JsonObject): String? {
        val rel = part["rel"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("/") }
        if (rel != null) {
            val rawBase = settingsStore.settingsFlow.value.lyfclawBaseUrl
            if (rawBase.isNotBlank()) {
                val base = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(rawBase)
                if (base.isNotBlank()) return "$base$rel"
            }
        }
        return part["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isRenderableMediaUrl() }
    }

    private fun JsonObject.parseInstant(key: String): Instant? =
        this[key]?.jsonPrimitive?.contentOrNull?.let { raw ->
            runCatching { Instant.parse(raw) }.getOrNull()
        }

    private fun mapLyfclawApproval(state: String?): ToolApprovalState = when (state) {
        "pending" -> ToolApprovalState.Pending
        "approved" -> ToolApprovalState.Approved
        "denied" -> ToolApprovalState.Denied()
        else -> ToolApprovalState.Auto
    }

    // ---- lyfclaw 实时推送（订阅后端会话流）----

    /**
     * Bot 级常驻 SSE 订阅。一条连接收该 bot 下所有会话的定时任务推送。
     * 收到 push 事件后通过 [onPushEvent] 回调让调用方分发。
     */
    suspend fun subscribeBotPush(
        botLabel: String,
        isAppInForeground: () -> Boolean,
        onPushEvent: (BotPushEvent) -> Unit,
    ) {
        val svc = lyfclawChatService ?: return
        // 外层收口循环（2026-12-07 遗留 #6）：服务端正常关流（collect 完成、无异常）
        // 不再静默死掉——退避后重建订阅；认证失败（401/403）唯一退出条件。
        while (currentCoroutineContext().isActive) {
            try {
                svc.subscribeBot(botLabel)
                    .retryWhen(lyfclawSseRetry(TAG, "bot 推送"))
                    .collect { obj ->
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return@collect
                        if (type == "push") {
                            onPushEvent(
                                BotPushEvent(
                                    type = type,
                                    sessionId = obj["session_id"]?.jsonPrimitive?.contentOrNull,
                                    conversationId = obj["conversation_id"]?.jsonPrimitive?.contentOrNull,
                                ),
                            )
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LyfclawSseAuthException) {
                // 认证失败：停止订阅，由 token 刷新/用户重登后再开
                Log.w(TAG, "lyfclaw bot 推送认证失败，停止订阅 bot=$botLabel: ${e.message}")
                return
            } catch (e: Exception) {
                Log.w(TAG, "lyfclaw bot 推送订阅异常: ${e.message}")
            }
            // 正常完成或重试达上限：满退避再试（认证失败已 return）
            Log.w(TAG, "lyfclaw bot 推送订阅结束，30s 后重建 bot=$botLabel")
            delay(30_000)
        }
    }

    /**
     * 按 lyfclawConversationId 查找本地会话 ID。
     */
    suspend fun findConversationByLyfclawId(lyfclawConvId: String): kotlin.uuid.Uuid? {
        return withContext(Dispatchers.IO) {
            conversationRepo.getConversationsWithLyfclawSession()
                .mapNotNull { row ->
                    val config = runCatching {
                        me.rerere.rikkahub.utils.JsonInstant.decodeFromString<
                            me.rerere.rikkahub.data.model.ConversationConfig
                        >(row.config)
                    }.getOrNull() ?: return@mapNotNull null
                    if (config.lyfclawConversationId == lyfclawConvId) {
                        runCatching { kotlin.uuid.Uuid.parse(row.id) }.getOrNull()
                    } else null
                }
                .firstOrNull()
        }
    }

    // ---- 服务端 → 本地历史同步（rikka 看不到历史根因，2026-11-07）----
    //
    // 客户端此前的同步是**只增**的：`doMergeLyfclawMessages` 只把 `createdAt > 水位` 的
    // assistant 消息追加进「本地已存在」的会话，水位又在每次 Meta/Done 被推到客户端当前时刻
    // ⇒ 服务端 backlog 永远被过滤掉。现在改为：打开某个 bot 的对话时，把该 bot 在后端的
    // **所有直聊会话**按时间合并进这一个对话窗口（见 [syncLyfclawBotHistory]）。

    /**
     * App 启动时把服务端上「本地还没有」的直聊会话导入本地（归入「lyfclaw 历史」文件夹）。
     *
     * 只导入当前配置 bot 的 `conv:` 直聊会话（`bot:<botId>:conv:<cid>` 或补归属后的裸键孤儿）；
     * 已有本地会话（按 scoped 会话键去重）跳过；解析不到 bot_id / 拉不到快照一律跳过，不猜。
     */
    /**
     * 把该 bot 在后端的**所有直聊会话历史**合并进当前对话——每个 bot 只有一个对话窗口。
     *
     * 后端同一 bot 可能残留多条会话（历史遗留的每次新建、定时任务会话等），这里把它们按
     * `createdAt` 排序合并进这一个对话窗口。服务端的历史是权威，但快照可能滞后于刚在本机产生的
     * 回复，因此**保留服务端没有的本地消息**（按 role + 文本签名去重），避免把最新回复冲掉。
     * 首次登录进入的固定窗口还没落库也能导入（不依赖数据库行）；有在途生成时本轮跳过。
     *
     * 按需拉取（2026-12-14）：`listSessions` 摘要里的指纹（updated_at + message_count +
     * turn_count）跟上次缓存一致时会话没变，直接用缓存的快照原文，只有变了的会话才重新拉
     * ——每次进页从「N 次全量快照」降到「1 次 list + 0~少数冷会话」。缓存条目带过滤规则
     * 版本（[LYFCLAW_FILTER_VERSION]），服务端 user-visible 过滤规则升级后版本不一致即失效。
     * [force] = true 绕过缓存全量重拉（分支切换 / rev 跳号后的显式回拉用）。
     */
    suspend fun syncLyfclawBotHistory(
        conversationId: Uuid,
        botLabel: String,
        force: Boolean = false,
    ): Boolean {
        val svc = lyfclawChatService ?: return false
        val settings = settingsStore.awaitLoaded()
        if (!settings.isLyfclawLoggedIn || botLabel.isBlank()) return false
        val botId = resolveLyfclawBotId(conversationId, botLabel) ?: run {
            Log.w(TAG, "syncLyfclawBotHistory: 解析不到 bot_id（bot_label=$botLabel），跳过")
            return false
        }
        val summaries = runCatching { svc.listSessions(botId, limit = 200) }.getOrElse { e ->
            Log.w(TAG, "syncLyfclawBotHistory: listSessions failed: ${e.message}")
            return false
        }
        if (summaries.isEmpty()) return false

        // 群会话不合并 1:1 历史（群用独立的 grp 键，transcript 不同）。
        // 首次登录进入的固定窗口还没落库，所以优先读内存会话、取不到再看数据库。
        val groupConfig = runCatching {
            withLoadedSession(conversationId, createIfMissing = false) { it.state.value.config }
        }.getOrNull()
            ?: withContext(Dispatchers.IO) { conversationRepo.getConversationById(conversationId)?.config }
        if (!groupConfig?.groupMemberBotLabels.isNullOrEmpty()) return false

        // 快照缓存（可用时）：指纹一致 → 直接用缓存 JSON，不再发 SSE 快照请求。
        val cacheDao = lyfclawSnapshotCacheDao
        val cachedBySession: Map<String, me.rerere.rikkahub.data.db.entity.LyfclawSnapshotCacheEntity> =
            if (cacheDao == null || force) {
                emptyMap()
            } else {
                summaries.associate { s ->
                    s.id to runCatching {
                        withContext(Dispatchers.IO) { cacheDao.get(s.id) }
                    }.getOrNull()
                }.filterValues { it != null }.mapValues { it.value!! }
            }
        var cacheHits = 0

        // 每个 bot 的会话数可能不少，逐个串行拉快照会让首屏等太久：限并发拉取。
        val perSession = coroutineScope {
            val gate = Semaphore(8)
            summaries.map { s ->
                async(Dispatchers.IO) {
                    if (!isImportableLyfclawConversation(s.id, botId)) return@async emptyList()
                    gate.withPermit {
                        cachedBySession[s.id]?.takeIf { cached ->
                            cached.filterVersion == LYFCLAW_FILTER_VERSION &&
                                cached.updatedAt == s.updatedAt &&
                                cached.messageCount == s.messageCount &&
                                cached.turnCount == s.turnCount
                        }?.let { cached ->
                            cacheHits++
                            return@withPermit parseCachedSnapshot(cached.snapshotJson)
                        }
                        val payload = loadLyfclawSnapshot(s.id) ?: return@withPermit emptyList()
                        if (cacheDao != null) {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    cacheDao.upsert(
                                        me.rerere.rikkahub.data.db.entity.LyfclawSnapshotCacheEntity(
                                            sessionId = s.id,
                                            botId = botId,
                                            updatedAt = s.updatedAt ?: 0.0,
                                            messageCount = s.messageCount ?: 0,
                                            turnCount = s.turnCount ?: 0,
                                            filterVersion = LYFCLAW_FILTER_VERSION,
                                            snapshotJson = payload.toString(),
                                        ),
                                    )
                                }
                            }.onFailure { e ->
                                Log.w(TAG, "syncLyfclawBotHistory: 缓存写入失败（${s.id}）: ${e.message}")
                            }
                        }
                        collectSnapshotMessages(payload)
                    }
                }
            }.awaitAll()
        }
        // 跨会话去重 + 稳定排序（同秒按 sessionId + 原序号），再合成时间线。
        val merged = perSession.flatMapIndexed { idx, list ->
            val sid = summaries[idx].id
            list.mapIndexed { i, cand ->
                SessionMessage(
                    sessionId = sid,
                    index = i,
                    epoch = cand.epoch,
                    message = cand.message,
                    identity = cand.identity,
                )
            }
        }
        val timeline0 = LyfclawHistoryDedup.dedupAndSort(
            merged,
            textOf = ::lyfclawMessageText,
            mediaSigOf = ::lyfclawMediaSignature,
            log = { Log.i(TAG, "syncLyfclawBotHistory: $it") },
        )
        // 稳定 key（P1，openclaw-android-render-research）：身份派生 id——同一条消息
        // 跨多次全量导入 node.id 不变，LazyColumn(key=node.id) 不再整列重组/丢滚动位置。
        val timeline = timeline0.map { it.withStableId() }
        if (timeline.size != merged.size) {
            Log.i(TAG, "syncLyfclawBotHistory: 跨会话去重 ${merged.size - timeline.size} 条（原 ${merged.size}）")
        }
        if (cacheHits > 0) {
            Log.i(TAG, "syncLyfclawBotHistory: 命中缓存 $cacheHits/${summaries.size} 会话（force=$force）")
        }
        if (merged.isEmpty()) {
            Log.w(TAG, "syncLyfclawBotHistory: 快照全空（会话数=${summaries.size}），视为失败待重试")
            return false
        }
        val watermark = epochStr(timeline.maxOf { it.epoch })

        // 全量导入会整段替换 messageNodes，必须与增量合并的「读-判-写」互斥：
        // 否则 merge 基于导入前的快照算出的 toAdd，会在导入落定后再追加一遍（重复）。
        // 锁序与 mergeLyfclawMessages 一致：mergeLock → session.writeMutex。
        val mergeLock = lyfclawMergeLocks.computeIfAbsent(conversationId) { Mutex() }
        return mergeLock.withLock {
            withLoadedSession<Boolean>(conversationId, createIfMissing = false) { session ->
                if (session.getJob()?.isActive == true) {
                    // 生成中本轮跳过：返回 false 让调用方重试；完成事件的对账（
                    // scheduleLyfclawReconcile）也会在生成结束后补一次。
                    Log.i(TAG, "syncLyfclawBotHistory: 生成中，跳过本轮导入（待完成后对账）")
                    return@withLoadedSession false
                }
                val changed = session.updateMetadata(
                    transform = { conv ->
                        // 新会话（首次登录直接进来）还没 bindConfig，config 为空也要能导入历史
                        val bound = if (conv.config == null) conv.bindConfig(settings) else conv
                        val cfg = bound.config ?: return@updateMetadata conv
                        // 服务端快照可能滞后于刚在本机产生的回复：服务端里没有本地最后一条
                        // assistant 回复时，把本地尾段（最后一条用户消息起）补回去，其余以服务端为准。
                        // 服务端缺媒体的旧轮次补回本地媒体（见 lyfclawCarryLocalMedia）。
                        val serverMessages = lyfclawCarryLocalMedia(timeline.map { it.message }, bound)
                        val serverNodes = serverMessages.map { it.toMessageNode() }
                        val nodesToApply = if (lyfclawNeedsLocalTail(bound, serverMessages)) {
                            serverNodes + lyfclawLocalTailNodes(bound, serverMessages)
                        } else {
                            serverNodes
                        }
                        bound.copy(
                            messageNodes = nodesToApply,
                            config = cfg.copy(
                                lyfclawHistoryImported = true,
                                lyfclawSyncedAt = maxEpoch(cfg.lyfclawSyncedAt, watermark),
                            ),
                        )
                    },
                    persist = { conv ->
                        // 还没落库的新会话保持「首次发送才 insert」的语义：历史已在内存里，
                        // flush 时会随会话一起写入，这里对不存在的行不做 UPDATE。
                        if (session.existsInDatabase) conversationRepo.updateConversation(conv)
                    },
                    expectedIncarnation = session.incarnation,
                )
                // 首次登录进入的固定窗口还没落库：导入的历史要立刻落库，
                // 否则用户没发消息就退出 App，下次进来历史又空了。
                if (changed && !session.existsInDatabase && session.state.value.messageNodes.isNotEmpty()) {
                    session.flush()
                }
                true
            }
        }
    }

    /**
     * 切换服务端会话活跃分支（客户端分支 UI，2026-12-07 Top2）。
     *
     * 切换成功后服务端 bump `rev`，常驻订阅流（[subscribeLyfclawPush]）会因 rev 跳号
     * 自动触发全量回拉；这里再显式回拉一次兜底（订阅断线 / rev 未过闸时依然生效）。
     * 分支数据源（列表 + 当前活跃）见 [listLyfclawBranches]。
     */
    suspend fun switchLyfclawBranch(conversationId: Uuid, branchId: String): Boolean {
        val svc = lyfclawChatService ?: return false
        val sessionId = runCatching {
            withLoadedSession(conversationId, createIfMissing = false) {
                it.state.value.config?.lyfclawSessionId
            }
        }.getOrNull() ?: return false
        if (sessionId.isNullOrBlank()) return false
        runCatching { svc.switchBranch(sessionId, branchId) }
            .onFailure { e -> Log.w(TAG, "switchLyfclawBranch failed: ${e.message}") }
            .getOrElse { return false }
        // 全量回拉：本地窗口立即对齐新分支链（不等订阅流跳号）。
        // force：分支切换只 bump rev、不动 message_count/updated_at，指纹不变，
        // 按需缓存会误命中旧分支的快照，必须绕过。
        runCatching { syncLyfclawBotHistory(conversationId, resolveLyfclawBotLabel(), force = true) }
            .onFailure { Log.w(TAG, "switchLyfclawBranch 回拉失败: ${it.message}") }
        return true
    }

    /**
     * 服务端会话分支列表（客户端分支 UI 数据源）。
     *
     * ⚠ 口径：返回的是**服务端当前活跃会话**（`lyfclawSessionId`）的分支；本地窗口合并
     * 多个会话历史时不代表全部。空表 / 拉取失败 → 空表（UI 按单分支隐藏入口）。
     */
    suspend fun listLyfclawBranches(conversationId: Uuid): List<LyfclawBranch> {
        val svc = lyfclawChatService ?: return emptyList()
        val sessionId = runCatching {
            withLoadedSession(conversationId, createIfMissing = false) {
                it.state.value.config?.lyfclawSessionId
            }
        }.getOrNull() ?: return emptyList()
        if (sessionId.isNullOrBlank()) return emptyList()
        return runCatching { svc.listBranches(sessionId) }.getOrElse { e ->
            Log.w(TAG, "listLyfclawBranches failed: ${e.message}")
            emptyList()
        }
    }

    /**
     * 解析当前配置 bot 的运行时 bot_id：先按 label 向后端要（label→id 的唯一可信映射，
     * 避免多 bot 时从别处会话里猜到错误 id），后端不可达 / 没给 bot_id 时再退回本对话已存的
     * scoped 会话键（`bot:<botId>:conv:<cid>`）。
     */
    private suspend fun resolveLyfclawBotId(conversationId: Uuid, botLabel: String): String? {
        val fromServer = cachedBots().firstOrNull { it.label == botLabel }?.botId
            ?.takeIf { it.isNotBlank() }
        if (fromServer != null) return fromServer
        val stored = withContext(Dispatchers.IO) {
            conversationRepo.getConversationById(conversationId)?.config?.lyfclawSessionId
        } ?: return null
        if (!stored.startsWith("bot:")) return null
        return stored.substringAfter("bot:").substringBefore(":").takeIf { it.isNotBlank() }
    }

    private fun lyfclawMessageText(msg: UIMessage): String =
        msg.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }.trim()

    /** 消息是否有可渲染内容：空正文的占位行（runner 逐迭代 flush 出来的空 assistant 行）不算。 */
    private fun lyfclawPartsMeaningful(parts: List<UIMessagePart>): Boolean = parts.any { part ->
        when (part) {
            is UIMessagePart.Text -> part.text.isNotBlank()
            else -> true
        }
    }

    /** 媒体 part 的稳定签名（type + url），用于同一媒体经 node_update/snapshot 多路送达时去重。 */
    private fun lyfclawMediaSignature(parts: List<UIMessagePart>): String =
        LyfclawMergeText.mediaSignature(parts)

    /** 媒体 part 判定（与 [mapLyfclawPart] 可渲染类型集合一致）。 */
    private fun isLyfclawMediaPart(part: UIMessagePart): Boolean =
        part is UIMessagePart.Image || part is UIMessagePart.Video ||
            part is UIMessagePart.Audio || part is UIMessagePart.Document

    /**
     * 服务端快照重建历史时保留本地已有的媒体 part（2026-12-13 Android 实测）：
     * 媒体落库上线前的轮次服务端 `media_parts` 为空，sync 整段替换会把本地媒体冲掉
     * ——按 assistant + 规范化正文匹配同一条消息，把本地媒体补回正文之前。
     * 服务端已有媒体 / 正文为空拿不到稳定匹配键时不动（不猜）。
     */
    private fun lyfclawCarryLocalMedia(
        serverMessages: List<UIMessage>,
        conv: Conversation,
    ): List<UIMessage> {
        val localByText = conv.messageNodes
            .flatMap { it.messages }
            .asSequence()
            .filter { it.role == MessageRole.ASSISTANT }
            .mapNotNull { msg ->
                val media = msg.parts.filter(::isLyfclawMediaPart)
                val text = normalizeMergeText(lyfclawMessageText(msg))
                if (media.isEmpty() || text.isEmpty()) null else text to media
            }
            .toMap()
        if (localByText.isEmpty()) return serverMessages
        return serverMessages.map { msg ->
            if (msg.role != MessageRole.ASSISTANT || msg.parts.any(::isLyfclawMediaPart)) {
                return@map msg
            }
            val media = localByText[normalizeMergeText(lyfclawMessageText(msg))]
                ?: return@map msg
            msg.copy(parts = media + msg.parts)
        }
    }

    /**
     * 服务端快照里是否已经包含本地最后一条 assistant 回复。
     * 没有包含 = 快照滞后（刚在本机产生的回复还没落服务端），此时不能整段替换。
     *
     * 比对必须走 [normalizeMergeText] + [isSameLyfclawText] 的**统一口径**：
     * 出站文本带时间前置（`⏱ HH:MM | 耗时`）而落库文本不带，原先用精确集合成员判定
     * 恒为 false ⇒ 每次 sync 都追加一遍本地尾段，回复与工具卡逐轮累积。
     */
    private fun lyfclawNeedsLocalTail(conv: Conversation, serverMessages: List<UIMessage>): Boolean {
        val serverAssistantTexts = serverMessages
            .filter { it.role == MessageRole.ASSISTANT }
            .map { normalizeMergeText(lyfclawMessageText(it)) }
            .filter { it.isNotEmpty() }
        val localLastAssistantText = conv.messageNodes
            .flatMap { it.messages }
            .filter { it.role == MessageRole.ASSISTANT }
            .map { normalizeMergeText(lyfclawMessageText(it)) }
            .lastOrNull { it.isNotEmpty() }
            ?: return false
        return serverAssistantTexts.none { isSameLyfclawText(it, localLastAssistantText) }
    }

    /** 本地尾段（最后一条用户消息起）补回服务端历史；服务端已有的同文本消息不重复追加。 */
    private fun lyfclawLocalTailNodes(
        conv: Conversation,
        serverMessages: List<UIMessage>,
    ): List<MessageNode> {
        val nodes = conv.messageNodes
        val lastUserIdx = nodes.indexOfLast { node -> node.messages.any { it.role == MessageRole.USER } }
        if (lastUserIdx < 0) return emptyList()
        val seen = serverMessages.map { normalizeMergeText(lyfclawMessageText(it)) }
            .filter { it.isNotEmpty() }.toMutableList()
        // 空文本消息（纯工具卡）按 role + toolCallId 结构签名去重。
        // 原先 `if (text.isEmpty()) return@filter true` 无条件保留 ⇒ 每次 sync 都追加一份，
        // 实测单个节点累积到 8 条空卡。
        val seenToolSigs = serverMessages
            .filter { lyfclawMessageText(it).isEmpty() }
            .map(::lyfclawToolSignature)
            .filter { it.isNotEmpty() }
            .toMutableSet()
        return nodes.drop(lastUserIdx).mapNotNull { node ->
            val kept = node.messages.filter { msg ->
                val text = normalizeMergeText(lyfclawMessageText(msg))
                if (text.isEmpty()) {
                    val sig = lyfclawToolSignature(msg)
                    // 拿不到工具 id 的空消息无法区分，保留（宁可多留，不误删真实内容）
                    if (sig.isEmpty()) return@filter true
                    return@filter seenToolSigs.add(sig)
                }
                val idx = seen.indexOfFirst { isSameLyfclawText(it, text) }
                if (idx >= 0) {
                    seen.removeAt(idx)
                    false
                } else {
                    // 本地尾段内部同样去重，避免同一条回复被补回多次
                    seen.add(text)
                    true
                }
            }
            if (kept.isEmpty()) null else node.copy(messages = kept)
        }
    }

    /** 一次性拉取某会话的全量快照（SSE 首帧），拉不到 → null。 */
    private suspend fun loadLyfclawSnapshot(sessionId: String): JsonObject? {
        val svc = lyfclawChatService ?: return null
        val first = withTimeoutOrNull(15_000) {
            runCatching { svc.subscribeSession(sessionId, source = "backfill").first() }.getOrNull()
        } ?: return null
        return (first as? LyfclawSseEvent.Snapshot)?.payload
    }

    /**
     * 服务端 user-visible 过滤规则的客户端版本标记。规则变化（如内部前缀清单增删、
     * node 聚合口径调整）时 +1：所有缓存条目自动失效，强制重拉一次。
     * v1 对应 2026-12-14 的 `user_visible_only` 行过滤 + 客户端 node 聚合两层。
     */
    companion object {
        private const val LYFCLAW_FILTER_VERSION = 1

        /** SSE 订阅统一重连上限（`lyfclawSseRetry`），触顶后交外层收口循环兜底。 */
        private const val SSE_RETRY_MAX = 10L
    }

    /** 缓存的快照 JSON 原文 → 消息列表；解析失败（不应当发生）视为空并丢弃缓存条目。 */
    private fun parseCachedSnapshot(json: String): List<LyfclawCandidate> {
        val payload = runCatching {
            me.rerere.rikkahub.utils.JsonInstant.parseToJsonElement(json) as? JsonObject
        }.getOrNull()
        if (payload == null) {
            Log.w(TAG, "parseCachedSnapshot: 缓存 JSON 解析失败，走重拉")
            return emptyList()
        }
        return collectSnapshotMessages(payload)
    }

    /** 是否属于「当前配置 bot 的直聊会话」：`bot:<botId>:conv:*` 或裸键孤儿；排除 `:user:`/`:external:`。 */
    private fun isImportableLyfclawConversation(sessionId: String, botId: String): Boolean {
        val id = sessionId.trim()
        if (id.isEmpty()) return false
        if (":" !in id) return true  // 裸键孤儿（补归属后的定时任务历史）
        return id.startsWith("bot:$botId:conv:")
    }

    /**
     * 全量快照 → (createdAt 秒, [UIMessage]) 列表：node 级聚合（2026-12-13 历史回拉
     * 刷屏修复）——node 内所有 assistant 行聚成**一条**（tool → media → 终稿 text），
     * 与实时 node_update 形状一致；不再逐条拆分（原先一轮 3 迭代回拉成 4-5 条独立
     * 气泡：bash 卡、send_file 卡、最终回复各自裸露）。
     */
    private fun collectSnapshotMessages(payload: JsonObject?): List<LyfclawCandidate> {
        val nodes = payload?.get("conversation")?.jsonObject?.get("messageNodes")?.jsonArray
            ?: return emptyList()
        return nodes.flatMap { el ->
            LyfclawNodeAggregate.candidates(
                el as? JsonObject,
                mapPart = ::mapLyfclawPart,
                parseEpoch = ::parseEpochSeconds,
                isMeaningful = ::lyfclawPartsMeaningful,
                log = { Log.w(TAG, "snapshot: $it") },
                nodeSource = NodeSource.SNAPSHOT,
            )
        }
    }

    /**
     * App 启动时扫描所有有 lyfclawSessionId 的会话，逐个拉取 snapshot 检查积压消息。
     */
    suspend fun checkAllPendingMessages(
        isAppInForeground: () -> Boolean,
        onNewMessage: (conversationId: kotlin.uuid.Uuid, preview: String) -> Unit,
    ) {
        val configRows = withContext(Dispatchers.IO) {
            conversationRepo.getConversationsWithLyfclawSession()
        }
        for (row in configRows) {
            val convId = runCatching { kotlin.uuid.Uuid.parse(row.id) }.getOrNull() ?: continue
            val config = runCatching {
                me.rerere.rikkahub.utils.JsonInstant.decodeFromString<
                    me.rerere.rikkahub.data.model.ConversationConfig
                >(row.config)
            }.getOrNull() ?: continue
            val sid = config.lyfclawSessionId ?: continue

            appScope.launch {
                fetchAndMergePendingMessages(
                    conversationId = convId,
                    sessionId = sid,
                    isAppInForeground = isAppInForeground,
                    onNewMessage = { preview -> onNewMessage(convId, preview) },
                )
            }
        }
    }

    /**
     * 一次性拉取会话 snapshot，检测并 merge 积压消息。
     *
     * 用于 App 启动时补检进程被杀期间后端落库的定时任务消息。
     * 连接 SSE → 收到首帧 snapshot → merge → 立即断开。
     */
    suspend fun fetchAndMergePendingMessages(
        conversationId: Uuid,
        sessionId: String,
        isAppInForeground: () -> Boolean,
        onNewMessage: (String) -> Unit,
    ) {
        val svc = lyfclawChatService ?: return
        try {
            // SSE 首帧是全量 snapshot，取到后立即断开
            val firstEvent = withTimeoutOrNull(15_000) {
                svc.subscribeSession(sessionId, source = "backfill").first()
            } ?: return

            when (firstEvent) {
                is LyfclawSseEvent.Snapshot -> {
                    // 历史只取 assistant 再增量并（snapshotAssistantCandidates）会漏掉
                    // user 问题（2026-12-19 用户实测：装 3.1.7 后后台同步完成的窗口
                    // 「只有回答没有问题」）——App 启动积压检查这条路径不经过聊天页的
                    // syncLyfclawBotHistory 全量导入，user 从未被补回。改为与发送完成
                    // 对账（scheduleLyfclawReconcile）同一条路径：全量归位 user+assistant
                    // 并统一去重，不再各自维护一份「只并谁」的口径。
                    scheduleLyfclawReconcile(conversationId)

                    // 通知预览仍按 assistant 候选判断「是否有积压」（水位推进了 = 有新回复）。
                    val candidates = snapshotAssistantCandidates(firstEvent.payload)
                    if (candidates.isEmpty()) return

                    // 记录 merge 前的水位，merge 后比较是否有新增
                    val watermarkBefore = withLoadedSession(conversationId, createIfMissing = false) {
                        it.state.value.config?.lyfclawSyncedAt
                    }
                    mergeLyfclawMessages(conversationId, candidates)

                    // 检查 merge 后是否有新消息（水位推进了 = 有积压被补入）
                    val watermarkAfter = withLoadedSession(conversationId, createIfMissing = false) {
                        it.state.value.config?.lyfclawSyncedAt
                    }
                    if (watermarkAfter != null && watermarkAfter != watermarkBefore) {
                        // 取最新一条消息的预览
                        val newest = candidates.maxByOrNull { it.epoch }
                        if (newest != null) {
                            val preview = newest.message.parts
                                .filterIsInstance<me.rerere.ai.ui.UIMessagePart.Text>()
                                .joinToString("") { part -> part.text }
                                .take(100)
                            if (preview.isNotBlank()) {
                                onNewMessage(preview)
                            }
                        }
                    }
                }
                else -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetchAndMergePendingMessages failed for $conversationId: ${e.message}")
        }
    }

    /**
     * 后台常驻订阅：由 [LyfclawPushManager][me.rerere.rikkahub.service.LyfclawPushManager] 在
     * AppScope 中调用，不依赖 viewModelScope，进程存活期间持续收推送。
     *
     * 已知 [sessionId]，无需轮询等待。与 [subscribeLyfclawPush] 共享 [applyLyfclawPush] /
     * [mergeLyfclawMessages]，基于 [ConversationConfig.lyfclawSyncedAt] 高水位去重，多路订阅幂等安全。
     * 收到 [LyfclawSseEvent.Done] 且 App 在后台时，通过 [AppEventBus] 发出通知事件。
     */
    suspend fun subscribeLyfclawPushInBackground(
        conversationId: Uuid,
        sessionId: String,
        isAppInForeground: () -> Boolean,
    ) {
        val svc = lyfclawChatService ?: return
        try {
            svc.subscribeSession(sessionId, source = "background")
                .retryWhen(lyfclawSseRetry(TAG, "后台推送"))
                .collect { event ->
                    applyLyfclawPush(conversationId, event)
                    if (event is LyfclawSseEvent.Done && !isAppInForeground()) {
                        val preview = event.text.take(100)
                        if (preview.isNotBlank()) {
                            appEventBus.tryEmit(
                                AppEvent.LyfclawPushReceived(
                                    conversationId = conversationId,
                                    senderName = settingsStore.settingsFlow.value.lyfclawBotLabel.ifBlank { "lyfclaw" },
                                    contentPreview = preview,
                                )
                            )
                        }
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "lyfclaw 后台推送订阅异常: ${e.message}")
        }
    }

    /**
     * 常驻订阅 lyfclaw 会话流（`GET /api/tenant/sessions/{session_id}/stream`），把定时任务等
     * 后端主动投递的结果**实时**并入本地会话。
     *
     * 仅在聊天页打开期间运行：由 [ChatVM] 在 `viewModelScope` 中启动，页面关闭随作用域取消。
     * 会话键优先取本窗口的直聊 dm 键（[resolveLyfclawSubscribeKey]），历史遗留的
     * [ConversationConfig.lyfclawSessionId]（grp 群键 / 定时任务键）兜底；
     * 尚未拿到时轮询等待，拿到后按断线退避自动重连（后端连接自带 keepalive）。
     */
    suspend fun subscribeLyfclawPush(conversationId: Uuid) {
        val svc = lyfclawChatService ?: return
        while (currentCoroutineContext().isActive) {
            val sessionId = resolveLyfclawSubscribeKey(conversationId)
            if (sessionId.isNullOrBlank()) {
                // 会话键还没落库（通常是本机首次发消息前）：稍后再看
                delay(2_000)
                continue
            }
            try {
                svc.subscribeSession(sessionId, source = "page")
                    .retryWhen(lyfclawSseRetry(TAG, "推送"))
                    .collect { event -> applyLyfclawPush(conversationId, event) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LyfclawSseAuthException) {
                Log.w(TAG, "lyfclaw 推送认证失败，停止订阅: ${e.message}")
                return
            } catch (e: Exception) {
                Log.w(TAG, "lyfclaw 推送订阅异常: ${e.message}")
                delay(2_000)
            }
        }
    }

    private fun reconnectDelayMillis(attempt: Long): Long =
        minOf(30_000L, 1_000L * (1L shl attempt.toInt().coerceAtMost(5)))

    /**
     * lyfclaw SSE 订阅流统一重连策略（bot 推送 / 后台会话流 / 页面会话流原本三处
     * 重复实现，且认证失败判定靠 `message.contains("401")` 文本匹配——订阅路径
     * OkHttp 对非 2xx 回调 onFailure(t=null)，t 经 [withContext] 链根本进不了
     * retryWhen，文本匹配从未命中过）。
     *
     * - 认证失败（[isLyfclawAuthFailure]：`LyfclawApiError` 401/403 或
     *   [SseConnectException] code 401/403）：抛 [LyfclawSseAuthException] 穿透，
     *   调用方 catch 后停止订阅（token 刷新 / 用户重登后再开）；
     * - 其余异常：指数退避（[reconnectDelayMillis]）重连，上限 [SSE_RETRY_MAX]；
     *   return false 让流正常完成，由外层收口循环兜底重建（bot 推送 30s / 页面 2s）。
     */
    private fun lyfclawSseRetry(
        tag: String,
        label: String,
    ): suspend kotlinx.coroutines.flow.FlowCollector<*>.(cause: Throwable, attempt: Long) -> Boolean =
        { cause, attempt ->
            when {
                cause is CancellationException -> false
                cause.isLyfclawAuthFailure() ->
                    throw LyfclawSseAuthException("lyfclaw $label 订阅认证失败（${cause.message}）")
                attempt >= SSE_RETRY_MAX -> {
                    Log.w(tag, "lyfclaw $label 重连达上限 ($SSE_RETRY_MAX)，本轮放弃")
                    false
                }
                else -> {
                    Log.w(tag, "lyfclaw $label 订阅断开 ($attempt/$SSE_RETRY_MAX)，准备重连: ${cause.message}")
                    delay(reconnectDelayMillis(attempt))
                    true
                }
            }
        }

    /**
     * 常驻订阅的会话键：本窗口的直聊 dm 键（`bot:<botId>:conv:<dm-cid>`）优先，
     * 历史遗留的 [ConversationConfig.lyfclawSessionId]（可能是 grp 群键 / 定时任务键）兜底。
     *
     * 背景（2026-12-13 安卓端历史缺失）：lyfclawSessionId 一旦被旧 grp 键占据，
     * 常驻流自我强化（grp 流的 Meta 又把 grp 键写回），实时帧/订阅快照永远订在
     * 与本窗口聊天内容（`lyfclawConversationId`）无关的会话上——发送瞬间之外的内容
     * 全部丢失。dm 键与发送路径（[ensureLyfclawConversationId]）同源，未发送过的
     * 新窗口回落旧字段（兼容）。
     */
    private suspend fun resolveLyfclawSubscribeKey(conversationId: Uuid): String? {
        val botLabel = settingsStore.settingsFlow.value.lyfclawBotLabel
        val dmKey = runCatching {
            withLoadedSession(conversationId, createIfMissing = false) {
                val cfg = it.state.value.config
                val dmCid = cfg?.lyfclawConversationId?.takeIf { c -> c.isNotBlank() }
                dmCid?.let { _ -> resolveLyfclawBotId(conversationId, botLabel) }
                    ?.takeIf { id -> !id.isBlank() }
                    ?.let { id -> "bot:$id:conv:$dmCid" }
            }
        }.getOrNull()
        if (!dmKey.isNullOrBlank()) return dmKey
        return runCatching {
            withLoadedSession(conversationId, createIfMissing = false) {
                it.state.value.config?.lyfclawSessionId
            }
        }.getOrNull()
    }

    /** 每个订阅流的最近修订号（session_id → rev）；跳号 ⇒ 全量回拉而非补洞。 */
    private val lastSessionRev = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * 修订号跳号检测（语义见 [detectRevGap]）：返回 true = 本次跳号（丢帧/服务端重置）。
     */
    private fun noteSessionRev(sessionId: String, rev: Long): Boolean {
        if (sessionId.isBlank()) return false
        val lastSeen = lastSessionRev[sessionId] ?: 0L
        val (updated, jumped) = detectRevGap(lastSeen, rev)
        if (updated != lastSeen) lastSessionRev[sessionId] = updated
        return jumped
    }

    private suspend fun applyLyfclawPush(conversationId: Uuid, event: LyfclawSseEvent) {
        when (event) {
            is LyfclawSseEvent.Snapshot -> {
                val sid = event.sessionIdIfPresent()
                val rev = event.revIfPresent()
                val jumped = sid?.let { noteSessionRev(it, rev) } == true
                if (jumped) {
                    // 跳号：全量回拉对齐（不再信任增量合并的完整性）。force 绕过缓存：
                    // 跳号常由分支切换等「不动消息计数」的变更触发，指纹不变会误命中。
                    Log.w(TAG, "lyfclaw rev 跳号（$sid rev=$rev），触发全量回拉")
                    runCatching { syncLyfclawBotHistory(conversationId, resolveLyfclawBotLabel(), force = true) }
                        .onFailure { Log.w(TAG, "rev 跳号回拉失败: ${it.message}") }
                    return
                }
                mergeLyfclawMessages(conversationId, snapshotAssistantCandidates(event.payload))
                // 轮末服务端会推全量快照（None 信号）；增量只并 assistant，完成后
                // 用权威对账把本轮 user 问题与顺序补齐（debounce 合并连续触发）。
                scheduleLyfclawReconcile(conversationId)
            }
            is LyfclawSseEvent.NodeUpdate ->
                mergeLyfclawMessages(conversationId, nodeAssistantCandidates(event.node))
            is LyfclawSseEvent.Meta ->
                // 只推水位，不覆写 lyfclawSessionId：常驻流可能订在历史遗留的
                // grp/任务键上，覆写会把错误键钉死在 config 里（2026-12-13 事故）；
                // 会话键的权威写入点是发送流 Meta（runLyfclawTurn）。
                withLoadedSession(conversationId, createIfMissing = false) {
                    persistLyfclawPushWatermark(it)
                }
            is LyfclawSseEvent.Done -> {
                withLoadedSession(conversationId, createIfMissing = false) {
                    persistLyfclawPushWatermark(it)
                }
                scheduleLyfclawReconcile(conversationId)
            }
            is LyfclawSseEvent.Approval ->
                applyRemoteApprovalEvent(conversationId, event)
            is LyfclawSseEvent.SessionUpdated ->
                applyRemoteUpdate(conversationId, event)
            else -> Unit
        }
    }

    /**
     * 会话级增量信号消费（服务端 P2 增量化）：
     * - rev 连续（或 0/首见）→ 零动作（增量帧的目的就是省掉每信号的全量重算）；
     * - 跳号 ≥2 / 回退 → 拉全量快照合并（与 [detectRevGap] 同一判定，兜住
     *   「增量化后不再有 None 全量信号」的恢复路径）。
     */
    private suspend fun applyRemoteUpdate(conversationId: Uuid, event: LyfclawSseEvent.SessionUpdated) {
        val sid = event.sessionId.takeIf { it.isNotBlank() } ?: return
        val jumped = noteSessionRev(sid, event.rev)
        if (!jumped) return
        Log.w(TAG, "lyfclaw session_updated 跳号（$sid rev=${event.rev}），拉全量快照对齐")
        runCatching {
            val payload = loadLyfclawSnapshot(sid)
            if (payload != null) {
                mergeLyfclawMessages(conversationId, snapshotAssistantCandidates(payload))
            }
        }.onFailure { Log.w(TAG, "session_updated 跳号对齐失败: ${it.message}") }
    }


    /**
     * 服务端审批事件落地（订阅流桥）：
     * - `request` → 把对应 toolCallId 的 tool part 标 Pending（卡片上出现批准/拒绝按钮）；
     *   本地没有该 toolCallId（跨端决策/别端发的轮次）→ 追加一个待审 Tool part 到
     *   末尾 assistant 节点，使其在 UI 可见可决。
     * - `decided|expired` → 决策已在他端落地：本地撤 Pending（标 Auto），让轮次恢复。
     */
    private suspend fun applyRemoteApprovalEvent(conversationId: Uuid, event: LyfclawSseEvent.Approval) {
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            val updated = session.tryUpdate { conv ->
                when (event.kind) {
                    "request" -> {
                        val ids = conv.currentMessages.flatMap { it.getTools() }.map { it.toolCallId }.toSet()
                        if (event.toolCallId in ids) {
                            conv.withToolApproval(event.toolCallId, ToolApprovalState.Pending)
                        } else {
                            // 别端轮次产生的审批：末节点 assistant 追加可见的待审 tool part
                            val part = UIMessagePart.Tool(
                                toolCallId = event.toolCallId,
                                toolName = event.toolName,
                                input = "",
                                approvalState = ToolApprovalState.Pending,
                            )
                            val nodes = conv.messageNodes.toMutableList()
                            val last = nodes.lastOrNull() ?: return@tryUpdate null
                            val msgs = last.messages.toMutableList()
                            val idx = msgs.indexOfLast { it.role == MessageRole.ASSISTANT }
                            if (idx < 0) return@tryUpdate null
                            msgs[idx] = msgs[idx].copy(
                                parts = msgs[idx].parts +
                                    UIMessagePart.Text(
                                        context.getString(R.string.lyfclaw_approval_pending_prefix, event.toolName, event.summary)
                                    ) + part,
                            )
                            nodes[nodes.lastIndex] = last.copy(messages = msgs)
                            conv.copy(messageNodes = nodes)
                        }
                    }
                    "decided", "expired" -> {
                        // 他端已决策：本地清 Pending（未决按钮撤掉；结果由后续 node_update/snapshot 补）
                        conv.withToolApproval(event.toolCallId, ToolApprovalState.Auto)
                    }
                    else -> null
                }
            }
            if (updated != null) session.flush()
        }
    }


    /**
     * 把 scoped 会话键写入 [ConversationConfig]，并把同步水位推进到当前时刻。
     *
     * 水位只增不减；推进它可确保「刚在本机发出的回复」不会被订阅快照重复并入。
     */
    private suspend fun persistLyfclawSession(session: ConversationSession, sessionId: String?, conversationId: String? = null) {
        val incarnation = session.incarnation
        val now = nowEpochStr()
        val prevSessionId = session.state.value.config?.lyfclawSessionId
        session.updateMetadata(
            transform = { conv ->
                val config = conv.config ?: return@updateMetadata conv
                conv.copy(config = config.copy(
                    lyfclawSessionId = sessionId ?: config.lyfclawSessionId,
                    lyfclawSyncedAt = maxEpoch(config.lyfclawSyncedAt, now),
                    lyfclawConversationId = conversationId ?: config.lyfclawConversationId,
                ))
            },
            persist = conversationRepo::updateConversationConfig,
            expectedIncarnation = incarnation,
        )
        // 通知后台推送管理器：sessionId 变更时及时更新订阅
        val newSessionId = sessionId ?: prevSessionId
        if (newSessionId != null && newSessionId != prevSessionId) {
            lazyPushManager?.value?.onSessionIdUpdated(session.state.value.id, newSessionId)
        }
    }

    /** 常驻推送流的水位推进（不改会话键：防 grp 遗留键自我强化，见 applyLyfclawPush）。 */
    private suspend fun persistLyfclawPushWatermark(session: ConversationSession) {
        val incarnation = session.incarnation
        val now = nowEpochStr()
        session.updateMetadata(
            transform = { conv ->
                val config = conv.config ?: return@updateMetadata conv
                conv.copy(config = config.copy(lyfclawSyncedAt = maxEpoch(config.lyfclawSyncedAt, now)))
            },
            persist = conversationRepo::updateConversationConfig,
            expectedIncarnation = incarnation,
        )
    }

    /**
     * 把后端推送里的 assistant 消息按**高水位**并入本地会话。
     *
     * 两端消息 id 体系不一致（后端 `msg_assistant_<n>` / `node_<sid>_<seq>`，本地 Uuid），
     * 因此只并入 `createdAt` 比 [ConversationConfig.lyfclawSyncedAt] 更新的 assistant 消息，
     * 并入后把水位推进到其中的最大值。
     *
     * - 首次（无水位）：用 snapshot 中最早的 assistant createdAt 校准水位。
     *   如果 snapshot 中有消息比本地最后一条 assistant 消息更新，则追加它们
     *   （覆盖离线期间积压的定时任务消息场景）。
     * - 生成中：把候选暂存到 pending 队列，等生成结束后自动重试合并，
     *   避免覆盖在途内容的同时不让推送丢失。
     * - 未落库的新会话无可并入，直接跳过。
     * - 多路并发：前台/后台订阅与积压回拉可能同时收到同一帧，整个
     *   「读水位 → 去重判定 → 追加」按会话串行（[lyfclawMergeLocks]），
     *   后一次合并一定基于前一次落定后的最新状态做判定。
     */
    private suspend fun mergeLyfclawMessages(
        conversationId: Uuid,
        candidates: List<LyfclawCandidate>,
    ) {
        if (candidates.isEmpty()) return
        val mergeLock = lyfclawMergeLocks.computeIfAbsent(conversationId) { Mutex() }
        mergeLock.withLock {
            withLoadedSession(conversationId, createIfMissing = false) { session ->
                if (!session.existsInDatabase) return@withLoadedSession
                // 生成中：暂存候选，生成结束后重试
                if (session.getJob()?.isActive == true) {
                    session.pendingLyfclawMerge.addAll(candidates)
                    session.generationJob.value?.invokeOnCompletion {
                        appScope.launch {
                            val pending = session.drainPendingLyfclawMerge()
                            if (pending.isNotEmpty()) {
                                mergeLyfclawMessages(conversationId, pending)
                            }
                        }
                    }
                    return@withLoadedSession
                }
                doMergeLyfclawMessages(conversationId, session, candidates)
            }
        }
    }

    /**
     * 按会话的合并串行锁。竞态背景：doMerge 的水位/尾段文本判定发生在
     * session.writeMutex **之外**，两路订阅并发合并同一帧时会基于同一份旧快照
     * 各自通过判定、各追加一次同一条回复。此锁把「读-判-写」整段串行化；
     * 锁序固定为 mergeLock → session.writeMutex，无反向嵌套，不会死锁。
     * 生成结束后的 pending 重试走新协程重新拿锁，不与持锁者互等。
     */
    private val lyfclawMergeLocks = java.util.concurrent.ConcurrentHashMap<Uuid, Mutex>()

    /** 每个会话一个待执行的完成对账任务（同会话的连续触发合并成一次）。 */
    private val lyfclawReconcileJobs = java.util.concurrent.ConcurrentHashMap<Uuid, Job>()

    /** 对账执行期间又收到完成信号：本轮结束后补跑一次（防漏掉最新轮次）。 */
    private val lyfclawReconcileQueued = java.util.concurrent.ConcurrentHashMap.newKeySet<Uuid>()

    /**
     * 轮次完成后的**权威对账**：用全量导入重建窗口（user + assistant）。
     *
     * 背景（2026-12-18）：增量通路（node_update / snapshot / session_updated）只并
     * assistant，跨端轮次的 user 问题只有全量导入才会进窗口；生成中导入被跳过时窗口
     * 会长期只剩答案。完成信号（Done / 轮末全量快照）后按会话 debounce 调一次
     * [syncLyfclawBotHistory]：指纹缓存保证未变会话不重拉，完成轮 `updated_at` /
     * `turn_count` 必变，只重拉本轮会话即可把问题、顺序与重复一并归位。
     *
     * 生成中跳过（返回 false）时挂到 [ConversationSession.generationJob] 完成后再补。
     */
    private fun scheduleLyfclawReconcile(conversationId: Uuid) {
        if (lyfclawReconcileJobs[conversationId]?.isActive == true) {
            // 已有对账在跑：记一个尾随触发，正在跑的那次可能已抓完快照。
            lyfclawReconcileQueued.add(conversationId)
            return
        }
        val job = appScope.launch(start = CoroutineStart.LAZY) {
            val self = currentCoroutineContext()[Job]
            try {
                delay(LYFCLAW_RECONCILE_DEBOUNCE_MS)
                val botLabel = runCatching { resolveLyfclawBotLabel() }.getOrNull()
                if (botLabel.isNullOrBlank()) return@launch
                val ok = runCatching {
                    syncLyfclawBotHistory(conversationId, botLabel)
                }.onFailure {
                    Log.w(TAG, "lyfclaw 完成对账失败: ${it.message}")
                }.getOrDefault(false)
                if (!ok) {
                    // 生成中跳过 / 会话暂不可加载：本轮结束后再补一次。
                    val generation = runCatching {
                        withLoadedSession(conversationId, createIfMissing = false) { it.getJob() }
                    }.getOrNull()
                    if (generation?.isActive == true) {
                        generation.invokeOnCompletion {
                            // 回调发生时本对账任务已结束，不能再用 self.isActive 判定。
                            scheduleLyfclawReconcile(conversationId)
                        }
                    }
                }
            } finally {
                if (self != null) lyfclawReconcileJobs.remove(conversationId, self)
                if (lyfclawReconcileQueued.remove(conversationId)) {
                    scheduleLyfclawReconcile(conversationId)
                }
            }
        }
        lyfclawReconcileJobs[conversationId] = job
        job.start()
    }

    private suspend fun doMergeLyfclawMessages(
        conversationId: Uuid,
        session: ConversationSession,
        candidates: List<LyfclawCandidate>,
    ) {
        val incarnation = session.incarnation
        // 水位统一用「Unix 秒（Double）」，候选键也是 Unix 秒。**绝不按字符串比较**：
        // 后端 createdAt 是 Unix 秒串（"1794037360.28"），本地是 ISO8601（"2026-11-07T…Z"），
        // 混比会因首字符 '1'<'2' 把「后端更旧」误判成真，导致历史一条都并不进来。
        val snapshot = session.state.value
        val watermark = parseEpochSeconds(snapshot.config?.lyfclawSyncedAt)
        // 同一回复可能同时由 node_update / snapshot / Bot 推送送达，时间戳还可能不同；
        // 文本/媒体相同即视为同一消息，先做批内去重。
        val seenBatch = HashSet<String>()
        // 身份 upsert（任务 rikka-identity-dedup S4）：**身份相等才判同一**；
        // 身份不同（或缺失）走内容签名回退。12-18/12-19 两次「误删 user 提问」
        // 事故的根因就是内容签名在「连问两遍」「跨会话副本」场景吞真实消息。
        val seenIdentity = HashSet<LyfclawMessageIdentity>()
        val deduped = candidates
            .filter { (_, msg) -> lyfclawPartsMeaningful(msg.parts) }
            .sortedBy { it.epoch }
            .filter { (epoch, msg, identity) ->
                if (identity != null && !seenIdentity.add(identity)) return@filter false
                val text = normalizeMergeText(lyfclawMessageText(msg))
                val toolIds = msg.parts.filterIsInstance<UIMessagePart.Tool>()
                    .joinToString(",") { it.toolCallId }
                val mediaSig = lyfclawMediaSignature(msg.parts)
                val sig = when {
                    text.isNotEmpty() -> "${msg.role}|$text|$toolIds|$mediaSig"
                    mediaSig.isNotEmpty() -> "${msg.role}|$mediaSig|$toolIds"
                    else -> "${epochStr(epoch)}|${msg.role}|$toolIds"
                }
                seenBatch.add(sig)
            }
        // runner 会把同一轮写成多条 assistant 行（逐迭代段 + 一条完整累积行：
        // 652/653 ⊂ 661、662/663 ⊂ 664）。逐条追加会把视频和正文拆成多条气泡；
        // 这里丢掉被同批更长正文完全覆盖的**纯文本**候选（带媒体/工具的行保留，
        // 媒体重复由上面的签名与尾段媒体比对兜住）。
        val collapsed = deduped.filterNot { (_, msg, identity) ->
            // 身份不同绝不互相覆盖（"Equal text is not message identity"）——只有
            // **同身份**的续写中间态段才允许被更长终稿吞；无身份退回内容包含判定。
            if (identity != null) return@filterNot false
            val text = normalizeMergeText(lyfclawMessageText(msg))
            if (text.isEmpty() || msg.parts.any { it !is UIMessagePart.Text }) return@filterNot false
            deduped.any { (_, other) ->
                other !== msg && run {
                    val otherText = normalizeMergeText(lyfclawMessageText(other))
                    otherText.length > text.length && otherText.contains(text)
                }
            }
        }
        if (collapsed.isEmpty()) return
        val newest = collapsed.maxOf { it.epoch }
        // 当前 user 轮次之后的 assistant 消息：后续 Snapshot / node_update 再送同一回复时
        // 不得重复追加。node_update 每帧重新生成 createdAt，时间水位挡不住，必须按内容判重：
        // 工具 id / 正文 / 推理 / 媒体任一重叠即视为同一节点（见 LyfclawMergeText.isDuplicateOf）。
        val tailMessages = lyfclawTailAssistantMessages(snapshot)
        fun isDuplicateOfTail(msg: UIMessage): Boolean =
            tailMessages.any { tail -> LyfclawMergeText.isDuplicateOf(msg, tail) }
        if (watermark == null) {
            // 首次校准：检查 snapshot 中是否有比本地更新的消息
            val localLastAssistantTs = localLastAssistantCreatedAt(session)
            if (localLastAssistantTs != null) {
                val toAdd = collapsed
                    .filter { it.epoch > localLastAssistantTs && !isDuplicateOfTail(it.message) }
                    .sortedBy { it.epoch }
                    .map { it.withStableId() }
                val targetWatermark = epochStr(maxOf(newest, localLastAssistantTs))
                session.updateMetadata(
                    transform = { conv ->
                        val config = conv.config ?: return@updateMetadata conv
                        // 水位只增不减：并发路径（发送 Meta / 推送 Done）可能已把水位
                        // 推到更晚，锁外读到的旧值不能覆盖锁内的现值。
                        val nextWatermark = maxEpoch(config.lyfclawSyncedAt, targetWatermark)
                            ?: targetWatermark
                        if (toAdd.isEmpty()) {
                            conv.copy(config = config.copy(lyfclawSyncedAt = nextWatermark))
                        } else {
                            conv.copy(
                                messageNodes = conv.messageNodes + toAdd.map { it.message.toMessageNode() },
                                config = config.copy(lyfclawSyncedAt = nextWatermark),
                            )
                        }
                    },
                    persist = if (toAdd.isNotEmpty())
                        conversationRepo::updateConversation
                    else conversationRepo::updateConversationConfig,
                    expectedIncarnation = incarnation,
                )
            } else {
                // 无本地 assistant 消息：只校准水位
                val targetWatermark = epochStr(newest)
                session.updateMetadata(
                    transform = { conv ->
                        val config = conv.config ?: return@updateMetadata conv
                        val nextWatermark = maxEpoch(config.lyfclawSyncedAt, targetWatermark)
                            ?: targetWatermark
                        conv.copy(config = config.copy(lyfclawSyncedAt = nextWatermark))
                    },
                    persist = conversationRepo::updateConversationConfig,
                    expectedIncarnation = incarnation,
                )
            }
            return
        }
        val toAdd = collapsed
            .filter { it.epoch > watermark && !isDuplicateOfTail(it.message) }
            .sortedBy { it.epoch }
            .map { it.withStableId() }
        if (toAdd.isEmpty()) {
            // 全部是重复帧：不追加，但水位仍按服务端时间推进，避免每次 Snapshot 重扫。
            // 同样必须在 transform 内基于最新值取 max，防止并发写入被锁外旧值写低。
            val targetWatermark = epochStr(newest)
            session.updateMetadata(
                transform = { conv ->
                    val config = conv.config ?: return@updateMetadata conv
                    val nextWatermark = maxEpoch(config.lyfclawSyncedAt, targetWatermark)
                        ?: targetWatermark
                    if (nextWatermark == config.lyfclawSyncedAt) {
                        conv
                    } else {
                        conv.copy(config = config.copy(lyfclawSyncedAt = nextWatermark))
                    }
                },
                persist = conversationRepo::updateConversationConfig,
                expectedIncarnation = incarnation,
            )
            return
        }
        val targetWatermark = epochStr(newest)
        session.updateMetadata(
            transform = { conv ->
                val config = conv.config ?: return@updateMetadata conv
                val nextWatermark = maxEpoch(config.lyfclawSyncedAt, targetWatermark)
                    ?: targetWatermark
                conv.copy(
                    messageNodes = conv.messageNodes + toAdd.map { it.message.toMessageNode() },
                    config = config.copy(lyfclawSyncedAt = nextWatermark),
                )
            },
            persist = conversationRepo::updateConversation,
            expectedIncarnation = incarnation,
        )
    }

    /**
     * 本地会话中最后一条 assistant 消息的 createdAt（Unix 秒，Double），
     * 用于首次水位校准时判断是否需要追加离线积压消息。
     */
    private fun localLastAssistantCreatedAt(session: ConversationSession): Double? {
        return session.state.value.messageNodes
            .flatMap { it.messages }
            .filter { it.role == MessageRole.ASSISTANT }
            // 与 LyfclawNodeAggregate.epochToInstant 对称：createdAt 现按本地时区生成，
            // 逆转换必须同口径（此前两者都写死 UTC 恰好对称；只改一侧会偏 8 小时）
            .maxOfOrNull { it.createdAt._toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds() / 1000.0 }
    }

    /** 当前 user 轮次之后的 assistant 消息（尾段），用于合并去重。 */
    private fun lyfclawTailAssistantMessages(conv: Conversation): List<UIMessage> {
        val nodes = conv.messageNodes
        val lastUserIdx = nodes.indexOfLast { node -> node.messages.any { it.role == MessageRole.USER } }
        val start = if (lastUserIdx >= 0) lastUserIdx + 1 else 0
        return (start until nodes.size)
            .flatMap { nodes[it].messages }
            .filter { it.role == MessageRole.ASSISTANT }
    }

    // 归一化与同一性判定的**单一实现**在 LyfclawMergeText（纯函数，可 JVM 单测）。
    // 这里只做委托，禁止在此另写一份口径 —— 口径分裂正是 2026-12-10 重复累积事故的根因。
    private fun normalizeMergeText(text: String): String = LyfclawMergeText.normalize(text)

    private fun isSameLyfclawText(a: String, b: String): Boolean = LyfclawMergeText.isSame(a, b)

    private fun lyfclawToolSignature(msg: UIMessage): String = LyfclawMergeText.toolSignature(msg)

    /** 从全量快照 payload（`conversation.messageNodes[]`）里收集 assistant 消息候选。 */
    private fun snapshotAssistantCandidates(payload: JsonObject?): List<LyfclawCandidate> {
        return collectSnapshotMessages(payload).filter { it.message.role == MessageRole.ASSISTANT }
    }

    /**
     * 从一个节点（`{ messages: [...] }`）里收集候选：user 直出、assistant 按 node 级
     * 聚合（一轮一条，见 [LyfclawNodeAggregate]）。实时 node_update 本就单条 assistant
     * （形状不变形）；订阅流回放的 node（幂等回放帧）与服务端快照同形，同样受益。
     */
    private fun nodeAssistantCandidates(node: JsonObject?): List<LyfclawCandidate> {
        return LyfclawNodeAggregate.candidates(
            node,
            mapPart = ::mapLyfclawPart,
            parseEpoch = ::parseEpochSeconds,
            isMeaningful = ::lyfclawPartsMeaningful,
            nodeSource = NodeSource.REALTIME,
        ).filter { it.message.role == MessageRole.ASSISTANT }
    }

    /** 当前 UTC 时刻的 Unix 秒字符串（与后端 `createdAt` 同形，可比）。 */
    private fun nowEpochStr(): String =
        epochStr(Clock.System.now().toEpochMilliseconds() / 1000.0)

    /** Unix 秒（Double）→ 定点字符串（6 位小数，避免科学计数法，字典序与数值序一致）。 */
    private fun epochStr(seconds: Double): String = String.format(Locale.US, "%.6f", seconds)

    /**
     * 把来源不一的时间串解析成 Unix 秒（Double）：
     * 既认后端 `createdAt` 的 Unix 秒串（"1794037360.281821"），也认历史水位里残留的 ISO8601。
     * 解析不了 → `null`。
     */
    private fun parseEpochSeconds(raw: String?): Double? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        s.toDoubleOrNull()?.let { return it }
        return runCatching {
            kotlinx.datetime.Instant.parse(s).toEpochMilliseconds() / 1000.0
        }.getOrNull()
    }

    /** 两个水位串（可空 / 可为旧 ISO 格式）取较大者，返回定点的 Unix 秒串。 */
    private fun maxEpoch(a: String?, b: String?): String? {
        val av = parseEpochSeconds(a)
        val bv = parseEpochSeconds(b)
        return when {
            av == null -> b
            bv == null -> a
            else -> epochStr(maxOf(av, bv))
        }
    }

    // ---- 生成标题 ----

    suspend fun generateTitle(
        conversationId: Uuid,
        force: Boolean = false
    ): Unit = withContext(Dispatchers.IO) {
        withLoadedSession<Unit>(conversationId) { session ->
            val incarnation = session.incarnation
            val conversation = session.state.value
            if (!force && conversation.title.isNotBlank()) return@withLoadedSession
            // 群名由成员/用户维护，别被首条消息摘要覆盖（手动 force 仍可重新生成）
            if (!force && conversation.config?.groupMemberBotLabels.orEmpty().isNotEmpty()) {
                return@withLoadedSession
            }

            val settings = settingsStore.awaitLoaded()
            // 关掉自动生成后只跳过对话结束时的自动调用，手动重新生成照常执行
            if (!force && !settings.enableAutoTitle) return@withLoadedSession

            runCatching {
                // 瘦客户端不再持有本地快速模型：标题取第一条用户消息的摘要
                val title = conversation.currentMessages
                    .firstOrNull { it.role == MessageRole.USER }
                    ?.toText()
                    ?.take(20)
                    ?.trim()
                    ?.ifBlank { null }
                    ?: "新聊天"
                // 只写标题这一列：这时可能已经在生成下一轮，不能把还没生成完的内容一起落库。
                // 生成期间会话被删除的话不写入
                session.updateMetadata(
                    transform = { it.copy(title = title) },
                    persist = { conversationRepo.updateTitle(conversationId, title) },
                    expectedIncarnation = incarnation,
                )
            }.onFailure {
                it.printStackTrace()
                addError(
                    error = it,
                    conversationId = conversationId,
                    title = context.getString(R.string.error_title_generate_title),
                    solution = ChatErrorSolution.CheckFastModelSettings,
                )
            }
        }
    }

    // ---- 压缩对话历史 ----
    //
    // 上下文压缩依赖本地模型请求，瘦客户端已不再持有该能力；后端负责会话上下文治理，
    // 因此这里不再提供本地压缩入口。（历史检查点仍原样渲染。）

    // ---- 聊天页配置 ----

    /**
     * 聊天页对助手的修改：会话持有的字段只改当前会话，其余写回助手设置。
     *
     * @param update 接收会话视角下的助手，返回修改后的助手
     */
    suspend fun updateChatAssistant(conversationId: Uuid, update: (Assistant) -> Assistant) {
        withLoadedSession(conversationId) { session ->
            val settings = settingsStore.awaitLoaded()
            val conversation = session.state.value
            val stored = settings.getStoredAssistantOf(conversation)
            val updated = update(settings.getAssistantOf(conversation))
            val assistant = updated.withoutConversationFields(conversation, stored)
            session.updateMetadata(
                transform = { it.withAssistantUpdate(updated, settings) },
                persist = conversationRepo::updateConversationConfig,
            )
            if (assistant != stored) {
                settingsStore.update { latest ->
                    latest.copy(assistants = latest.assistants.map { if (it.id == assistant.id) assistant else it })
                }
            }
        }
    }

    /**
     * 切换搜索方式，传 null 的一项保持不变。
     *
     * 瘦客户端不再持有本地模型清单，模型内置搜索开关（`builtInSearch`）只作为历史配置透传保存，
     * 不再回写 `providers`；真正的检索由后端负责。
     */
    suspend fun updateChatSearch(
        conversationId: Uuid,
        enableWebSearch: Boolean? = null,
        builtInSearch: Boolean? = null,
    ) {
        withLoadedSession(conversationId) { session ->
            val conversation = session.state.value
            if (conversation.config != null) {
                session.updateMetadata(
                    transform = {
                        it.copy(
                            config = it.config?.let { config ->
                                config.copy(
                                    enableWebSearch = enableWebSearch ?: config.enableWebSearch,
                                    builtInSearch = builtInSearch ?: config.builtInSearch,
                                )
                            }
                        )
                    },
                    persist = conversationRepo::updateConversationConfig,
                )
                return@withLoadedSession
            }
            if (enableWebSearch == null) return@withLoadedSession
            settingsStore.update { settings ->
                val assistant = settings.getAssistantOf(conversation)
                settings.copy(
                    assistants = settings.assistants.map {
                        if (it.id == assistant.id) it.copy(enableWebSearch = enableWebSearch) else it
                    },
                )
            }
        }
    }

    // 工作目录和配置一起按列落库；还没落过库的新会话先留在内存里，发出第一条消息时一起写入
    suspend fun updateWorkspaceCwd(conversationId: Uuid, workspaceCwd: String?) {
        withLoadedSession(conversationId) { session ->
            session.updateMetadata(
                transform = { it.copy(workspaceCwd = workspaceCwd) },
                persist = conversationRepo::updateConversationConfig,
            )
        }
    }

    suspend fun updateConversationSystemPrompt(conversationId: Uuid, systemPrompt: String?) {
        updateColumn(
            conversationId = conversationId,
            transform = { it.copy(customSystemPrompt = systemPrompt) },
            persist = { conversationRepo.updateCustomSystemPrompt(conversationId, systemPrompt) },
        )
    }

    /**
     * 群成员更新（2026-12-07 遗留 #3：此前建群时固化零入口）。
     * 空表 = 转回单聊；后续轮次按新成员跑（[runLyfclawTurn] 每轮读 config）。
     */
    suspend fun updateGroupMembers(conversationId: Uuid, memberLabels: List<String>) {
        withLoadedSession(conversationId) { session ->
            session.updateMetadata(
                transform = { conv ->
                    val config = conv.config ?: return@updateMetadata conv
                    conv.copy(config = config.copy(groupMemberBotLabels = memberLabels))
                },
                persist = { updated -> conversationRepo.updateConversationConfig(updated) },
            )
        }
    }

    suspend fun updateTitle(conversationId: Uuid, title: String) {
        updateColumn(
            conversationId = conversationId,
            transform = { it.copy(title = title) },
            persist = { conversationRepo.updateTitle(conversationId, title) },
        )
    }

    /**
     * 用户在聊天页改的单列字段：已落库的会话只写这一列，生成中也不会顺带写入还没生成完的回复；
     * 还没落过库的新会话整份落库，留下记录（没有内容的新会话仍然不写）。
     */
    private suspend fun updateColumn(
        conversationId: Uuid,
        transform: (Conversation) -> Conversation,
        persist: suspend () -> Unit,
    ) {
        withLoadedSession(conversationId) { session ->
            session.updateMetadata(transform, persist = { persist() })
            if (!session.existsInDatabase) session.flush()
        }
    }

    // ---- 会话元数据 ----

    private suspend fun updateConversationMetadata(
        conversationId: Uuid,
        transform: (Conversation) -> Conversation,
        persist: suspend (Conversation) -> Unit,
    ) {
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            session.updateMetadata(transform, persist)
        }
    }

    suspend fun toggleConversationPinned(conversationId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            transform = { it.copy(isPinned = !it.isPinned) },
            persist = { conversationRepo.updatePinStatus(conversationId, it.isPinned) },
        )
    }

    suspend fun moveConversationToAssistant(conversationId: Uuid, assistantId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            // 文件夹属于助手，移动后清除原助手的文件夹归属。
            transform = { it.copy(assistantId = assistantId, folderId = null) },
            persist = { conversationRepo.updateConversationAssistant(conversationId, it.assistantId) },
        )
    }

    /**
     * 移动会话到文件夹（folderId 为 null 表示移出到未归类）。
     * 有 session 的会话先改内存，免得之后整份落库时写回旧的文件夹；没有的只改这一列，不必加载整个会话。
     */
    suspend fun moveConversationToFolder(conversationId: Uuid, folderId: Uuid?) {
        if (sessionManager.get(conversationId) == null) {
            conversationRepo.updateConversationFolderId(conversationId, folderId)
            // 写库期间页面可能刚好打开了这个会话，加载时读到的可能是旧值，再同步一次内存
            if (sessionManager.get(conversationId) == null) return
        }
        updateConversationMetadata(
            conversationId = conversationId,
            transform = { it.copy(folderId = folderId) },
            persist = { conversationRepo.updateConversationFolderId(conversationId, folderId) },
        )
    }

    /**
     * 还没开始的新会话跟随抽屉里选中的文件夹，首次落库时归入；已经落库的会话不受影响，移动走 [moveConversationToFolder]。
     */
    suspend fun updateDraftConversationFolder(conversationId: Uuid, folderId: Uuid?) {
        val folder = folderId?.let { folderRepository.getFolderById(it) }
        withLoadedSession(conversationId) { session ->
            session.updateDraft { latest ->
                // 文件夹属于助手：已被删除或不属于会话的助手时不归入
                val target = folder?.takeIf { it.assistantId == latest.assistantId }?.id
                if (latest.folderId == target) latest else latest.copy(folderId = target)
            }
        }
    }

    /**
     * 文件夹内是否存在正在生成回复的会话。
     * 仅活跃 session 可能在生成；内存态 folderId 为权威（移动会先同步内存态）。
     */
    fun hasGeneratingConversationInFolder(folderId: Uuid): Boolean {
        return sessionManager.snapshot().any { it.isGenerating && it.state.value.folderId == folderId }
    }

    /**
     * 删除文件夹（folder_id 归属会被清空，会话本身保留）。
     * 已加载的会话先改内存再删库，之后落库不会写回已删除的文件夹。
     */
    suspend fun deleteFolder(folderId: Uuid) {
        sessionManager.snapshot()
            .filter { it.isInitialized && it.state.value.folderId == folderId }
            .forEach { session ->
                // 这一列由下面删文件夹时统一清空，这里只改内存，不让会话因此变成有未落库的修改
                session.updateMetadata(
                    transform = { if (it.folderId == folderId) it.copy(folderId = null) else it },
                    persist = {},
                )
            }
        folderRepository.deleteFolder(folderId)
    }

    // ---- 删除会话 ----

    /**
     * 删除会话：停掉生成后在会话的写锁内删库，内存换成一个还没落过库的新会话。
     * 还停在这个会话上的页面看到的是空会话，之后再发消息会新建记录，不会写回已删除的那条。
     *
     * lyfclaw 模式（R18）：本地删的同时把该对话对应的服务端会话一并硬删——
     * 此前只删本地，下次 sync 又把服务端历史拉回来，用户视角"删不掉"。
     * 服务端删除失败不阻断本地删除（下次 sync 仍会拉回，可重删）。
     */
    suspend fun deleteConversation(conversationId: Uuid) {
        // lyfclaw：先删服务端会话（需要 bot 配置；本地会话还没删，取得到）
        runCatching { deleteLyfclawServerSessions() }
            .onFailure { Log.w(TAG, "deleteConversation: server sessions delete failed: ${it.message}") }
        // 通知后台推送管理器清理该会话的 SSE 订阅
        lazyPushManager?.value?.onConversationDeleted(conversationId)
        val session = sessionManager.getOrCreate(conversationId)
        discardQueuedMessages(session)
        session.replace(newConversation(conversationId), existsInDatabase = false) { previous ->
            conversationRepo.getConversationById(conversationId)?.let { conversationRepo.deleteConversation(it) }
            // 数据库那份不知道只在内存里出现过的附件
            previous?.let { filesManager.deleteChatFiles(it.files) }
        }
        sessionManager.removeIfIdle(session)
    }

    /**
     * 把当前 lyfclaw bot 的服务端会话全部删除（lyfclaw 模式；未启用/解析失败静默跳过）。
     * 一个本地对话窗口对应服务端同 bot 的全部会话（syncLyfclawBotHistory 同口径：
     * botLabel 是全局设置，非 per-conversation）。
     */
    private suspend fun deleteLyfclawServerSessions() {
        val svc = lyfclawChatService ?: return
        val settings = settingsStore.awaitLoaded()
        if (!settings.isLyfclawLoggedIn) return
        val botLabel = settings.lyfclawBotLabel.ifBlank { return }
        val bots = runCatching { svc.fetchBots() }.getOrNull().orEmpty()
        val botId = bots.firstOrNull { it.label == botLabel }?.botId ?: return
        val summaries = runCatching { svc.listSessions(botId, limit = 200) }.getOrNull() ?: return
        for (s in summaries) {
            runCatching { svc.deleteSession(s.id, (s.botLabel ?: "").ifBlank { botLabel }) }
                .onFailure { Log.w(TAG, "deleteLyfclawServerSessions: ${s.id} failed: ${it.message}") }
        }
        // 服务端会话删了，快照缓存一并清掉（否则残留行靠 fingerprints 永远命中不了，只会白占库）
        lyfclawSnapshotCacheDao?.let { dao ->
            runCatching { withContext(Dispatchers.IO) { dao.deleteByBot(botId) } }
                .onFailure { Log.w(TAG, "deleteLyfclawServerSessions: 清缓存失败: ${it.message}") }
        }
    }

    /**
     * App 启动时预取各 bot 固定窗口的后端历史（M1 离线缓存，2026-12-13）。
     *
     * 此前历史只在**打开会话**时合并（[syncLyfclawBotHistory]），从未打开过的窗口
     * 冷启动无网时预览为空、进会话也只见预设消息——预取一轮后历史随会话落库，
     * 主页预览与离线浏览都直接读 Room，无网可用。每 bot 只补一次：
     * `lyfclawHistoryImported` 防重复导入；失败静默（下次打开会话仍会补）。
     */
    suspend fun prefetchLyfclawWindowHistories(
        windows: Map<String, String>,
    ) {
        if (windows.isEmpty()) return
        val settings = settingsStore.awaitLoaded()
        if (!settings.isLyfclawLoggedIn) return
        for ((botLabel, convIdStr) in windows) {
            val conversationId = runCatching { Uuid.parse(convIdStr) }.getOrNull() ?: continue
            // 群窗口（曾被就地转群）不合并 1:1 历史
            val groupConfig = runCatching {
                withLoadedSession(conversationId, createIfMissing = false) { it.state.value.config }
            }.getOrNull()
                ?: withContext(Dispatchers.IO) { conversationRepo.getConversationById(conversationId)?.config }
            if (!groupConfig?.groupMemberBotLabels.isNullOrEmpty()) continue
            // 已导入过历史（打开过会话）的窗口不重复拉
            if (groupConfig?.lyfclawHistoryImported == true) continue
            // 从未打开过的窗口先按「用户点开」同路径初始化内存会话（空会话不落库、
            // idle 自动回收），syncLyfclawBotHistory 内部 createIfMissing=false 才不抛
            withLoadedSession(conversationId) { }
            runCatching { syncLyfclawBotHistory(conversationId, botLabel) }
                .onFailure { Log.w(TAG, "prefetchLyfclawWindowHistories: $botLabel failed: ${it.message}") }
        }
    }

    /** 撤销删除：写回删除前的会话，还停在这个会话上的页面也一并换回 */
    suspend fun restoreConversation(conversation: Conversation) {
        val session = sessionManager.getOrCreate(conversation.id)
        session.replace(conversation, existsInDatabase = true) {
            conversationStore.write(previous = null, current = conversation)
        }
        sessionManager.removeIfIdle(session)
    }

    suspend fun deleteConversationsOfAssistant(assistantId: Uuid) {
        val persisted = conversationRepo.getConversationsOfAssistant(assistantId).first().map { it.id }
        val loaded = sessionManager.snapshot()
            .filter { it.isInitialized && it.state.value.assistantId == assistantId }
            .map { it.id }
        (persisted + loaded).distinct().forEach { deleteConversation(it) }
    }

    private fun discardQueuedMessages(session: ConversationSession) {
        session.messageQueue.pause()
        session.messageQueue.state.value.messages.forEach { queued ->
            session.messageQueue.remove(queued.id)?.let(::cleanupQueuedAttachments)
        }
    }

    // ---- 消息操作 ----

    suspend fun editMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>
    ) {
        if (parts.isEmptyInputMessage()) return
        val settings = settingsStore.awaitLoaded()

        mutate(conversationId) { conversation ->
            conversation.editMessage(messageId, parts.replaceUserRegexes(settings.getStoredAssistantOf(conversation)))
        }
    }

    suspend fun forkConversationAtMessage(
        conversationId: Uuid,
        messageId: Uuid
    ): Conversation {
        val source = withLoadedSession(conversationId) { it.state.value }
        val existingTitles = conversationRepo.getTitlesOfAssistant(source.assistantId)
        val fork = source.fork(messageId, existingTitles, copyFile = ::copyChatFile)
            ?: throw IllegalStateException("Message not found")
        // 新会话直接落库，打开时再从数据库加载
        val forkConversation = conversationStore.prepareWrite()(fork)
        conversationRepo.insertConversation(forkConversation)
        return forkConversation
    }

    private fun copyChatFile(url: String): String =
        filesManager.createChatFilesByContents(listOf(url.toUri())).firstOrNull()?.toString() ?: url

    /**
     * 语音播报（12-08 direct-media）：设置开关开启且文本非空时，把回复正文交后端
     * `/voice/tts` 合成（服务端 STT/TTS 用 REST API），落临时文件后用系统
     * MediaPlayer 播放。合成/播放失败一律吞掉——播报是旁路体验，不进错误链。
     */
    private suspend fun maybeSpeakLyfclawReply(text: String) {
        if (text.isBlank()) return
        val settings = settingsStore.settingsFlow.value
        if (!settings.isLyfclawLoggedIn || !settings.lyfclawVoiceReply) return
        val service = lyfclawChatService ?: return
        // 无队列管理器时（理论不发生）退化为不播，不再直接裸播
        val announcement = voiceAnnouncementManager ?: return
        val audio = runCatching { service.synthesize(text) }.getOrNull() ?: return
        if (audio.isEmpty()) return
        runCatching {
            // 与语音气泡回放互斥（2026-12-15）：通知页面暂停自己的播放器再开播
            appEventBus.tryEmit(me.rerere.rikkahub.data.event.AppEvent.VoiceAnnouncementStarting)
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                // 入应用级播报队列：串行播放、随新轮次打断（2026-12-15 修叠播）
                announcement.enqueue(audio)
            }
        }
    }

    suspend fun selectMessageNode(
        conversationId: Uuid,
        nodeId: Uuid,
        selectIndex: Int
    ) {
        mutate(conversationId) { conversation ->
            val targetNode = conversation.messageNodes.firstOrNull { it.id == nodeId }
                ?: throw IllegalStateException("Message node not found")
            if (selectIndex !in targetNode.messages.indices) {
                throw IllegalArgumentException("Invalid selectIndex")
            }
            if (targetNode.selectIndex == selectIndex) return@mutate conversation
            conversation.selectBranch(nodeId, selectIndex)
        }
    }

    // 收藏记录在单独的表里，节点上的标记只用于显示，不需要落库
    suspend fun setNodeFavorite(conversationId: Uuid, nodeId: Uuid, favorite: Boolean) {
        val session = sessionManager.get(conversationId)?.takeIf { it.isInitialized } ?: return
        session.updateMetadata(transform = { it.withNodeFavorite(nodeId, favorite) }, persist = {})
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        messageId: Uuid,
        failIfMissing: Boolean = true,
    ) {
        mutate(conversationId) { conversation ->
            conversation.deleteMessage(messageId)
                ?: if (failIfMissing) throw IllegalStateException("Message not found") else conversation
        }
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        message: UIMessage,
    ) {
        deleteMessage(conversationId, message.id, failIfMissing = false)
    }

    // 停止当前会话生成任务（不清理会话缓存）
    suspend fun stopGeneration(conversationId: Uuid) {
        val session = sessionManager.get(conversationId) ?: return
        val jobs = synchronized(session) {
            session.messageQueue.pause()
            session.cancelJobs()
        }
        if (jobs.isEmpty()) return
        jobs.forEach { it.join() }
        if (session.isInitialized) finishInterruptedPendingTools(session)
    }
}
