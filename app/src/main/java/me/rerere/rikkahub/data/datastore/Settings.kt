package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.sync.s3.S3Config
import me.rerere.rikkahub.ui.theme.CustomTheme
import me.rerere.rikkahub.ui.theme.PresetThemes
import kotlin.uuid.Uuid

/** 连接 lyfclaw 后端的默认服务地址。 */
const val DEFAULT_LYFCLAW_BASE_URL = "https://lyfclaw.asia"

/** 本机 lyfclaw 服务地址（LAN IP + admin/tenant 端口），登录页做成快捷选项。 */
const val LOCAL_LYFCLAW_BASE_URL = "http://192.168.1.7:8000"

/** 内网测试服务器地址，登录页做成快捷选项。 */
const val TEST_LYFCLAW_BASE_URL = "http://10.2.102.129:8000"

/** 第二台内网测试服务器地址（网关监听 8001），登录页做成快捷选项。 */
const val TEST2_LYFCLAW_BASE_URL = "http://10.2.106.146:8001"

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
    val enableSuggestion: Boolean = true,
    val ocrModelId: Uuid = Uuid.random(),
    val assistantId: Uuid = DEFAULT_ASSISTANT_ID,
    // 本地模型/提供商清单：客户端已不再本地发起模型请求，这里只保留历史配置以便展示与迁移
    val providers: List<ProviderSetting> = emptyList(),
    val assistants: List<Assistant> = DEFAULT_ASSISTANTS,
    val assistantTags: List<Tag> = emptyList(),
    val webDavConfig: WebDavConfig = WebDavConfig(),
    val s3Config: S3Config = S3Config(),
    // RemoteFileStore 上传临时素材用的桶，和备份的 s3Config 互不影响；items 字段在这里不使用
    val uploadS3Config: S3Config = S3Config(),
    val modeInjections: List<PromptInjection.ModeInjection> = emptyList(),
    val lorebooks: List<Lorebook> = emptyList(),
    val quickMessages: List<QuickMessage> = emptyList(),
    val backupReminderConfig: BackupReminderConfig = BackupReminderConfig(),
    val sponsorAlertDismissedAt: Int = 0,
    // T6: lyfclaw 后端对接配置
    val lyfclawBaseUrl: String = DEFAULT_LYFCLAW_BASE_URL,
    val lyfclawToken: String? = null,
    /** native 登录返回的 refresh_token，用于 access token 过期时静默续期。 */
    val lyfclawRefreshToken: String? = null,
    val lyfclawUsername: String = "",
    /** 当前选用的 lyfclaw bot 标签；为空时自动取后端列表第一个 */
    val lyfclawBotLabel: String = "",
    /** 已启用的第三方 MCP 服务 ID 集合 */
    val enabledMcpServices: Set<String> = emptySet(),
    /**
     * lyfclaw 后台推送：启用后常驻前台 Service 维持 SSE 连接，
     * 后台也能收到定时任务消息并弹出通知。需要 lyfclaw 已启用。
     */
    val lyfclawBackgroundPush: Boolean = false,
    /**
     * lyfclaw 回复语音播报（12-08 direct-media）：回复完成后把正文文本交给后端
     * `/voice/tts` 合成（服务端 STT/TTS 用 REST API），客户端下载音频并播放。
     */
    val lyfclawVoiceReply: Boolean = false,
    /**
     * 语音输入模式（voice-live-full-duplex §10 决策点 3，双模式并存）：
     * `Chained` = 阶梯式（录音→后端 STT→文字轮次→TTS 播报，默认）；
     * `Live` = GPT-Live 全双工（WebRTC 直连实时对话，需后端配 Live provider）。
     */
    val lyfclawVoiceMode: VoiceMode = VoiceMode.CHAINED,
) {
    /**
     * 是否已登录 lyfclaw 服务端（baseUrl 已填 + token 在手）。
     *
     * 语义史：App 曾是「双模式」（本地 AgentLoop ↔ lyfclaw SSE），此位置本是个
     * 模式开关；2026-11-30「全量瘦客户端」收敛后本地执行栈已删（-133 文件 / -42k 行），
     * 它**不再是模式开关**，只是登录态守卫——未登录时聊天/订阅/推送等网络路径全部跳过。
     */
    val isLyfclawLoggedIn: Boolean get() = lyfclawBaseUrl.isNotBlank() && lyfclawToken != null

    /** [isLyfclawLoggedIn] 的历史名（"enabled" 暗示可关的模式开关，语义已不准）。 */
    @Deprecated("语义已收敛为登录态，用 isLyfclawLoggedIn", ReplaceWith("isLyfclawLoggedIn"))
    @Suppress("DEPRECATION_ERROR")
    val isLyfclawEnabled: Boolean get() = isLyfclawLoggedIn
    companion object {
        // 构造一个用于初始化的settings, 但它不能用于保存，防止使用初始值存储
        fun dummy() = Settings(init = true)
    }
}

@Serializable
enum class VoiceMode {
    @SerialName("chained")
    CHAINED,

    @SerialName("live")
    LIVE,
}

@Serializable
data class NetworkSetting(
    val userAgent: String = "",
    val proxyUrl: String = "",
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val enableAutoRetry: Boolean = true,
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
    val fontSizeRatio: Float = 1.0f,
    val enableMessageGenerationHapticEffect: Boolean = false,
    val skipCropImage: Boolean = true,
    val enableNotificationOnMessageGeneration: Boolean = false,
    val enableLiveUpdateNotification: Boolean = false,
    val enableFloatingChatWindow: Boolean = false,
    val codeBlockAutoWrap: Boolean = false,
    val codeBlockAutoCollapse: Boolean = false,
    val showLineNumbers: Boolean = false,
    val pasteLongTextAsFile: Boolean = false,
    val pasteLongTextThreshold: Int = 1000,
    val sendOnEnter: Boolean = false,
    val enableAutoScroll: Boolean = true,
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
