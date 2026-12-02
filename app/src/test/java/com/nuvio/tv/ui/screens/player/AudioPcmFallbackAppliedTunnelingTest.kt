package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PCM fallback follows the tunnelling the player applied, not the preference. */
class AudioPcmFallbackAppliedTunnelingTest {

    @Test
    fun `a stream demoted out of tunnelling keeps the PCM fallback while the preference is on`() {
        val demoted = PlayerUiState(tunnelingEnabled = true, tunnelingApplied = false)
        assertTrue(demoted.audioPcmFallbackAvailable(pcmTried = false))
    }

    @Test
    fun `a tunnelled playback has no PCM fallback`() {
        val tunnelled = PlayerUiState(tunnelingEnabled = true, tunnelingApplied = true)
        assertFalse(tunnelled.audioPcmFallbackAvailable(pcmTried = false))
    }

    @Test
    fun `the fallback is offered once`() {
        val demoted = PlayerUiState(tunnelingEnabled = true, tunnelingApplied = false)
        assertFalse(demoted.audioPcmFallbackAvailable(pcmTried = true))
        assertTrue(PlayerUiState().audioPcmFallbackAvailable(pcmTried = false))
    }
}
