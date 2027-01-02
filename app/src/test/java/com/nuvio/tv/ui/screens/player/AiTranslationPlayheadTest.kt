package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

class AiTranslationPlayheadTest {
    @Test
    fun `the playhead follows the player's position and both delays`() {
        assertEquals(4_200_000L, subtitlePlayheadMs(4_200_000L, 0L, 0L))
        assertEquals(61_500L, subtitlePlayheadMs(60_000L, audioDelayUs = 500_000L, subtitleDelayUs = -1_000_000L))
        assertEquals(58_000L, subtitlePlayheadMs(60_000L, audioDelayUs = 0L, subtitleDelayUs = 2_000_000L))
        assertEquals(0L, subtitlePlayheadMs(500L, audioDelayUs = 0L, subtitleDelayUs = 3_000_000L))
        assertEquals(0L, subtitlePlayheadMs(-5L, 0L, 0L))
    }
}
