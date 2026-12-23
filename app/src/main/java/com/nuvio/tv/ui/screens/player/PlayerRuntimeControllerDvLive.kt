package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Player

/**
 * Tells the loading thread how much is buffered ahead (ROADMAP DV4.21): a live manifest's edge wait goes by it
 * ([com.nuvio.tv.core.player.LiveEdgeBuffer]). On the player's thread, from the 500 ms progress tick and after every
 * batch of player events, so a seek, a pause and a stall reach it at once. Before the first picture the level is
 * unknown: the start watchdog takes a buffer that stands still for a dead stream. Without live manifests it does
 * nothing.
 */
internal fun PlayerRuntimeController.publishDvLiveBuffer(player: Player) {
    val buffer = dvLiveBuffer ?: return
    buffer.publish(
        ready = hasRenderedFirstFrame && player.playbackState == Player.STATE_READY,
        playing = player.isPlaying,
        positionMs = player.currentPosition,
        bufferedMs = player.bufferedPosition,
    )
}

/**
 * Whether the player loads as fast as the line lets it. A loader that waits on purpose at a live manifest's edge
 * rests, as one with a full buffer does: automatic speed-up would take the draining buffer for a slow line, add
 * downloads and remember the server as slow.
 */
internal fun PlayerRuntimeController.loadsAtLineSpeed(player: Player): Boolean =
    player.isLoading && dvLiveBuffer?.loaderWaits != true
