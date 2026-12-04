package com.thomas.carspeed

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放 App 自己的语音/提示音时，临时把通信音频路由切到手机内置扬声器。
 *
 * 车机正在播放自己的媒体时，手机 A2DP 通道可能无法出声。这里只为一次播报持有
 * 路由，多个声音重叠时引用计数，全部结束后恢复用户原来的音频模式、通信设备和 SCO。
 */
internal object AudioOutputRouter {
    private val lock = Any()
    private var leaseCount = 0
    private var savedState: SavedRouteState? = null

    @Volatile
    private var speakerRouteActive = false

    fun acquire(context: Context): RouteToken {
        if (!AudioOutputSettings.isForceSpeakerEnabled(context)) return RouteToken {}
        val appContext = context.applicationContext
        synchronized(lock) {
            leaseCount += 1
            if (leaseCount == 1) activate(appContext)
        }
        return RouteToken { release(appContext) }
    }

    fun isSpeakerRouteActive(): Boolean = speakerRouteActive

    /** 供 AudioTrack 直接指定输出设备；这是提示音最可靠的扬声器路由方式。 */
    fun speakerOutputDevice(context: Context): AudioDeviceInfo? {
        val audio = context.applicationContext.getSystemService(AudioManager::class.java) ?: return null
        return runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }.getOrNull()
    }

    private fun activate(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val modeBefore = runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (modeBefore != AudioManager.MODE_NORMAL) {
            // 正在通话、响铃或别的 App 占用通信音频时，不抢全局路由。
            AppDiagnosticLog.log(
                context,
                "AudioRoute",
                "强制扬声器跳过：当前音频模式=$modeBefore，避免打断通话"
            )
            return
        }
        val speaker = findCommunicationSpeaker(audio) ?: run {
            AppDiagnosticLog.log(context, "AudioRoute", "强制扬声器失败：未找到内置扬声器")
            return
        }
        val saved = SavedRouteState(
            mode = modeBefore,
            speakerphoneOn = runCatching { audio.isSpeakerphoneOn }.getOrDefault(false),
            communicationDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { audio.communicationDevice }.getOrNull()
            } else {
                null
            },
            bluetoothScoOn = runCatching { audio.isBluetoothScoOn }.getOrDefault(false)
        )
        savedState = saved
        if (saved.bluetoothScoOn) runCatching { audio.stopBluetoothSco() }

        val modeChanged = runCatching {
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            audio.mode == AudioManager.MODE_IN_COMMUNICATION
        }.getOrDefault(false)
        val speakerChanged = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audio.setCommunicationDevice(speaker) }.getOrDefault(false)
        } else {
            runCatching {
                audio.isSpeakerphoneOn = true
                audio.isSpeakerphoneOn
            }.getOrDefault(false)
        }
        speakerRouteActive = modeChanged && speakerChanged
        AppDiagnosticLog.log(
            context,
            "AudioRoute",
            "强制扬声器开始：modeBefore=$modeBefore modeChanged=$modeChanged " +
                "speakerChanged=$speakerChanged scoBefore=${saved.bluetoothScoOn} " +
                "routeActive=$speakerRouteActive"
        )
    }

    private fun release(context: Context) {
        synchronized(lock) {
            if (leaseCount > 0) leaseCount -= 1
            if (leaseCount > 0) return
            val saved = savedState ?: return
            savedState = null
            speakerRouteActive = false
            val audio = context.getSystemService(AudioManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val previous = saved.communicationDevice
                    if (previous == null) audio.clearCommunicationDevice()
                    else audio.setCommunicationDevice(previous)
                }.onFailure {
                    runCatching { audio.clearCommunicationDevice() }
                }
            } else {
                runCatching { audio.isSpeakerphoneOn = saved.speakerphoneOn }
            }
            runCatching { audio.mode = saved.mode }
            if (saved.bluetoothScoOn) runCatching { audio.startBluetoothSco() }
            AppDiagnosticLog.log(
                context,
                "AudioRoute",
                "强制扬声器结束：恢复 mode=${saved.mode} speakerphone=${saved.speakerphoneOn} " +
                    "sco=${saved.bluetoothScoOn}"
            )
        }
    }

    private fun findCommunicationSpeaker(audio: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                audio.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            }.getOrNull()?.let { return it }
        }
        return runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }.getOrNull()
    }

    private data class SavedRouteState(
        val mode: Int,
        val speakerphoneOn: Boolean,
        val communicationDevice: AudioDeviceInfo?,
        val bluetoothScoOn: Boolean
    )
}

internal class RouteToken(
    private val onRelease: () -> Unit
) {
    private val released = AtomicBoolean(false)

    fun release() {
        if (released.compareAndSet(false, true)) onRelease()
    }
}
