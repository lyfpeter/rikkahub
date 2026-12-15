package me.rerere.rikkahub.data.voice

import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File
import java.util.ArrayDeque

/**
 * TTS 播报管理器（2026-12-15，修叠播体验缺陷）：应用级单例队列。
 *
 * 替换此前「每轮 new MediaPlayer 直接 start」的裸播（连续消息**叠播**、
 * 新轮次开始**不打断**）。三个职责：
 * 1. **排队**：同一时刻只播一条，后续入队依序播（轮次 Done 触发的播报天然有序）；
 * 2. **随轮次打断**：新一轮发送开始即清空队列并停播（用户已在对话，旧播报失义）；
 * 3. **与语音气泡互斥**：播报前先请 [VoicePlaybackController.pause]——两套
 *    播放器互不知晓曾导致混音（气泡回放是用户主动行为，优先级高）。
 *
 * 播报仍属旁路体验：入队/播放失败一律静默（`announce` 内部吞），不打断聊天链路。
 * 音频为临时文件字节（后端 `/voice/tts` include_audio 的 base64 产物），
 * 播完/跳过即删，不落库。
 */
class VoiceAnnouncementManager(
    /** 播报临时文件目录（DI 传 context.cacheDir；注入 File 而非 Context 便于 JVM 单测）。 */
    private val cacheDir: File,
) {
    private val queue = ArrayDeque<Announcement>()
    private var player: MediaPlayer? = null
    private var currentFile: File? = null

    /** 轮次开始时由 ChatService 调用：打断当前播报并清空待播队列。 */
    @Synchronized
    fun interruptForNewTurn() {
        queue.clear()
        stopCurrent()
    }

    /**
     * 入队一条播报。串行播放；失败（prepare/start 抛错）静默跳过下一条。
     * @param onBeforePlay 每条开播前的钩子（如暂停语音气泡回放），在主线程外调用。
     */
    fun enqueue(audio: ByteArray, onBeforePlay: () -> Unit = {}) {
        if (audio.isEmpty()) return
        val file = File(cacheDir, "lyfclaw_tts_${System.currentTimeMillis()}.mp3")
        file.writeBytes(audio)
        synchronized(this) {
            queue.add(Announcement(file, onBeforePlay))
            if (player == null) {
                playNextLocked()
            }
        }
    }

    @Synchronized
    private fun playNextLocked() {
        val next = queue.pollFirst()
        if (next == null) {
            stopCurrent()
            return
        }
        stopCurrent()
        onBeforePlayGuarded(next)
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .build(),
            )
            mp.setDataSource(next.file.absolutePath)
            mp.setOnCompletionListener {
                releasePlayerAndNext()
            }
            mp.setOnErrorListener { _, _, _ ->
                releasePlayerAndNext()
                true
            }
            mp.prepare()
            mp.start()
            player = mp
            currentFile = next.file
        } catch (_: Exception) {
            // 播报是旁路：坏一条跳下一条（prepare 等 IO 在 cache 目录，理论不炸）
            next.file.delete()
            playNextLocked()
        }
    }

    /** onCompletion/onError 共用收尾：释放当前并驱动队列。 */
    private fun releasePlayerAndNext() {
        synchronized(this) {
            runCatching { player?.release() }
            player = null
            currentFile?.delete()
            currentFile = null
            playNextLocked()
        }
    }

    private fun stopCurrent() {
        runCatching { player?.release() }
        player = null
        currentFile?.delete()
        currentFile = null
    }

    private fun onBeforePlayGuarded(a: Announcement) {
        runCatching { a.onBeforePlay() }
    }

    private data class Announcement(val file: File, val onBeforePlay: () -> Unit)
}
