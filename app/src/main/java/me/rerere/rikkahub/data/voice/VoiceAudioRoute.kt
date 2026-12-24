package me.rerere.rikkahub.data.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * 语音通话的音频路由（听筒 / 扬声器）。
 *
 * Android 12（API 31）起 `setSpeakerphoneOn` 已废弃，官方改为
 * `setCommunicationDevice`；部分机型在 `MODE_IN_COMMUNICATION` 下只认新接口。
 * 这里新老接口同时调用：先切通信设备（API 31+），再回退到旧的
 * `isSpeakerphoneOn`（低版本与个别 ROM 仍依赖它）。
 *
 * 调用方需在 Manifest 声明 `android.permission.MODIFY_AUDIO_SETTINGS`，
 * 否则 `setMode` / `setSpeakerphoneOn` 会被系统静默拒绝（路由永远停在听筒）。
 */
internal object VoiceAudioRoute {

    /** 进入通话模式并切到对应路由（true = 扬声器外放，false = 听筒）。 */
    fun apply(audioManager: AudioManager?, speakerOn: Boolean) {
        val am = audioManager ?: return
        runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val targetType = if (speakerOn) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                am.availableCommunicationDevices
                    .firstOrNull { it.type == targetType }
                    ?.let { am.setCommunicationDevice(it) }
            }
        }
        @Suppress("DEPRECATION")
        runCatching { am.isSpeakerphoneOn = speakerOn }
    }

    /** 退出通话模式，清掉通信设备与扬声器标记。 */
    fun reset(audioManager: AudioManager?) {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { am.clearCommunicationDevice() }
        }
        @Suppress("DEPRECATION")
        runCatching { am.isSpeakerphoneOn = false }
        runCatching { am.mode = AudioManager.MODE_NORMAL }
    }
}