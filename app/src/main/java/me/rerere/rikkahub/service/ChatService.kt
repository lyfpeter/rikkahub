package me.rerere.rikkahub.service

import android.app.Application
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
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.agent.AgentFinishReason
import me.rerere.ai.agent.RetryAttempt
import me.rerere.ai.agent.runAgent
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.ui.SpeakerSnapshot
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.common.android.Logging
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ChatRequestFactory
import me.rerere.rikkahub.data.ai.ChatTurnContext
import me.rerere.rikkahub.data.ai.ConversationMetaGenerator
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.prompts.buildCompressPrompt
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
    private val requestFactory: ChatRequestFactory,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val metaGenerator: ConversationMetaGenerator,
    private val filesManager: FilesManager,
    private val folderRepository: FolderRepository,
    // T7: lyfclaw 后端对接（可选，为 null 时走本地 AgentLoop）
    private val lyfclawChatService: LyfclawChatService? = null,
    // 后台推送管理器——通过 Koin 懒加载避免循环依赖
    private val lazyPushManager: kotlin.Lazy<LyfclawPushManager>? = null,
) {
    /** 一轮生成的结果 */
    private sealed interface TurnResult {
        data class Finished(val reason: AgentFinishReason) : TurnResult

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
        onSessionRemoved = memoryConsolidationScheduler::onConversationLeft,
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
            session.messageQueue.enqueue(content, answer)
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

                // 开始补全
                // T7: lyfclaw 分流 — 已配置 lyfclaw 后端时走 SSE 流式，否则走本地 AgentLoop
                val result = if (queued.answer) {
                    val settings = settingsStore.settingsFlow.value
                    if (settings.isLyfclawEnabled && lyfclawChatService != null) {
                        runLyfclawTurn(session, processedContent)
                    } else {
                        runTurn(session)
                    }
                } else {
                    null
                }

                // lyfclaw 模式下 runLyfclawTurn 不会走到 runTurn 内部的标题生成，需要单独触发
                if (result is TurnResult.Finished) {
                    sessionManager.launchWithSession(conversationId) { generateTitle(conversationId) }
                }

                queued.reply?.completeWith(runCatching {
                    check(result != TurnResult.Failed) { context.getString(R.string.chat_page_voice_generation_failed) }
                    check((result as? TurnResult.Finished)?.reason !is AgentFinishReason.AwaitingApproval) {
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

                    val settings = settingsStore.settingsFlow.value
                    val isLyfclaw = settings.isLyfclawEnabled && lyfclawChatService != null

                    if (node.role == MessageRole.USER) {
                        session.tryUpdate { conversation ->
                            val index = conversation.messageNodes.indexOfFirst { it.id == node.id }
                            // 查找之后这条消息被删掉了
                            if (index == -1) return@tryUpdate null
                            conversation.copy(messageNodes = conversation.messageNodes.take(index + 1))
                        } ?: return@launchGenerationJob
                        session.flush()
                        if (isLyfclaw) {
                            runLyfclawTurn(session, node.currentMessage.parts)
                        } else {
                            runTurn(session)
                        }
                    } else {
                        if (isLyfclaw) {
                            // lyfclaw 模式下重新生成助手消息：找到它对应的用户消息内容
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
                        } else {
                            runTurn(session, regenerateNodeId = node.id)
                        }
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

                        // Only continue generation when all pending tools are handled
                        if (!updated.isAwaitingToolApproval) {
                            runTurn(session)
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

    // ---- 生成回复 ----

    /**
     * 生成一轮回复：请求模型、执行工具，直到模型不再调用工具、有工具需要审批或达到步数上限。
     *
     * 默认接着当前分支的末尾回复；[regenerateNodeId] 不为空时只发送这个节点之前的消息，回复作为它的新分支。
     * 发送的最后一条是助手消息时从它继续（比如审批之后），回复写回那条消息。
     * 失败时报告错误、暂停消息队列并返回 [TurnResult.Failed]；取消时直接抛出。
     */
    private suspend fun runTurn(session: ConversationSession, regenerateNodeId: Uuid? = null): TurnResult {
        val conversationId = session.id
        // 先清理上一轮状态；确定历史后，仅为真正的续写恢复消息 ID。
        session.replyMessageId.value = null
        // 生成开始前失败时通知只用来取消 Live Update，用不到发送者名称
        var senderName = ""
        try {
            val settings = settingsStore.awaitLoaded()
            // 清掉上一轮的建议；没法继续执行的工具调用发给模型会被拒绝，先去掉。
            // 重新生成时只清理要发给模型的节点，被重新生成的节点保持原样，旧回复留作分支
            val conversation = session.update { latest ->
                val untilNode = regenerateNodeId
                    ?.let { nodeId -> latest.messageNodes.indexOfFirst { it.id == nodeId } }
                    ?.takeIf { it != -1 }
                    ?: latest.messageNodes.size
                latest.copy(chatSuggestions = emptyList()).withoutUnresumableToolCalls(untilNode)
            }

            val nodes = conversation.messageNodes
            val history = if (regenerateNodeId != null) {
                val index = nodes.indexOfFirst { it.id == regenerateNodeId }
                check(index != -1) { "Message node $regenerateNodeId not found" }
                conversation.currentMessages.take(index)
            } else {
                conversation.currentMessages
            }
            val replyNodeId = when {
                history.lastOrNull()?.role == MessageRole.ASSISTANT -> nodes[history.lastIndex].id
                regenerateNodeId != null -> regenerateNodeId
                else -> Uuid.random()
            }
            // 接着上一条助手消息写时就是它，否则等第一次输出。要在 createContext 之前换掉，
            // 它会挂起也可能失败，期间或失败后不能还指着上一轮的回复
            session.replyMessageId.value = history.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }?.id

            val turn = requestFactory.createContext(settings, conversation)
            senderName = if (turn.assistant.useAssistantAvatar) {
                turn.assistant.name.ifEmpty { context.getString(R.string.assistant_page_default_assistant) }
            } else {
                turn.model.displayName
            }

            val (request, hooks) = requestFactory.createAgent(turn, history, session.processingStatus)
            var finishReason: AgentFinishReason? = null
            try {
                runAgent(request, hooks).flowOn(Dispatchers.IO).collect { event ->
                    when (event) {
                        is AgentEvent.MessageUpdated -> {
                            // 生成过程中只有网络重试的提示会留着，收到新内容说明重试已经成功
                            session.processingStatus.value = null
                            session.update { it.upsertMessage(replyNodeId, event.message) }
                            session.replyMessageId.value = event.message.id
                            // 通知等边缘副作用由 ChatNotificationManager 消费；
                            // tryEmit 不挂起，事件丢失只影响单次通知更新，不能反压生成链
                            appEventBus.tryEmit(
                                AppEvent.ChatGenerationUpdate(conversationId, event.message, senderName)
                            )
                        }

                        is AgentEvent.Retrying -> {
                            logRetry(event.attempt)
                            session.processingStatus.value = retryStatus(event.attempt)
                        }

                        is AgentEvent.Finished -> {
                            Log.i(TAG, "runTurn: finished (${event.reason})")
                            finishReason = event.reason
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    session.processingStatus.value = null
                    // 可能被取消了，或者意外结束，兜底保存
                    val finished = session.finishGeneration()
                    // 生成结束：取消 Live Update 通知，后台时发送完成通知
                    appEventBus.emit(
                        AppEvent.ChatGenerationEnded(
                            conversationId = conversationId,
                            senderName = senderName,
                            contentPreview = finished.currentMessages.lastOrNull()
                                ?.toText()?.take(50)?.trim() ?: "",
                        )
                    )
                }
            }

            val reason = checkNotNull(finishReason)
            // 等待审批时这一轮还没结束，标题、建议和记忆整理等审批之后再做
            if (reason !is AgentFinishReason.AwaitingApproval) {
                sessionManager.launchWithSession(conversationId) { generateTitle(conversationId) }
                sessionManager.launchWithSession(conversationId) { generateSuggestion(conversationId) }
                if (turn.assistant.enableMemory) memoryConsolidationScheduler.onTurnFinished(session.state.value)
            }
            return TurnResult.Finished(reason)
        } catch (e: CancellationException) {
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            throw e
        } catch (e: Exception) {
            // 兜底取消 Live Update 通知（生成开始前失败时上面的 finally 不会执行）
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            session.messageQueue.pause()
            e.printStackTrace()
            addError(e, conversationId, title = context.getString(R.string.error_title_generation))
            Logging.log(TAG, "runTurn: $e")
            Logging.log(TAG, e.stackTraceToString())
            return TurnResult.Failed
        }
    }

    private fun logRetry(attempt: RetryAttempt) {
        Log.w(
            TAG,
            "Provider connection failed, retrying in ${attempt.delay} (${attempt.retry}/${attempt.maxRetries})",
            attempt.cause,
        )
    }

    private fun retryStatus(attempt: RetryAttempt): String {
        val reason = when (attempt.cause) {
            is UnknownHostException -> R.string.chat_generation_network_unknown_host
            is SocketTimeoutException -> R.string.chat_generation_network_timeout
            is ConnectException, is NoRouteToHostException -> R.string.chat_generation_network_unreachable
            else -> R.string.chat_generation_network_disconnected
        }
        return context.getString(
            R.string.chat_generation_network_retrying,
            context.getString(reason),
            attempt.retry,
            attempt.maxRetries,
        )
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
            ?: throw IllegalStateException("lyfclaw 后端没有可用的 bot，请检查账号/租户配置")
        settingsStore.update { it.copy(lyfclawBotLabel = label) }
        return label
    }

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
        // 群会话：成员非空时走多 bot 串行编排路径（带发言人边界）
        val groupMembers = session.state.value.config?.groupMemberBotLabels.orEmpty()
        if (groupMembers.isNotEmpty()) {
            return runLyfclawGroupTurn(session, userContent, groupMembers)
        }

        val text = userContent.filterIsInstance<me.rerere.ai.ui.UIMessagePart.Text>().joinToString("") { it.text }
        // 后端会话键 = 稳定的 `dm-<uuid>`（首次生成并落 config，之后复用）。
        // 不能用会话「标题」：标题会随自动命名 / 用户改名变化，键变则历史裂开（见本次修复）。
        val convId = ensureLyfclawConversationId(session)

        try {
            // 解析可用的 bot 标签（后端要求 bot_label 归属当前用户）
            val botLabel = resolveLyfclawBotLabel()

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

            val flow = lyfclawChatService!!.sendMessage(botLabel, text, convId)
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
                    }
                    is LyfclawSseEvent.Done -> {
                        // 优先用最后一份 node parts；否则退回最终文本
                        val parts = lastNodeParts?.takeIf { it.isNotEmpty() }
                            ?: listOf(UIMessagePart.Text(
                                if (event.text.isNotBlank()) event.text else accumulatedText.toString()
                            ))
                        renderParts(parts)
                        // 回复已渲染到本地，推进水位把它挡在订阅快照之外，防止重复并入
                        persistLyfclawSession(session, event.sessionId)
                        session.flush()
                    }
                    is LyfclawSseEvent.Error -> {
                        reportFailure(session, Exception(event.message), R.string.error_title_send_message)
                        return@collect
                    }
                    is LyfclawSseEvent.Cancelled -> {
                        session.flush()
                        return@collect
                    }
                    is LyfclawSseEvent.Snapshot -> {
                        // 全量快照（当前阶段忽略）
                    }
                    is LyfclawSseEvent.Speaker -> {
                        // 群会话专属：1:1 直达流不会发发言人边界
                    }
                }
            }
            return TurnResult.Finished(me.rerere.ai.agent.AgentFinishReason.Completed)
        } catch (e: Exception) {
            e.printStackTrace()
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
            val stream = lyfclawChatService!!.groupStream(members, targets, text, groupConvId)

            // 当前发言人节点：Speaker 事件到达时切换；其后帧都渲染到该节点
            var currentSpeakerNodeId: Uuid? = null
            var lastNodeParts: List<UIMessagePart>? = null
            val accumulatedText = StringBuilder()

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
                    }
                    is LyfclawSseEvent.Tool -> Unit
                    is LyfclawSseEvent.NodeUpdate -> {
                        val nodeId = currentSpeakerNodeId ?: return@collect
                        val parts = mapLyfclawNodeParts(event.node)
                        if (parts.isNotEmpty()) {
                            lastNodeParts = parts
                            renderInto(nodeId, parts)
                        }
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
                            renderInto(nodeId, listOf(UIMessagePart.Text("[错误] ${event.message}")))
                        } else {
                            addError(Exception(event.message), session.id, title = context.getString(R.string.error_title_send_message))
                        }
                    }
                    is LyfclawSseEvent.Cancelled -> Unit
                    is LyfclawSseEvent.Snapshot -> Unit
                }
            }
            session.flush()
            return TurnResult.Finished(me.rerere.ai.agent.AgentFinishReason.Completed)
        } catch (e: Exception) {
            e.printStackTrace()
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

    /** label → displayName 缓存（一次拉取，整个群轮次共用）。 */
    @Volatile
    private var botDisplayNameCache: Map<String, String> = emptyMap()

    private suspend fun resolveBotDisplayName(label: String): String {
        if (botDisplayNameCache.isEmpty()) {
            botDisplayNameCache = lyfclawChatService?.fetchBots()
                .orEmpty()
                .associate { it.label to it.displayName.ifBlank { it.label } }
        }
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
     */
    private fun mapLyfclawNodeParts(node: JsonObject?): List<UIMessagePart> {
        val messages = node?.get("messages")?.jsonArray ?: return emptyList()
        val assistant = messages.asReversed()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it["role"]?.jsonPrimitive?.contentOrNull == "assistant" }
            ?: return emptyList()
        val parts = assistant["parts"]?.jsonArray ?: return emptyList()
        return parts.mapNotNull { part -> (part as? JsonObject)?.let(::mapLyfclawPart) }
    }

    private fun mapLyfclawPart(part: JsonObject): UIMessagePart? =
        when (part["type"]?.jsonPrimitive?.contentOrNull) {
            "text" -> UIMessagePart.Text(
                text = part["text"]?.jsonPrimitive?.contentOrNull ?: "",
            )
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
            )
            else -> null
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
        val maxRetries = 10
        try {
            svc.subscribeBot(botLabel)
                .retryWhen { cause, attempt ->
                    if (cause is CancellationException) return@retryWhen false
                    val msg = cause.message.orEmpty()
                    if (msg.contains("401") || msg.contains("403")) {
                        Log.w(TAG, "lyfclaw bot 推送认证失败，停止重连: $msg")
                        return@retryWhen false
                    }
                    if (attempt >= maxRetries) {
                        Log.w(TAG, "lyfclaw bot 推送重连次数已达上限 ($maxRetries)，停止")
                        return@retryWhen false
                    }
                    Log.w(TAG, "lyfclaw bot 推送订阅断开 ($attempt/$maxRetries)，准备重连: ${cause.message}")
                    delay(reconnectDelayMillis(attempt))
                    true
                }
                .collect { obj ->
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return@collect
                    if (type == "push") {
                        onPushEvent(
                            BotPushEvent(
                                type = type,
                                sessionId = obj["session_id"]?.jsonPrimitive?.contentOrNull,
                                conversationId = obj["conversation_id"]?.jsonPrimitive?.contentOrNull,
                            )
                        )
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "lyfclaw bot 推送订阅异常: ${e.message}")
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
     * `createdAt` 排序整段重建本对话的 `messageNodes`，用户在这个唯一对话里就能看到全部历史。
     * 服务端是该 lyfclaw 会话的唯一权威 ⇒ 整段替换（同时保证不重复、不丢失）；有在途生成时
     * 本轮跳过。只在打开对话时调用一次，之后新消息仍走原水位增量路径。
     */
    suspend fun syncLyfclawBotHistory(conversationId: Uuid, botLabel: String) {
        val svc = lyfclawChatService ?: return
        val settings = settingsStore.settingsFlow.value
        if (!settings.isLyfclawEnabled || botLabel.isBlank()) return
        val botId = resolveLyfclawBotId(botLabel) ?: run {
            Log.w(TAG, "syncLyfclawBotHistory: 解析不到 bot_id（bot_label=$botLabel），跳过")
            return
        }
        val summaries = runCatching { svc.listSessions(botId, limit = 200) }.getOrElse { e ->
            Log.w(TAG, "syncLyfclawBotHistory: listSessions failed: ${e.message}")
            return
        }
        if (summaries.isEmpty()) return

        // 群会话不合并 1:1 历史（群用独立的 grp 键，transcript 不同）
        val existing = withContext(Dispatchers.IO) { conversationRepo.getConversationById(conversationId) }
            ?: return
        if (!existing.config?.groupMemberBotLabels.isNullOrEmpty()) return

        val merged = mutableListOf<Pair<Double, UIMessage>>()
        for (s in summaries) {
            if (!isImportableLyfclawConversation(s.id, botId)) continue
            val payload = loadLyfclawSnapshot(s.id) ?: continue
            merged += collectSnapshotMessages(payload)
        }
        if (merged.isEmpty()) return
        merged.sortBy { it.first }
        val nodes = merged.map { it.second.toMessageNode() }
        val watermark = epochStr(merged.maxOf { it.first })

        withLoadedSession<Unit>(conversationId, createIfMissing = false) { session ->
            if (session.getJob()?.isActive == true) return@withLoadedSession
            session.updateMetadata(
                transform = { conv ->
                    val cfg = conv.config ?: return@updateMetadata conv
                    conv.copy(
                        messageNodes = nodes,
                        config = cfg.copy(
                            lyfclawHistoryImported = true,
                            lyfclawSyncedAt = maxEpoch(cfg.lyfclawSyncedAt, watermark),
                        ),
                    )
                },
                persist = conversationRepo::updateConversation,
                expectedIncarnation = session.incarnation,
            )
        }
    }

    /** 解析当前配置 bot 的运行时 bot_id：先扫本地已存 scoped 会话键，再退到后端 `fetchBots`。 */
    private suspend fun resolveLyfclawBotId(botLabel: String): String? {
        val fromStored = withContext(Dispatchers.IO) {
            conversationRepo.getConversationsWithLyfclawSession().asSequence()
                .mapNotNull { row ->
                    runCatching {
                        me.rerere.rikkahub.utils.JsonInstant.decodeFromString<
                            me.rerere.rikkahub.data.model.ConversationConfig
                        >(row.config)
                    }.getOrNull()?.lyfclawSessionId
                }
                .mapNotNull { sid ->
                    // sid = bot:<botId>:conv:<cid>（换台后可能是 bot:<botId>:conv:<cid>#<token>）
                    if (sid.startsWith("bot:")) {
                        sid.substringAfter("bot:").substringBefore(":").takeIf { it.isNotBlank() }
                    } else null
                }
                .firstOrNull()
        }
        if (fromStored != null) return fromStored
        return runCatching {
            lyfclawChatService?.fetchBots()?.firstOrNull { it.label == botLabel }?.botId
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** 一次性拉取某会话的全量快照（SSE 首帧），拉不到 → null。 */
    private suspend fun loadLyfclawSnapshot(sessionId: String): JsonObject? {
        val svc = lyfclawChatService ?: return null
        val first = withTimeoutOrNull(15_000) {
            runCatching { svc.subscribeSession(sessionId).first() }.getOrNull()
        } ?: return null
        return (first as? LyfclawSseEvent.Snapshot)?.payload
    }

    /** 是否属于「当前配置 bot 的直聊会话」：`bot:<botId>:conv:*` 或裸键孤儿；排除 `:user:`/`:external:`。 */
    private fun isImportableLyfclawConversation(sessionId: String, botId: String): Boolean {
        val id = sessionId.trim()
        if (id.isEmpty()) return false
        if (":" !in id) return true  // 裸键孤儿（补归属后的定时任务历史）
        return id.startsWith("bot:$botId:conv:")
    }

    /**
     * 全量快照 → (createdAt 秒, [UIMessage]) 列表：服务端 node 是「一轮里的 user+assistant+tool」，
     * 拆成逐条消息，便于跨会话按时间合并进同一个对话。role 只认 user/assistant（服务端已把
     * tool 行改写进 assistant 的 tool part）；parts 空跳过。
     */
    private fun collectSnapshotMessages(payload: JsonObject?): List<Pair<Double, UIMessage>> {
        val nodes = payload?.get("conversation")?.jsonObject?.get("messageNodes")?.jsonArray
            ?: return emptyList()
        val out = mutableListOf<Pair<Double, UIMessage>>()
        for (el in nodes) {
            val node = el as? JsonObject ?: continue
            val messages = node["messages"]?.jsonArray ?: continue
            for (mEl in messages) {
                val msg = mEl as? JsonObject ?: continue
                val role = when (msg["role"]?.jsonPrimitive?.contentOrNull) {
                    "user" -> MessageRole.USER
                    "assistant" -> MessageRole.ASSISTANT
                    else -> continue
                }
                val parts = msg["parts"]?.jsonArray
                    ?.mapNotNull { (it as? JsonObject)?.let(::mapLyfclawPart) }
                    ?: continue
                if (parts.isEmpty()) continue
                val epoch = parseEpochSeconds(msg["createdAt"]?.jsonPrimitive?.contentOrNull)
                    ?: continue
                val createdAt = kotlinx.datetime.Instant.fromEpochMilliseconds((epoch * 1000).toLong())
                    .toLocalDateTime(TimeZone.UTC)
                out.add(epoch to UIMessage(id = Uuid.random(), role = role, parts = parts, createdAt = createdAt))
            }
        }
        return out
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
                svc.subscribeSession(sessionId).first()
            } ?: return

            when (firstEvent) {
                is LyfclawSseEvent.Snapshot -> {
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
                        val newest = candidates.maxByOrNull { it.first }
                        if (newest != null) {
                            val preview = newest.second.parts
                                .filterIsInstance<me.rerere.ai.ui.UIMessagePart.Text>()
                                .joinToString("") { it.text }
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
        val maxRetries = 10
        try {
            svc.subscribeSession(sessionId)
                .retryWhen { cause, attempt ->
                    if (cause is CancellationException) return@retryWhen false
                    // 401/403 = 认证失败（token 过期/换账号），不再重试
                    val msg = cause.message.orEmpty()
                    if (msg.contains("401") || msg.contains("403")) {
                        Log.w(TAG, "lyfclaw 后台推送认证失败，停止重连: $msg")
                        return@retryWhen false
                    }
                    if (attempt >= maxRetries) {
                        Log.w(TAG, "lyfclaw 后台推送重连次数已达上限 ($maxRetries)，停止: $conversationId")
                        return@retryWhen false
                    }
                    Log.w(TAG, "lyfclaw 后台推送订阅断开 ($attempt/$maxRetries)，准备重连: ${cause.message}")
                    delay(reconnectDelayMillis(attempt))
                    true
                }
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
     * 会话键来自 `ConversationConfig.lyfclawSessionId`（由 [persistLyfclawSession] 落库）；
     * 尚未拿到时轮询等待，拿到后按断线退避自动重连（后端连接自带 keepalive）。
     */
    suspend fun subscribeLyfclawPush(conversationId: Uuid) {
        val svc = lyfclawChatService ?: return
        while (currentCoroutineContext().isActive) {
            val sessionId = runCatching {
                withLoadedSession(conversationId, createIfMissing = false) {
                    it.state.value.config?.lyfclawSessionId
                }
            }.getOrNull()
            if (sessionId.isNullOrBlank()) {
                // 会话键还没落库（通常是本机首次发消息前）：稍后再看
                delay(2_000)
                continue
            }
            try {
                svc.subscribeSession(sessionId)
                    .retryWhen { cause, attempt ->
                        if (cause is CancellationException) return@retryWhen false
                        val msg = cause.message.orEmpty()
                        if (msg.contains("401") || msg.contains("403")) {
                            Log.w(TAG, "lyfclaw 推送认证失败，停止重连: $msg")
                            return@retryWhen false
                        }
                        Log.w(TAG, "lyfclaw 推送订阅断开，准备重连: ${cause.message}")
                        delay(reconnectDelayMillis(attempt))
                        true
                    }
                    .collect { event -> applyLyfclawPush(conversationId, event) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "lyfclaw 推送订阅异常: ${e.message}")
                delay(2_000)
            }
        }
    }

    private fun reconnectDelayMillis(attempt: Long): Long =
        minOf(30_000L, 1_000L * (1L shl attempt.toInt().coerceAtMost(5)))

    private suspend fun applyLyfclawPush(conversationId: Uuid, event: LyfclawSseEvent) {
        when (event) {
            is LyfclawSseEvent.Snapshot ->
                mergeLyfclawMessages(conversationId, snapshotAssistantCandidates(event.payload))
            is LyfclawSseEvent.NodeUpdate ->
                mergeLyfclawMessages(conversationId, nodeAssistantCandidates(event.node))
            is LyfclawSseEvent.Meta ->
                withLoadedSession(conversationId, createIfMissing = false) {
                    persistLyfclawSession(it, event.sessionId, event.conversationId)
                }
            is LyfclawSseEvent.Done ->
                withLoadedSession(conversationId, createIfMissing = false) {
                    persistLyfclawSession(it, event.sessionId)
                }
            else -> Unit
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
     */
    private suspend fun mergeLyfclawMessages(
        conversationId: Uuid,
        candidates: List<Pair<Double, UIMessage>>,
    ) {
        if (candidates.isEmpty()) return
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

    private suspend fun doMergeLyfclawMessages(
        conversationId: Uuid,
        session: ConversationSession,
        candidates: List<Pair<Double, UIMessage>>,
    ) {
        val incarnation = session.incarnation
        // 水位统一用「Unix 秒（Double）」，候选键也是 Unix 秒。**绝不按字符串比较**：
        // 后端 createdAt 是 Unix 秒串（"1794037360.28"），本地是 ISO8601（"2026-11-07T…Z"），
        // 混比会因首字符 '1'<'2' 把「后端更旧」误判成真，导致历史一条都并不进来。
        val watermark = parseEpochSeconds(session.state.value.config?.lyfclawSyncedAt)
        val newest = candidates.maxOf { it.first }
        if (watermark == null) {
            // 首次校准：检查 snapshot 中是否有比本地更新的消息
            val localLastAssistantTs = localLastAssistantCreatedAt(session)
            if (localLastAssistantTs != null) {
                val toAdd = candidates.filter { it.first > localLastAssistantTs }.sortedBy { it.first }
                session.updateMetadata(
                    transform = { conv ->
                        val config = conv.config ?: return@updateMetadata conv
                        if (toAdd.isEmpty()) {
                            conv.copy(config = config.copy(lyfclawSyncedAt = epochStr(newest)))
                        } else {
                            conv.copy(
                                messageNodes = conv.messageNodes + toAdd.map { it.second.toMessageNode() },
                                config = config.copy(lyfclawSyncedAt = epochStr(maxOf(newest, localLastAssistantTs))),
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
                session.updateMetadata(
                    transform = { conv ->
                        val config = conv.config ?: return@updateMetadata conv
                        conv.copy(config = config.copy(lyfclawSyncedAt = epochStr(newest)))
                    },
                    persist = conversationRepo::updateConversationConfig,
                    expectedIncarnation = incarnation,
                )
            }
            return
        }
        val toAdd = candidates.filter { it.first > watermark }.sortedBy { it.first }
        if (toAdd.isEmpty()) return
        session.updateMetadata(
            transform = { conv ->
                val config = conv.config ?: return@updateMetadata conv
                conv.copy(
                    messageNodes = conv.messageNodes + toAdd.map { it.second.toMessageNode() },
                    config = config.copy(lyfclawSyncedAt = epochStr(maxOf(watermark, newest))),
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
            .maxOfOrNull { it.createdAt._toInstant(TimeZone.UTC).toEpochMilliseconds() / 1000.0 }
    }

    /** 从全量快照 payload（`conversation.messageNodes[]`）里收集 assistant 消息候选。 */
    private fun snapshotAssistantCandidates(payload: JsonObject?): List<Pair<Double, UIMessage>> {
        val nodes = payload?.get("conversation")?.jsonObject?.get("messageNodes")?.jsonArray
            ?: return emptyList()
        return nodes.flatMap { nodeAssistantCandidates(it as? JsonObject) }
    }

    /** 从一个节点（`{ messages: [...] }`）里收集 assistant 消息候选：`createdAt`（Unix 秒串）→ 本地消息。 */
    private fun nodeAssistantCandidates(node: JsonObject?): List<Pair<Double, UIMessage>> {
        val messages = node?.get("messages")?.jsonArray ?: return emptyList()
        return messages.mapNotNull { el ->
            val msg = el as? JsonObject ?: return@mapNotNull null
            if (msg["role"]?.jsonPrimitive?.contentOrNull != "assistant") return@mapNotNull null
            val parts = msg["parts"]?.jsonArray
                ?.mapNotNull { (it as? JsonObject)?.let(::mapLyfclawPart) }
                ?: return@mapNotNull null
            if (parts.isEmpty()) return@mapNotNull null
            val epoch = parseEpochSeconds(msg["createdAt"]?.jsonPrimitive?.contentOrNull)
                ?: return@mapNotNull null
            // 把后端时间落进消息本体（否则默认成「现在」，排序/水位全乱）
            val createdAt = kotlinx.datetime.Instant.fromEpochMilliseconds((epoch * 1000).toLong())
                .toLocalDateTime(TimeZone.UTC)
            epoch to UIMessage(
                id = Uuid.random(), role = MessageRole.ASSISTANT, parts = parts, createdAt = createdAt,
            )
        }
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

            val settings = settingsStore.awaitLoaded()
            // 关掉自动生成后只跳过对话结束时的自动调用，手动重新生成照常执行
            if (!force && !settings.enableAutoTitle) return@withLoadedSession

            runCatching {
                val title = if (settings.isLyfclawEnabled) {
                    // lyfclaw 模式下没有本地快速模型，用第一条用户消息摘要作为标题
                    conversation.currentMessages
                        .firstOrNull { it.role == MessageRole.USER }
                        ?.toText()
                        ?.take(20)
                        ?.trim()
                        ?.ifBlank { null }
                        ?: "新聊天"
                } else {
                    metaGenerator.generateTitle(settings, conversation)
                }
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

    // ---- 生成建议 ----

    private suspend fun generateSuggestion(conversationId: Uuid): Unit = withContext(Dispatchers.IO) {
        sessionManager.withSession<Unit>(conversationId) { session ->
            runCatching {
                val settings = settingsStore.awaitLoaded()
                if (!settings.enableSuggestion) return@runCatching

                // 上一轮的建议在这一轮开始时已经清掉了
                ensureInitialized(session)
                val incarnation = session.incarnation
                val suggestions = metaGenerator.generateSuggestions(settings, session.state.value)
                    ?: return@runCatching

                // 只写建议这一列，理由同标题
                session.updateMetadata(
                    transform = { it.copy(chatSuggestions = suggestions) },
                    persist = { conversationRepo.updateChatSuggestions(conversationId, suggestions) },
                    expectedIncarnation = incarnation,
                )
            }.onFailure {
                it.printStackTrace()
            }
        }
    }

    // ---- 压缩对话历史 ----

    /**
     * 把上一个检查点之后的消息压缩成摘要检查点。
     *
     * [keepRecentMessages] 为 0 时压缩全部消息，请求和上一轮对话前缀一致，缓存命中最好；
     * 大于 0 时最近的这些消息不参与压缩、留在检查点之后，对话已经超出模型上下文、整段发不出去时用来缩小压缩请求。
     */
    suspend fun compressConversation(
        conversationId: Uuid,
        additionalPrompt: String,
        keepRecentMessages: Int = 0,
    ): Result<Unit> = runCatching {
        withLoadedSession<Unit>(conversationId) { session ->
            // 生成中的回复还没写完，压缩不到它，检查点也不能插到它前面
            check(!session.isGenerating) { context.getString(R.string.chat_page_compress_blocked_generating) }

            val conversation = session.state.value
            val nodes = conversation.messageNodes
            val checkpointIndex = nodes.indexOfLast { it.currentMessage.isContextCheckpoint }
            // 压缩范围是 (checkpointIndex, endIndex)，之后的节点原样保留
            val endIndex = nodes.size - keepRecentMessages.coerceAtLeast(0)
            // 上一个检查点之后没有可压缩的消息
            if (endIndex <= checkpointIndex + 1) {
                throw IllegalStateException(
                    context.getString(
                        if (keepRecentMessages > 0) {
                            R.string.chat_page_compress_not_enough_messages
                        } else {
                            R.string.chat_page_compress_nothing_to_compress
                        }
                    )
                )
            }
            // 未完成的工具调用没有结果，请求会被服务端拒绝；压到检查点之前也再不会执行。
            // 保留区里的不发给压缩请求，压缩后照常留在检查点之后，不用检查
            check(nodes.subList(checkpointIndex + 1, endIndex).none { node ->
                node.currentMessage.getTools().any { it.isPending || it.canResumeExecution }
            }) { context.getString(R.string.chat_page_compress_handle_pending_tools) }

            // 必须和对话用同一个模型、同一套请求组装，才能命中提示词缓存
            val turn = requestFactory.createContext(settingsStore.awaitLoaded(), conversation)
            val summary = requestFactory.generateCompressionSummary(
                turn = turn,
                messages = conversation.currentMessages.take(endIndex),
                compressPrompt = buildCompressPrompt(
                    additionalPrompt = additionalPrompt,
                    locale = Locale.getDefault().displayName,
                ),
            )

            // 原消息原样保留，摘要插在压缩范围的最后一条消息之后。摘要生成期间对话可能已变化，
            // 因此按节点定位插入到最新状态。
            session.update { latest ->
                check(!session.isGenerating) { context.getString(R.string.chat_page_compress_blocked_generating) }
                val updated = latest.insertContextCheckpoint(
                    afterNodeId = nodes[endIndex - 1].id,
                    summary = summary,
                ) ?: throw IllegalStateException(context.getString(R.string.chat_page_compress_conversation_changed))
                updated.copy(chatSuggestions = emptyList())
            }
            session.flush()
        }
    }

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
     * 模型内置搜索在会话开始前是模型自身的开关，开始后固定在会话上。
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
            settingsStore.update { settings ->
                val assistant = settings.getAssistantOf(conversation)
                val model = settings.getChatModelOf(conversation)
                settings.copy(
                    assistants = if (enableWebSearch == null) {
                        settings.assistants
                    } else {
                        settings.assistants.map {
                            if (it.id == assistant.id) it.copy(enableWebSearch = enableWebSearch) else it
                        }
                    },
                    providers = if (builtInSearch == null || model == null) {
                        settings.providers
                    } else {
                        settings.providers.map { provider ->
                            provider.editModel(
                                model.copy(
                                    tools = if (builtInSearch) {
                                        model.tools + BuiltInTools.Search
                                    } else {
                                        model.tools - BuiltInTools.Search
                                    }
                                )
                            )
                        }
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
     */
    suspend fun deleteConversation(conversationId: Uuid) {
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
        memoryConsolidationScheduler.onConversationForked(forkConversation)
        return forkConversation
    }

    private fun copyChatFile(url: String): String =
        filesManager.createChatFilesByContents(listOf(url.toUri())).firstOrNull()?.toString() ?: url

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
