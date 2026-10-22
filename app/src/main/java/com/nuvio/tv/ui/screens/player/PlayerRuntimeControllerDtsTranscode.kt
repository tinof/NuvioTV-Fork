package com.nuvio.tv.ui.screens.player

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer

/**
 */
internal fun dtsTranscodeNeedsDecoderRecreate(
    ffmpegActive: Boolean,

/**
 * Whether the FFmpeg audio renderer comes before MediaCodec, so it keeps an AAC track when DTS
 * is allowed or refused: "Prefer app decoders", Force AC-3 or a stream that prefers FFmpeg audio.
 */
internal fun ffmpegAudioRendererFirst(fingerprint: ExoConstructionFingerprint?): Boolean =
    fingerprint != null && (
        fingerprint.extensionRendererMode == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER ||
            fingerprint.forceOpticalPassthroughActive ||
            fingerprint.preferFfmpegAudio
        )

/**
 */
internal fun PlayerRuntimeController.recreateDtsTranscodeDecoderIfNeeded() {
    val player = _exoPlayer ?: return
    val renderer = ffmpegAudioRenderer ?: return
    val sink = playbackSpeedAwareAudioSink ?: return
    val source = player.audioFormat ?: return
    // The sink is asked on the playback thread, where Media3 uses it; the message runs after the
    // capability change that triggered this check.
    player.createMessage { _, _ ->
        }
    }.setLooper(player.playbackLooper).send()
}

    if (_exoPlayer !== player || afrQuiesce != TrackAfrQuiesce.NONE) return
    if (C.TRACK_TYPE_AUDIO in player.trackSelectionParameters.disabledTrackTypes) return
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
        .build()
    // A message to the main looper goes through the playback thread's queue, so it runs after the
    // player has acted on the disable above.
    player.createMessage { _, _ ->
        if (_exoPlayer !== player || afrQuiesce != TrackAfrQuiesce.NONE) return@createMessage
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build()
    }.setLooper(Looper.getMainLooper()).send()
}
