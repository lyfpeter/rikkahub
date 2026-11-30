package me.rerere.rikkahub.data.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * 语音气泡的本地音频回放控制器（设计稿 §4.1.1：「点气泡可回放本地音频」）。
 *
 * 全应用同一时刻只播一条语音：内部只持有一个 [MediaPlayer]，切换到另一条时先释放旧的。
 * 播放/暂停/进度都是 Compose 可观察状态，气泡据此绘制播放按钮与波形高亮。
 *
 * 音频是本机 WAV 文件（`file://` URL），**不涉及任何网络或转写**；
 * 转写文本由后端 `/voice/stt` 产出，与回放互相独立。
 */
@Stable
class VoicePlaybackController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    /** 当前正在（或暂停中）加载的音频 URL；null 表示空闲。 */
    var activeUrl by mutableStateOf<String?>(null)
        private set

    /** 是否处于播放态（activeUrl 已就绪且未暂停）。 */
    var isPlaying by mutableStateOf(false)
        private set

    /** 是否处于准备中（已点播放、prepare 尚未完成）。 */
    var isPreparing by mutableStateOf(false)
        private set

    /** 当前播放位置（毫秒）。 */
    var positionMs by mutableStateOf(0L)
        private set

    /** 总时长（毫秒）：优先用播放器上报值，未就绪时回退到气泡携带的时长。 */
    var durationMs by mutableStateOf(0L)
        private set

    private var player: MediaPlayer? = null
    private var tickerJob: Job? = null

    /**
     * 点击气泡：同一段音频在「播放中 → 暂停」「暂停中 → 继续」之间切换；
     * 换一段音频则丢弃旧的、从头播新的。
     */
    fun toggle(url: String, fallbackDurationMs: Long = 0L) {
        if (url == activeUrl && player != null) {
            if (isPlaying) {
                pause()
            } else {
                resume()
            }
            return
        }
        play(url, fallbackDurationMs)
    }

    fun play(url: String, fallbackDurationMs: Long = 0L) {
        releasePlayer()
        activeUrl = url
        positionMs = 0L
        durationMs = fallbackDurationMs.coerceAtLeast(0L)
        isPreparing = true
        isPlaying = false

        val created = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setOnPreparedListener { mp ->
                    this@VoicePlaybackController.isPreparing = false
                    this@VoicePlaybackController.durationMs =
                        mp.duration.toLong().takeIf { it > 0 } ?: fallbackDurationMs
                    mp.start()
                    this@VoicePlaybackController.isPlaying = true
                    this@VoicePlaybackController.startTicker()
                }
                setOnCompletionListener {
                    this@VoicePlaybackController.isPlaying = false
                    this@VoicePlaybackController.positionMs = this@VoicePlaybackController.durationMs
                    this@VoicePlaybackController.stopTicker()
                }
                setOnErrorListener { _, _, _ ->
                    this@VoicePlaybackController.isPreparing = false
                    this@VoicePlaybackController.isPlaying = false
                    this@VoicePlaybackController.stopTicker()
                    true
                }
                setDataSource(context, url.toVoiceUri())
                prepareAsync()
            }
        }.getOrNull()

        if (created == null) {
            isPreparing = false
            activeUrl = null
            return
        }
        player = created
    }

    private fun resume() {
        val mp = player ?: return
        // 播完之后再点：MediaPlayer 会从头重播，进度也归零
        if (durationMs > 0 && positionMs >= durationMs) positionMs = 0L
        runCatching { mp.start() }
        isPlaying = true
        startTicker()
    }

    fun pause() {
        val mp = player ?: return
        runCatching { mp.pause() }
        isPlaying = false
        positionMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(positionMs)
        stopTicker()
    }

    /** 停止并释放当前音频（列表销毁 / 页面切走时调用）。 */
    fun release() {
        stopTicker()
        releasePlayer()
        activeUrl = null
        isPlaying = false
        isPreparing = false
        positionMs = 0L
        durationMs = 0L
    }

    private fun releasePlayer() {
        player?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        player = null
    }

    private fun startTicker() {
        stopTicker()
        tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive && isPlaying) {
                positionMs = runCatching { player?.currentPosition?.toLong() }.getOrNull() ?: positionMs
                delay(80)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }
}

/**
 * 把气泡里的音频地址转成 [MediaPlayer] 可用的 [Uri]：
 * - `file:///...` / 裸绝对路径 → 按本地文件处理；
 * - 其余（`content://` 等）原样交给系统。
 */
private fun String.toVoiceUri(): Uri =
    when {
        startsWith("content://") -> Uri.parse(this)
        startsWith("file://") -> Uri.fromFile(File(substringAfter("file://")))
        startsWith("/") -> Uri.fromFile(File(this))
        else -> Uri.parse(this)
    }
