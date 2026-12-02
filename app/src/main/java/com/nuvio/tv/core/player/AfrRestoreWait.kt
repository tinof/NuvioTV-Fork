package com.nuvio.tv.core.player

import kotlinx.coroutines.delay

/**
 * A new playback that plans its display mode while the switch-back of the last one is still on its way
 * would plan against the content mode the display is leaving. For a title of the same rate that plan
 * says "keep", the window goes on asking for the UI mode, and the title plays at the UI rate (B1).
 * [FrameRateUtils.matchFrameRateAndWait] therefore waits here, off the main thread, until the display
 * reports the switch-back, and only then plans. Pure logic: the mode reader and the clock come in.
 */
internal object AfrRestoreWait {
    /** Counted from the moment the switch-back was issued; the bound a forward switch gets too. */
    const val TIMEOUT_MS = 4_000L
    const val POLL_MS = 60L
    const val STABLE_POLLS = 2

    enum class Outcome { REACHED, TIMED_OUT, STOOD_DOWN }

    /**
     * The mode a switch-back still waits for: one was issued, the window still asks for it, the display
     * reports another mode, and it was issued less than [timeoutMs] ago. Null otherwise.
     */
    fun pendingModeId(
        restoreModeId: Int?,
        windowModeId: Int,
        displayModeId: Int,
        issuedAtElapsed: Long,
        nowElapsed: Long,
        timeoutMs: Long = TIMEOUT_MS
    ): Int? {
        if (restoreModeId == null) return null
        if (windowModeId != restoreModeId) return null
        if (displayModeId == restoreModeId) return null
        if (remainingMs(issuedAtElapsed, nowElapsed, timeoutMs) <= 0L) return null
        return restoreModeId
    }

    /** What is left of the wait for a switch-back issued at [issuedAtElapsed]; never negative. */
    fun remainingMs(issuedAtElapsed: Long, nowElapsed: Long, timeoutMs: Long = TIMEOUT_MS): Long =
        (issuedAtElapsed + timeoutMs - nowElapsed).coerceAtLeast(0L)

    /**
     * Polls [readModeId] until it reports [modeId] [stablePolls] times in a row, [stoodDown] turns true
     * (a newer playback or a close owns the display now), or [deadlineElapsed] passes.
     */
    suspend fun await(
        modeId: Int,
        deadlineElapsed: Long,
        readModeId: () -> Int?,
        stoodDown: () -> Boolean,
        nowElapsed: () -> Long,
        pollMs: Long = POLL_MS,
        stablePolls: Int = STABLE_POLLS
    ): Outcome {
        var stable = 0
        while (nowElapsed() < deadlineElapsed) {
            if (stoodDown()) return Outcome.STOOD_DOWN
            if (readModeId() == modeId) {
                stable += 1
                if (stable >= stablePolls) return Outcome.REACHED
            } else {
                stable = 0
            }
            delay(pollMs)
        }
        return Outcome.TIMED_OUT
    }

    /**
     * Null: stand down, plan nothing. True: the switch-back landed, which the callers count as a mode
     * change. False: plan against the display as it is now, as before this wait existed.
     */
    fun conclude(outcome: Outcome, stillOwner: Boolean): Boolean? = when {
        !stillOwner -> null
        outcome == Outcome.STOOD_DOWN -> null
        outcome == Outcome.REACHED -> true
        else -> false
    }
}
