package com.thomrnowtea.livetracks.audio

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PerformanceModeControllerTest {
    @Test
    fun permanentFocusLossRequiresAnExplicitTransportStop() {
        assertEquals(
            AudioFocusLoss.PERMANENT,
            audioFocusLoss(AudioManager.AUDIOFOCUS_LOSS),
        )
    }

    @Test
    fun transientAndDuckLossesAreNeverIgnoredDuringAPerformance() {
        assertEquals(
            AudioFocusLoss.TRANSIENT,
            audioFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT),
        )
        assertEquals(
            AudioFocusLoss.TRANSIENT,
            audioFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK),
        )
    }

    @Test
    fun gainDoesNotAutomaticallyResumeTransport() {
        assertNull(audioFocusLoss(AudioManager.AUDIOFOCUS_GAIN))
        assertNull(audioFocusLoss(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT))
    }
}
