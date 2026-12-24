package me.rerere.rikkahub.data.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * 语音通话的音频路由（听筒 / 扬声器 / 蓝牙）。
 *
 * Android 12（API 31）起 `setSpeakerphoneOn` 已废弃，官方改为
 * `setCommunicationDevice`；部分机型在 `MODE_IN_COMMUNICATION` 下只认新接口。
 * 这里新老接口同时调用：先切通信设备（API 31+），再回退到旧的
 * `isSpeakerphoneOn`（低版本与个别 ROM 仍依赖它）。
 *
 * 蓝牙：未强制扬声器时优先路由到已连接的蓝牙通话设备（SCO / BLE Headset），
 * 并 `startBluetoothSco()` 建立 SCO 链路；退出时 `stopBluetoothSco()`。
 * API 31+ 操作蓝牙需 `BLUETOOTH_CONNECT` 权限，未授权时静默回退内置设备。
 *
 * 调用方需在 Manifest 声明 `android.permission.MODIFY_AUDIO_SETTINGS`，
 * 否则 `setMode` / `setSpeakerphoneOn` 会被系统静默拒绝（路由永远停在听筒）。
 */
internal object VoiceAudioRoute {

    private var scoStarted = false

    /** 进入通话模式并切到对应路由（true = 强制扬声器外放，false = 蓝牙优先/听筒）。 */
    fun apply(audioManager: AudioManager?, speakerOn: Boolean) {
        val am = audioManager ?: return
        runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = runCatching { am.availableCommunicationDevices }.getOrDefault(emptyList())
            val btDevice = devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            val target = when {
                speakerOn -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                btDevice != null -> btDevice
                else -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            }
            if (!speakerOn && btDevice != null) {
                runCatching {
                    am.startBluetoothSco()
                    scoStarted = true
                }
            }
            target?.let { runCatching { am.setCommunicationDevice(it) } }
        }
        @Suppress("DEPRECATION")
        runCatching { am.isSpeakerphoneOn = speakerOn }
    }

    /** 退出通话模式，清掉通信设备、蓝牙 SCO 与扬声器标记。 */
    fun reset(audioManager: AudioManager?) {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { am.clearCommunicationDevice() }
        }
        if (scoStarted) {
            runCatching { am.stopBluetoothSco() }
            scoStarted = false
        }
        @Suppress("DEPRECATION")
        runCatching { am.isSpeakerphoneOn = false }
        runCatching { am.mode = AudioManager.MODE_NORMAL }
    }
}