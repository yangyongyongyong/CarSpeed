package com.thomas.carspeed

import android.content.Context

/** 全局音频输出设置：连接车机蓝牙时，仍可强制从手机内置扬声器播放提示音。 */
object AudioOutputSettings {
    const val PREF_FORCE_SPEAKER_OUTPUT = "audio_force_speaker_output"
    const val DEFAULT_FORCE_SPEAKER_OUTPUT = false

    fun isForceSpeakerEnabled(context: Context): Boolean {
        return context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_FORCE_SPEAKER_OUTPUT, DEFAULT_FORCE_SPEAKER_OUTPUT)
    }

    fun save(context: Context, enabled: Boolean) {
        context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_FORCE_SPEAKER_OUTPUT, enabled)
            .apply()
    }
}
