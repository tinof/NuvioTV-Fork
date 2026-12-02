package com.nuvio.tv.core.player

import androidx.media3.common.C
import com.nuvio.tv.data.local.FrameRateMatchingMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ShieldTrailerRateHintTest {

    private val modes = listOf(null, FrameRateMatchingMode.OFF, FrameRateMatchingMode.START, FrameRateMatchingMode.START_STOP)

    @Test fun `on Nvidia a trailer gives no rate hint, whatever the matching setting`() {
        for (mode in modes) {
            assertEquals(
                "mode=$mode",
                C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF,
                ShieldTrailerRateHint.strategy(mode, isNvidia = true, allowSwitch = null)
            )
            assertEquals(
                "mode=$mode, switch 0",
                C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF,
                ShieldTrailerRateHint.strategy(mode, isNvidia = true, allowSwitch = false)
            )
        }
    }

    @Test fun `the switch gives Nvidia upstream's hint back`() {
        for (mode in modes) {
            assertEquals(
                "mode=$mode",
                FrameRateHintPolicy.trailerStrategy(mode),
                ShieldTrailerRateHint.strategy(mode, isNvidia = true, allowSwitch = true)
            )
        }
        assertEquals(
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS,
            ShieldTrailerRateHint.strategy(FrameRateMatchingMode.START_STOP, isNvidia = true, allowSwitch = true)
        )
    }

    @Test fun `other devices follow upstream, with or without the switch`() {
        for (mode in modes) {
            for (switch in listOf(null, true, false)) {
                assertEquals(
                    "mode=$mode switch=$switch",
                    FrameRateHintPolicy.trailerStrategy(mode),
                    ShieldTrailerRateHint.strategy(mode, isNvidia = false, allowSwitch = switch)
                )
            }
        }
    }
}
