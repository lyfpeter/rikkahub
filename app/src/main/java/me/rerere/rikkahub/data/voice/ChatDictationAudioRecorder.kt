package me.rerere.rikkahub.data.voice

import java.io.File

/**
 * 后端回退听写用的录音抽象：只负责「录 → 停 → 给文件」，
 * 转写由调用方（[ServerChatDictationRecognizer]）经后端完成。
 *
 * 抽出接口是为了让回退识别器可在纯 JVM 单测里用 fake 驱动（[VoiceAudioRecorder] 依赖 AudioRecord）。
 */
interface ChatDictationAudioRecorder {
    /** 开始采集；初始化失败可直接抛异常。 */
    fun start()

    /** 结束采集并返回 WAV 文件；无有效音频返回 null。 */
    suspend fun stopRecording(): File?

    /** 同步释放（取消 / 组件销毁路径，不能依赖协程调度）。 */
    fun release()
}

/** [ChatDictationAudioRecorder] 到现有 [VoiceAudioRecorder] 的适配。 */
class VoiceAudioRecorderDictationRecorder(
    private val recorder: VoiceAudioRecorder,
) : ChatDictationAudioRecorder {
    override fun start() = recorder.start()

    override suspend fun stopRecording(): File? = recorder.stop()?.file

    override fun release() = recorder.release()
}
