package com.nuvio.tv.core.player

import androidx.media3.common.C
import com.nuvio.tv.core.performance.DeviceProfile
import com.nuvio.tv.core.util.DebugSwitches
import com.nuvio.tv.data.local.FrameRateMatchingMode

/**
 * Fork: the frame-rate hint of the trailer player. On Nvidia a trailer never asks the display for a rate; only the
 * film player's own frame-rate matching switches the mode. The Shield runs Android 11, where Media3 has no way to
 * ask for a seamless-only switch, so upstream's "seamless" hint is a plain rate request there, and with the Shield's
 * own "Match frame rate" on, a Home trailer could switch the HDMI mode. Other devices follow upstream's
 * [FrameRateHintPolicy.trailerStrategy]. debug.nuvio.trailer_rate_hint=1 gives Nvidia upstream's hint too.
 */
internal object ShieldTrailerRateHint {

    fun strategy(
        mode: FrameRateMatchingMode?,
        isNvidia: Boolean = DeviceProfile.isNvidia(),
        allowSwitch: Boolean? = DebugSwitches.flag("debug.nuvio.trailer_rate_hint")
    ): Int =
        if (isNvidia && allowSwitch != true) {
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        } else {
            FrameRateHintPolicy.trailerStrategy(mode)
        }
}
