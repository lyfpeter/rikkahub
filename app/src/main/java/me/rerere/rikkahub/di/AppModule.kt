package me.rerere.rikkahub.di

import com.google.firebase.Firebase
import com.google.firebase.analytics.analytics
import com.google.firebase.crashlytics.crashlytics
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.service.ChatFloatingTracker
import me.rerere.rikkahub.service.ChatNotificationManager
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.FcmTokenManager
import me.rerere.rikkahub.service.LyfclawPushManager
import me.rerere.rikkahub.ui.floating.ChatFloatingWindows
import me.rerere.rikkahub.utils.EmojiData
import me.rerere.rikkahub.utils.EmojiUtils
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.SoundEffectPlayer
import me.rerere.rikkahub.utils.UpdateChecker
import org.koin.dsl.module

val appModule = module {
    single<Json> { JsonInstant }

    single {
        AppEventBus()
    }

    single {
        UpdateChecker(
            client = get(),
            appScope = get(),
            settingsStore = get(),
            capabilitiesClient = get(),
        )
    }

    single {
        AppScope()
    }

    single<EmojiData> {
        EmojiUtils.loadEmoji(get())
    }

    single {
        Firebase.crashlytics
    }

    single {
        Firebase.analytics
    }

    single {
        SoundEffectPlayer(get())
    }

    // 生成通知与业务解耦：ChatService 只发事件，通知由这里消费；
    // createdAtStart 保证进程启动即订阅，否则后台生成的事件会因无订阅者而丢失
    single(createdAtStart = true) {
        ChatNotificationManager(
            context = get(),
            appScope = get(),
            eventBus = get(),
            settingsStore = get(),
        )
    }

    // ChatService 只在后台才用到，延迟创建
    single {
        ChatFloatingTracker(
            appScope = get(),
            lazyChatService = lazy { get() },
            settingsStore = get(),
        )
    }

    // 同上，进程启动即开始监听前后台切换
    single(createdAtStart = true) {
        ChatFloatingWindows(
            context = get(),
            appScope = get(),
            tracker = get(),
            lazyChatService = lazy { get() },
        )
    }

    // TTS 播报队列（应用级单例：连续消息排队播、新轮次打断、播完释放）
    single {
        me.rerere.rikkahub.data.voice.VoiceAnnouncementManager(
            cacheDir = get<android.content.Context>().cacheDir
        )
    }

    single {
        ChatService(
            context = get(),
            appScope = get(),
            appEventBus = get(),
            settingsStore = get(),
            conversationRepo = get(),
            filesManager = get(),
            folderRepository = get(),
            lyfclawChatService = get(),
            lazyPushManager = lazy { get<LyfclawPushManager>() },
            outboxManager = get(),
            lyfclawSnapshotCacheDao = get(),
            voiceAnnouncementManager = get(),
        )
    }

    // lyfclaw 后台推送：进程启动即检查开关并启动常驻订阅
    single(createdAtStart = true) {
        LyfclawPushManager(
            appScope = get(),
            settingsStore = get(),
            lazyChatService = lazy { get() },
            context = get(),
            appEventBus = get(),
        ).also { it.start() }
    }

    // FCM token 注册：进程启动时检查 lyfclaw 登录状态并注册 FCM token
    single(createdAtStart = true) {
        FcmTokenManager(
            appScope = get(),
            settingsStore = get(),
            authClient = get(),
        ).also { it.start() }
    }
}
