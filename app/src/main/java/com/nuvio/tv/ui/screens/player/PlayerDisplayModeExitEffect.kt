package com.nuvio.tv.ui.screens.player

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.nuvio.tv.core.player.FrameRateUtils
import com.nuvio.tv.core.player.PlayerExitSlot
import com.nuvio.tv.data.local.FrameRateMatchingMode

/** Restores the original display mode when the player is left. */
@Composable
internal fun PlayerDisplayModeExitEffect(activity: Activity?, mode: FrameRateMatchingMode, modeLoaded: Boolean) {
    val currentMode by rememberUpdatedState(mode)
    val currentModeLoaded by rememberUpdatedState(modeLoaded)
    DisposableEffect(activity) {
        onDispose {
            if (activity != null) {
                if (AfrUiModeRestore.onClose(currentMode, currentModeLoaded, FrameRateUtils.switchedToOtherSize) ==
                    AfrUiModeRestore.OnClose.SCHEDULE_RESTORE
                ) {
                    PlayerExitSlot.shared.afterRelease {
                        // Delayed on Nvidia until the player surface is gone (see the KDoc).
                        FrameRateUtils.scheduleRestoreOriginalDisplayMode(activity)
                    }
                } else {
                    FrameRateUtils.cleanupDisplayListener()
                    FrameRateUtils.clearOriginalDisplayMode()
                }
            }
        }
    }
    // The release held after Back runs once the screen returned to is up (the fade between screens has ended).
    DisposableEffect(Unit) {
        onDispose { PlayerExitSlot.shared.runSoon(PlayerExitSlot.BY_SCREEN) }
    }
}
