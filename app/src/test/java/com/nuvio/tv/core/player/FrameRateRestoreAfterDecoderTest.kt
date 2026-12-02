package com.nuvio.tv.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRateRestoreAfterDecoderTest {

    @Test
    fun aDelayedRestoreRuns_whenNothingChanged() {
        assertTrue(FrameRateUtils.restoreStillWanted(askedAtSchedule = 1_000L, askedNow = 1_000L, activityGone = false))
    }

    @Test
    fun aModeAnotherFilmAskedFor_isLeftAlone() {
        assertFalse(FrameRateUtils.restoreStillWanted(askedAtSchedule = 1_000L, askedNow = 1_450L, activityGone = false))
    }

    @Test
    fun noRestore_onceTheActivityIsGone() {
        assertFalse(FrameRateUtils.restoreStillWanted(askedAtSchedule = 1_000L, askedNow = 1_000L, activityGone = true))
    }

    // Fork: the Nvidia switch-back after Stop also waits for the decoder (scheduleRestoreOriginalDisplayMode).

    @Test
    fun theSwitchBackWaitsForTheDecoder_unlessTheSwitchTurnsItOff() {
        assertTrue(FrameRateUtils.restoreWaitsForDecoder(null))
        assertTrue(FrameRateUtils.restoreWaitsForDecoder(true))
        assertFalse(FrameRateUtils.restoreWaitsForDecoder(false))
    }

    @Test
    fun aPlayerThatAttachesDuringTheDecoderWait_cancelsTheRestore_evenWithoutPlanningAMode() {
        val token = FrameRateUtils.newRestoreToken()
        val stillCurrent = { FrameRateUtils.isRestoreCurrent(token) }
        assertTrue(stillCurrent())

        FrameRateUtils.cancelPendingRestore()

        // No film asked for a mode, so upstream's own check would still let the restore through.
        assertTrue(FrameRateUtils.restoreStillWanted(askedAtSchedule = 1_000L, askedNow = 1_000L, activityGone = false))
        assertFalse(stillCurrent())
    }
}
