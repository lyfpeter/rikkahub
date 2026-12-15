package me.rerere.rikkahub.ui.pages.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.LyfclawBot
import me.rerere.rikkahub.service.LyfclawChatService
import me.rerere.rikkahub.service.LyfclawRuntime
import kotlin.uuid.Uuid

/**
 * 微信式主页面（会话/通讯录/发现/我的四 tab）的 VM：
 * 会话 tab 的单聊固定窗口 + 群聊列表、通讯录 tab 的 bot 列表共用这里的数据。
 */
class HomeVM(
    private val lyfclawChatService: LyfclawChatService,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val chatService: ChatService,
) : ViewModel() {

    val currentBotLabel: StateFlow<String> = settingsStore.settingsFlow
        .map { it.lyfclawBotLabel }
        .stateIn(viewModelScope, SharingStarted.Lazily, "")

    private val _bots = MutableStateFlow<List<LyfclawBot>>(emptyList())
    val bots: StateFlow<List<LyfclawBot>> = _bots.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** agent 运行时候选（后端白名单；失败时为空，下拉退化为仅当前值）。 */
    private val _runtimes = MutableStateFlow<List<LyfclawRuntime>>(emptyList())
    val runtimes: StateFlow<List<LyfclawRuntime>> = _runtimes.asStateFlow()

    private val assistantIdFlow = settingsStore.settingsFlow
        .map { it.assistantId }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Uuid.random())

    /** 群聊段：当前助手下 groupMemberBotLabels 非空的会话。 */
    val groupConversations: StateFlow<List<Conversation>> = assistantIdFlow
        .flatMapLatest { conversationRepo.getGroupConversationsOfAssistant(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * 微信式会话列表预览：会话 id → 最后一条消息文本 + 最近更新时间。
     * 响应式流，聊天落库后自动刷新；由 UI 层传入固定窗口/群聊 id 集合。
     */
    fun observeChatPreviews(ids: List<Uuid>): Flow<Map<Uuid, ChatPreview>> =
        conversationRepo.observeConversationPreviews(ids).map { previews ->
            previews.associate { preview ->
                preview.id to ChatPreview(
                    text = previewText(preview.lastMessage),
                    timeMillis = preview.updateAt,
                )
            }
        }

    /** 预览文本：正文压成单行；无正文时按附件/工具类型给占位文案。 */
    private fun previewText(message: UIMessage?): String {
        if (message == null) return ""
        val text = message.toText().trim().replace(Regex("\\s+"), " ")
        if (text.isNotEmpty()) return text
        return when {
            message.hasPart<UIMessagePart.Image>() -> "[图片]"
            message.hasPart<UIMessagePart.Video>() -> "[视频]"
            message.hasPart<UIMessagePart.Audio>() -> "[语音]"
            message.hasPart<UIMessagePart.Document>() -> "[文件]"
            message.getTools().isNotEmpty() -> "[工具调用]"
            else -> ""
        }
    }

    init {
        fetchBots()
        fetchRuntimes()
    }

    fun fetchRuntimes() {
        viewModelScope.launch {
            runCatching { lyfclawChatService.fetchRuntimes() }
                .onSuccess { _runtimes.value = it }
        }
    }

    fun fetchBots() {
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            runCatching { lyfclawChatService.fetchBots() }
                .onSuccess { bots ->
                    _bots.value = bots
                    if (currentBotLabel.value.isBlank() && bots.isNotEmpty()) {
                        settingsStore.update { it.copy(lyfclawBotLabel = bots.first().label) }
                    }
                }
                .onFailure { e -> _error.value = e.message ?: "Failed to fetch bots" }
            _loading.value = false
        }
    }

    fun createBot(
        displayName: String,
        systemPrompt: String,
        runtime: String = "",
        channelTypes: List<String> = listOf("direct"),
        onFailure: (String) -> Unit = {},
    ) {
        viewModelScope.launch {
            runCatching {
                lyfclawChatService.createBot(displayName, systemPrompt, runtime, channelTypes)
            }.onSuccess { fetchBots() }
                .onFailure { e ->
                    val message = e.message ?: "Failed to create bot"
                    _error.value = message
                    onFailure(message)
                }
        }
    }

    fun updateBot(botLabel: String, displayName: String?, systemPrompt: String?, runtime: String? = null) {
        viewModelScope.launch {
            runCatching {
                lyfclawChatService.updateBot(botLabel, displayName, systemPrompt, runtime)
            }.onSuccess { fetchBots() }
                .onFailure { e -> _error.value = e.message ?: "Failed to update bot" }
        }
    }

    fun deleteBot(botLabel: String) {
        viewModelScope.launch {
            runCatching { lyfclawChatService.deleteBot(botLabel) }
                .onSuccess { fetchBots() }
                .onFailure { e -> _error.value = e.message ?: "Failed to delete bot" }
        }
    }

    fun selectBot(bot: LyfclawBot) {
        // 同步写入，不等 viewModelScope（页面可能马上被销毁）
        kotlinx.coroutines.runBlocking {
            settingsStore.update { it.copy(lyfclawBotLabel = bot.label) }
        }
    }

    /** 新建群聊：标题用 bot 显示名，成员按选择顺序，首位是群主。 */
    fun createGroupConversation(
        members: List<Pair<String, String>>,
        onCreated: (Uuid) -> Unit,
        onError: (String) -> Unit = {},
    ) {
        if (members.size < 2) return
        viewModelScope.launch {
            runCatching {
                val assistantId = settingsStore.settingsFlow.value.assistantId
                val conversation = me.rerere.rikkahub.data.model.Conversation.ofId(
                    id = Uuid.random(),
                    assistantId = assistantId,
                ).copy(
                    title = members.joinToString("、") { it.second },
                    config = me.rerere.rikkahub.data.model.ConversationConfig(
                        groupMemberBotLabels = members.map { it.first },
                        lyfclawGroupConversationId = "grp-${Uuid.random()}",
                    ),
                )
                conversationRepo.insertConversation(conversation)
                conversation.id
            }.onSuccess(onCreated)
                .onFailure { e -> onError(e.message ?: "Failed to create group") }
        }
    }

    /** 群重命名：走 ChatService，已打开的聊天页内存 session 同步更新。 */
    fun renameGroup(group: Conversation, newTitleProvider: () -> String) {
        viewModelScope.launch {
            val title = newTitleProvider().trim()
            if (title.isEmpty()) return@launch
            runCatching { chatService.updateTitle(group.id, title) }
        }
    }

    /** 删除群聊。若该群占用了当前 bot 的固定单聊窗口，删除后回调固定 id 以便导航回单聊。 */
    fun deleteGroup(conversationId: Uuid, onDeletedWasCurrentBotWindow: (String?) -> Unit) {
        viewModelScope.launch {
            val settings = settingsStore.settingsFlow.value
            val botLabel = settings.lyfclawBotLabel
            // 固定窗口 id 存在 SharedPreferences（Context 不可在 VM 直接拿），由 UI 层比较后传入回调
            runCatching { chatService.deleteConversation(conversationId) }
                .onFailure { return@launch }
            onDeletedWasCurrentBotWindow(botLabel.takeIf { it.isNotBlank() })
        }
    }
}

/** 会话列表行预览：最后一条消息文本（单行）+ 最近更新时间（epoch 毫秒）。 */
data class ChatPreview(val text: String, val timeMillis: Long)
