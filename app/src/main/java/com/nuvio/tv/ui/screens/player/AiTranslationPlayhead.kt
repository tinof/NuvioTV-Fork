package com.nuvio.tv.ui.screens.player

// Fork-owned; AiSubtitlePlayer.kt calls trackAiPlayhead once per watch tick.

/** Where playback is on the subtitle's own clock: the player's position moved by the audio and subtitle delays. */
internal fun subtitlePlayheadMs(playerPositionMs: Long, audioDelayUs: Long, subtitleDelayUs: Long): Long =
    (playerPositionMs.coerceAtLeast(0L) * 1_000L + audioDelayUs - subtitleDelayUs).coerceAtLeast(0L) / 1_000L

/**
 * Tells a running translation where playback is. Only the add-on cue renderer used to do this, so a track inside
 * the file, or an ASS file that libass draws, was translated from the start of the film whatever was on screen.
 * Main thread.
 */
internal fun PlayerRuntimeController.trackAiPlayhead() {
    val player = _exoPlayer ?: return
    aiSubs.positionMs = subtitlePlayheadMs(player.currentPosition, audioDelayUs.get(), subtitleDelayUs.get())
}
