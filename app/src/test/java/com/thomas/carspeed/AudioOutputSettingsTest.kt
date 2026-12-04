package com.thomas.carspeed

import org.junit.Assert.assertFalse
import org.junit.Test

class AudioOutputSettingsTest {
    @Test
    fun forcing_phone_speaker_is_opt_in() {
        assertFalse(AudioOutputSettings.DEFAULT_FORCE_SPEAKER_OUTPUT)
    }
}
