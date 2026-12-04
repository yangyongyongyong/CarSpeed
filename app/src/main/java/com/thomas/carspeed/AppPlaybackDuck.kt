package com.thomas.carspeed

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 提示音和播报响的时候，把正在放的音乐暂时压低。
 * 多路提示叠在一起时，要等全部结束才把音乐放开。
 */
internal class PlaybackDuckCounter {
    private var holds = 0

    fun acquire(): Boolean {
        holds += 1
        return holds == 1
    }

    fun release(): Boolean {
        if (holds == 0) return false
        holds -= 1
        return holds == 0
    }
}

internal class DuckToken(
    private val onRelease: () -> Unit
) {
    private val released = AtomicBoolean(false)

    fun release() {
        if (released.compareAndSet(false, true)) onRelease()
    }
}

internal object AppPlaybackDuck {
    private val counter = PlaybackDuckCounter()
    private var manager: AudioManager? = null
    private var request: AudioFocusRequest? = null

    fun mediaAttributes(): AudioAttributes {
        return AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .setLegacyStreamType(AudioManager.STREAM_MUSIC)
            .build()
    }

    fun speechAttributes(context: Context): AudioAttributes {
        val builder = AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        if (AudioOutputRouter.isSpeakerRouteActive()) {
            // 通信用途会跟随 AudioManager 的通信设备，才能稳定切到内置扬声器。
            builder.setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setLegacyStreamType(AudioManager.STREAM_VOICE_CALL)
        } else {
            builder.setUsage(AudioAttributes.USAGE_MEDIA)
                .setLegacyStreamType(AudioManager.STREAM_MUSIC)
        }
        return builder.build()
    }

    fun preferredSpeechStream(): Int {
        return if (AudioOutputRouter.isSpeakerRouteActive()) AudioManager.STREAM_VOICE_CALL
        else AudioManager.STREAM_MUSIC
    }

    fun newToneGenerator(context: Context): ToneGenerator? {
        val stream = preferredSpeechStream()
        return runCatching { ToneGenerator(stream, 100) }.getOrNull()
            ?: if (stream != AudioManager.STREAM_MUSIC) {
                AppDiagnosticLog.log(
                    context,
                    "AudioRoute",
                    "语音通道提示音创建失败，回退媒体提示音"
                )
                runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull()
            } else {
                null
            }
    }

    @Synchronized
    fun acquire(context: Context): DuckToken {
        val route = AudioOutputRouter.acquire(context)
        return try {
            if (counter.acquire()) {
                val audio = context.applicationContext.getSystemService(AudioManager::class.java)
                if (audio != null) {
                    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(mediaAttributes())
                        .setAcceptsDelayedFocusGain(false)
                        .build()
                    audio.requestAudioFocus(focus)
                    manager = audio
                    request = focus
                }
            }
            DuckToken {
                releaseHold()
                route.release()
            }
        } catch (error: Throwable) {
            route.release()
            throw error
        }
    }

    @Synchronized
    private fun releaseHold() {
        if (!counter.release()) return
        val active = request
        val audio = manager
        request = null
        if (active != null && audio != null) {
            runCatching { audio.abandonAudioFocusRequest(active) }
        }
    }
}
