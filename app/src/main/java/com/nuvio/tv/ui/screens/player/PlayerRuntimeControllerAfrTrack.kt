@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.os.Build
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import com.nuvio.tv.core.performance.DeviceProfile
import com.nuvio.tv.core.player.FrameRateUtils
import com.nuvio.tv.core.util.DebugSwitches
import com.nuvio.tv.data.local.FrameRateMatchingMode
import com.nuvio.tv.data.local.InternalPlayerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Absolute ceiling on the whole track-AFR step: the mode switch wait (up to 4 s), the settle wait
// (AfrSettle cap, from the settle floor) and a margin. Timer-released, so it cannot deadlock startup.
// On Nvidia the settle wait counts from the stabilized switch, not the request, so it can start
// late in the switch wait; the larger margin keeps the deadline from cutting it short (B5).
// A switch-back of the last playback still on its way adds its remaining wait (AfrRestoreWait).
private const val TRACK_AFR_SWITCH_WAIT_MS = 4_000L
private const val TRACK_AFR_MARGIN_MS = 1_000L
private const val TRACK_AFR_MARGIN_NVIDIA_MS = 2_000L

internal fun trackAfrDeadlineMs(
    userDelayMs: Long,
    floorMs: Long = com.nuvio.tv.core.player.AfrSettle.MIN_SETTLE_MS,
    nvidia: Boolean = DeviceProfile.isNvidia()
): Long =
    TRACK_AFR_SWITCH_WAIT_MS + com.nuvio.tv.core.player.AfrSettle.capMs(userDelayMs, floorMs) +
        if (nvidia) TRACK_AFR_MARGIN_NVIDIA_MS else TRACK_AFR_MARGIN_MS

// Shorter hold on Nvidia boxes, so the Shield starts sooner after a switch. 600 and
// 1200 ms both started a 25 fps DTS-HD title cleanly three times; 600 starts sooner (Q2.5).
private const val TRACK_AFR_SETTLE_HOLD_NVIDIA_MS = 600L

// Ceiling for the debug.nuvio.afr_settle_ms test switch. trackAfrDeadlineMs grows with the
// floor, so the deadline still covers the mode-switch wait and the whole settle wait.
private const val TRACK_AFR_SETTLE_HOLD_MAX_MS = 4_000L

/**
 * Minimum settle hold after a real switch (the [com.nuvio.tv.core.player.AfrSettle] floor), on
 * this path and the preflight one (beginAfrSettleHold): 0.6 s on Nvidia, upstream's 2 s elsewhere.
 * `adb shell setprop debug.nuvio.afr_settle_ms <ms>` overrides it for A/B tests.
 */
internal fun trackAfrSettleHoldMs(overrideMs: Int?, manufacturer: String? = Build.MANUFACTURER): Long =
    overrideMs?.toLong()?.coerceIn(0L, TRACK_AFR_SETTLE_HOLD_MAX_MS)
        ?: if (DeviceProfile.isNvidia(manufacturer)) {
            TRACK_AFR_SETTLE_HOLD_NVIDIA_MS
        } else {
            com.nuvio.tv.core.player.AfrSettle.MIN_SETTLE_MS
        }

/**
 * Where the settle hold counts from. On Nvidia, with no debug.nuvio.afr_settle_ms set, from the
 * stabilized switch (as measured in Q2.5); otherwise from the request, as upstream does.
 */
internal fun afrSettleAnchorElapsed(
    fromStable: Boolean = DeviceProfile.isNvidia() && DebugSwitches.int("debug.nuvio.afr_settle_ms") == null
): Long = if (fromStable) {
    maxOf(FrameRateUtils.lastSwitchStableAtElapsed, FrameRateUtils.lastSwitchRequestedAtElapsed)
} else {
    FrameRateUtils.lastSwitchRequestedAtElapsed
}

/** What the track-AFR step takes down across the display-mode switch. */
internal enum class TrackAfrQuiesce {
    NONE,
    /** Audio only: the live AudioTrack is released before HDMI tears the output down. */
    AUDIO,
    /** Audio and video in one step: both renderers leave the tunnel and rejoin it together. */
    AUDIO_AND_VIDEO
}

/**
 * What to quiesce across a track-AFR display-mode switch. Without tunnelling, audio alone.
 * Under tunnelling, audio alone would move the video renderer out of the tunnel and back, so
 * nothing is touched, except a TrueHD / DTS-HD track on Nvidia, where audio and video go down
 * together. A stream already playing without audio is never touched.
 *
 * debug.nuvio.afr_quiesce_av=1 takes audio and video down for any TrueHD / DTS-HD track,
 * tunnelled or not (on the Shield tunnelling may never apply). =0 turns the Nvidia
 * default off; without tunnelling that still leaves the audio-only quiesce.
 */
internal fun trackAfrQuiesce(
    audioDisabled: Boolean,
    tunnelingApplied: Boolean,
    losslessAudio: Boolean,
    avSwitch: Boolean?,
    manufacturer: String? = Build.MANUFACTURER
): TrackAfrQuiesce = when {
    audioDisabled -> TrackAfrQuiesce.NONE
    losslessAudio && avSwitch == true -> TrackAfrQuiesce.AUDIO_AND_VIDEO
    !tunnelingApplied -> TrackAfrQuiesce.AUDIO
    losslessAudio && (avSwitch ?: DeviceProfile.isNvidia(manufacturer)) -> TrackAfrQuiesce.AUDIO_AND_VIDEO
    else -> TrackAfrQuiesce.NONE
}

/** Sample MIME type of the selected audio track, or null. */
internal fun selectedAudioMimeType(tracks: Tracks): String? {
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (i in 0 until group.length) {
            if (group.isTrackSelected(i)) return group.getTrackFormat(i).sampleMimeType
        }
    }
    return null
}

/**
 * True while track-AFR has audio and video both off. Track and READY callbacks in that
 * window see a player without its A/V renderers and must not act on it.
 */
internal val PlayerRuntimeController.afrAvQuiesceInFlight: Boolean
    get() = afrQuiesce == TrackAfrQuiesce.AUDIO_AND_VIDEO

/**
 * Sets the UI flags a track change reports, except while audio and video are both off for a
 * track-AFR mode switch ([avQuiesceInFlight]): that selection has no video and no tunnelling,
 * so the flags keep the values of the real selection, which returns when the quiesce ends (B4).
 */
internal fun PlayerUiState.withTrackSelectionFlags(
    avQuiesceInFlight: Boolean,
    isHdrVideo: Boolean = this.isHdrVideo,
    tunnelingApplied: Boolean = this.tunnelingApplied
): PlayerUiState =
    if (avQuiesceInFlight) this else copy(isHdrVideo = isHdrVideo, tunnelingApplied = tunnelingApplied)

/** Forgets the quiesce without touching the player (its track parameters are being rebuilt). */
internal fun PlayerRuntimeController.dropTrackAfrQuiesce() {
    afrQuiesce = TrackAfrQuiesce.NONE
    afrQuiescePlayer = null
    afrQuiesceGeneration = -1
}

/**
 * Re-enables what the track-AFR quiesce disabled, on the player it was disabled on; with
 * [generation], only when that stream's coroutine set it. After an audio-and-video quiesce,
 * [reseek] seeks to the current position: the renderers rejoin from a clean position and the
 * player passes through BUFFERING to a READY that the start path can act on. Main thread.
 */
internal fun PlayerRuntimeController.endTrackAfrQuiesce(generation: Int? = null, reseek: Boolean = true) {
    val mode = afrQuiesce
    if (mode == TrackAfrQuiesce.NONE) return
    if (generation != null && generation != afrQuiesceGeneration) return
    val player = afrQuiescePlayer
    if (player == null || _exoPlayer !== player) {
        dropTrackAfrQuiesce()
        return
    }
    val builder = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
    if (mode == TrackAfrQuiesce.AUDIO_AND_VIDEO) builder.setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
    player.trackSelectionParameters = builder.build()
    // The seek's callbacks run inside seekTo, while the player still reports the both-off
    // selection (no video track, no tunnelling); the quiesce stays marked until it returns
    // so they stand down. Without tunnelling, the re-enabled video renderer draws a new first
    // frame after the seek, so onRenderedFirstFrame still starts held playback.
    if (mode == TrackAfrQuiesce.AUDIO_AND_VIDEO && reseek) player.seekTo(player.currentPosition)
    dropTrackAfrQuiesce()
}

// How long playback waits to learn the rate of an MKV or TS that declares none.
private const val UNDECLARED_RATE_PROBE_TIMEOUT_MS = 6_000L
// The playback stream's own sample times usually arrive first; the separate probe opens a second connection.
private const val UNDECLARED_RATE_TIMING_HEAD_START_MS = 2_500L

/**
 * What the film carries, for "Use another resolution if needed". Dolby Vision counts from the sample type or any
 * Dolby Vision entry in the codecs string (an HEVC track with a dvvC box, a manifest listing both). An HEVC, AV1 or
 * VP9 track without colour data stays unknown.
 */
internal fun filmDynamicRange(format: Format): FrameRateUtils.FilmDynamicRange =
    filmDynamicRange(format.sampleMimeType, format.codecs, PlaybackVideoColorTransfer.of(format))

private val DOLBY_VISION_CODECS = Regex("""(?:^|,)\s*(?:dvhe|dvh1|dvav|dva1|dav1)\.""")

internal fun filmDynamicRange(sampleMimeType: String?, codecs: String?, colorTransfer: Int): FrameRateUtils.FilmDynamicRange = when {
    sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
        DOLBY_VISION_CODECS.containsMatchIn(codecs.orEmpty().lowercase()) -> FrameRateUtils.FilmDynamicRange.DOLBY_VISION
    colorTransfer == C.COLOR_TRANSFER_ST2084 -> FrameRateUtils.FilmDynamicRange.HDR10
    colorTransfer == C.COLOR_TRANSFER_HLG -> FrameRateUtils.FilmDynamicRange.HLG
    colorTransfer != Format.NO_VALUE -> FrameRateUtils.FilmDynamicRange.SDR
    sampleMimeType == MimeTypes.VIDEO_H265 || sampleMimeType == MimeTypes.VIDEO_AV1 ||
        sampleMimeType == MimeTypes.VIDEO_VP9 -> FrameRateUtils.FilmDynamicRange.UNKNOWN
    else -> FrameRateUtils.FilmDynamicRange.SDR
}

/**
 * MKV stores the rate only as an optional DefaultDuration, and the H.264 header can't stand in for it. Media3's TS
 * reader never fills in a rate, so broadcast recordings always arrive without one.
 */
internal fun needsProbeForUndeclaredRate(frameRate: Float, containerMimeType: String?): Boolean =
    frameRate <= 0f &&
        (containerMimeType == MimeTypes.VIDEO_MATROSKA || containerMimeType == MimeTypes.VIDEO_WEBM ||
            containerMimeType == MimeTypes.VIDEO_MP2T)

/**
 * The file declares no frame rate, so the track format alone can't drive the switch. With playback held it takes the
 * rate from the playback stream's own sample times, and only if those are slow also runs the same probe as the MPV
 * path; the first answer goes to [maybeRunTrackFormatAfr], which also saves it for the next play. Without a result in
 * time, playback just starts.
 */
internal fun PlayerRuntimeController.maybeRunTrackAfrForUndeclaredRate(format: Format) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    if (currentInternalPlayerEngine != InternalPlayerEngine.EXOPLAYER) return
    if (!needsProbeForUndeclaredRate(format.frameRate, format.containerMimeType)) return
    // A live TS gives its sample times in real time, so the wait would hold every channel start back.
    if (format.containerMimeType == MimeTypes.VIDEO_MP2T && (_exoPlayer?.duration ?: C.TIME_UNSET) == C.TIME_UNSET) return
    if (trackAfrAttemptedForCurrentStream || afrModeAppliedPreStart) return
    if (_uiState.value.frameRateMatchingMode == FrameRateMatchingMode.OFF || com.nuvio.tv.core.formatcheck.FormatCheckSession.active) return
    if (_uiState.value.afrProbeRunning) return
    if (hasRenderedFirstFrame && _exoPlayer?.isPlaying == true) {
        trackAfrAttemptedForCurrentStream = true
        return
    }
    if (currentHostActivity() == null) return

    trackAfrAttemptedForCurrentStream = true
    afrTrackSwitchInFlight = true
    StartSteps.begin("afr_rate_probe")
    _exoPlayer?.playWhenReady = false
    val startGeneration = afrTrackGeneration
    val url = currentStreamUrl
    val headers = FrameRateUtils.streamHeadersForAfrProbe(currentHeaders)
    val mimeType = currentStreamMimeType
    val filename = currentFilename

    scope.launch {
        var switchStarted = false
        try {
            val timed = withTimeoutOrNull(UNDECLARED_RATE_TIMING_HEAD_START_MS) {
                mkvTimedFrameRate.filterNotNull().first()
            }
            val detection = if (timed != null) {
                Log.i(PlayerRuntimeController.TAG, "AFR undeclared rate: sample times fps=$timed")
                timedFrameRateDetection(timed, format)
            } else {
                val probe = scope.async(Dispatchers.IO) {
                    runCatching {
                        FrameRateUtils.detectFrameRateWithOkHttpProbe(
                            context = context,
                            sourceUrl = url,
                            headers = headers,
                            mimeType = mimeType,
                            filename = filename,
                            isCancelled = { afrTrackGeneration != startGeneration }
                        )
                    }.getOrNull()
                }
                val timing = scope.async { mkvTimedFrameRate.filterNotNull().first() }
                // Awaited rather than run inside the timeout: a blocked native read would hold the timeout up too.
                val first = withTimeoutOrNull(UNDECLARED_RATE_PROBE_TIMEOUT_MS - UNDECLARED_RATE_TIMING_HEAD_START_MS) {
                    select<FrameRateUtils.FrameRateDetection?> {
                        probe.onAwait { it ?: timedFrameRateDetection(timing.await(), format) }
                        timing.onAwait { timedFrameRateDetection(it, format) }
                    }
                }
                probe.cancel()
                timing.cancel()
                Log.i(PlayerRuntimeController.TAG, "AFR undeclared rate: probe or sample times fps=${first?.raw}")
                first
            }
            if (detection != null && afrTrackGeneration == startGeneration) {
                withContext(Dispatchers.Main) {
                    trackAfrAttemptedForCurrentStream = false
                    afrTrackSwitchInFlight = false
                    _uiState.update {
                        it.copy(
                            detectedFrameRateRaw = detection.raw,
                            detectedFrameRate = detection.snapped,
                            detectedFrameRateSource = FrameRateSource.PROBE
                        )
                    }
                    maybeRunTrackFormatAfr(rawFps = detection.raw, format = format)
                    switchStarted = afrTrackSwitchInFlight
                }
            }
        } finally {
            StartSteps.end("afr_rate_probe")
            if (!switchStarted && afrTrackGeneration == startGeneration) {
                withContext(NonCancellable + Dispatchers.Main) {
                    afrTrackSwitchInFlight = false
                    resumePlaybackAfterTrackAfrIfHeld()
                }
            }
        }
    }
}

/**
 * Frame-rate matching from ExoPlayer's reported track format instead of a
 * network probe. Called from the tracks-changed handler as soon as the selected
 * video format's frameRate is known, before the first frame renders.
 *
 * The player is built with playWhenReady true, so arming the gate also pauses
 * it for the switch window. While a switch is in flight the start sites stand
 * down (afrTrackSwitchInFlight); when it settles,
 * resumePlaybackAfterTrackAfrIfHeld() starts playback if the first frame
 * arrived during the hold. The finally block releases the gate at the deadline.
 */
internal fun PlayerRuntimeController.maybeRunTrackFormatAfr(
    rawFps: Float,
    format: Format,
    from: RateFrom = RateFrom.TRACKS,
    known: FrameRateUtils.FrameRateDetection? = null,
    follows: Boolean = false
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    if (currentInternalPlayerEngine != InternalPlayerEngine.EXOPLAYER) return
    if (from == RateFrom.TRACKS) keepRateForNextEpisode(rawFps, format)
    if (trackAfrAttemptedForCurrentStream) {
        checkEarlyRate(rawFps, format, from)
        return
    }
    val interlaced = known?.interlaced ?: com.nuvio.tv.core.player.VideoInterlace.isInterlaced(format)
    val dynamicRange = known?.dynamicRange ?: filmDynamicRange(format)
    if (afrModeAppliedPreStart) {
        // Validate and correct: if the applied mode came from a provisional
        // head seed, check ExoPlayer's real reported rate against it. Match ->
        // promote the seed to the persistent cache so the next play is a real
        // hit even unwarmed. Mismatch -> clear the pre-start flags and fall
        // through into the switch body below to correct the panel (the clean
        // pre-prepare switch to the wrong rate is discarded; the correction is
        // the normal miss-path switch). rawFps <= 0 / < 20 is unvalidatable: keep
        // the seed rather than tear down a plausibly-correct mode.
        val seeded = afrSeededRateRaw
        if (seeded <= 0f) return
        if (rawFps < 20f) {
            Log.w(PlayerRuntimeController.TAG, "AFR seed: cannot validate (track rawFps=$rawFps); keeping seeded mode")
            return
        }
        val snappedSeed = FrameRateUtils.snapToStandardRate(seeded)
        val snappedTrack = FrameRateUtils.snapToStandardRate(rawFps)
        // The saved rate cannot tell an interlaced 29.97 from a progressive one, and only the first
        // needs the field rate with 25 and 30 Hz allowed.
        val seedMissedFieldRate = FrameRateUtils.seedMissedFieldRate(interlaced, afrSeededInterlaced, snappedTrack)
        if (snappedSeed == snappedTrack && !seedMissedFieldRate) {
            Log.i(PlayerRuntimeController.TAG, "AFR seed validated: seeded=$seeded track=$rawFps (promoting to cache)")
            FrameRateUtils.cacheFrameRate(
                currentStreamUrl,
                currentHeaders,
                FrameRateUtils.FrameRateDetection(
                    raw = rawFps,
                    snapped = snappedTrack,
                    videoWidth = format.width.takeIf { it > 0 },
                    videoHeight = format.height.takeIf { it > 0 },
                    interlaced = interlaced,
                    dynamicRange = dynamicRange
                ),
                currentFilename
            )
            if (!(FrameRateUtils.otherSizeWaitsForDynamicRange &&
                    lastAppliedPlayerSettings?.afrAllowOtherSizes == true &&
                    dynamicRange != FrameRateUtils.FilmDynamicRange.UNKNOWN)
            ) {
                return
            }
            Log.i(PlayerRuntimeController.TAG, "AFR other size: film is $dynamicRange; planning again from the track")
            afrModeAppliedPreStart = false
        } else {
            Log.w(
                PlayerRuntimeController.TAG,
                "AFR seed MISMATCH: seeded=$seeded ($snappedSeed) track=$rawFps ($snappedTrack) " +
                    "interlaced=$interlaced; correcting via track-format switch"
            )
            afrModeAppliedPreStart = false
            afrSeededRateRaw = 0f
            afrSeededInterlaced = false
        }
    }
    if (rawFps <= 0f) return
    // Mirror of the FrameRateUtils floor, applied before the cache write below so a
    // bogus rate from a broken source is never persisted for the next play.
    if (rawFps < 20f) {
        Log.w(PlayerRuntimeController.TAG, "Track AFR: ignoring implausible frame rate ${rawFps}fps")
        trackAfrAttemptedForCurrentStream = true
        return
    }
    if (_uiState.value.frameRateMatchingMode == FrameRateMatchingMode.OFF || com.nuvio.tv.core.formatcheck.FormatCheckSession.active) return
    if (_uiState.value.afrProbeRunning) return
    // Too late: playback is already running. A mid-playback mode switch is the
    // known black-screen/stutter risk this design avoids; skip rather than
    // switch under a live pipeline.
    if (hasRenderedFirstFrame && _exoPlayer?.isPlaying == true) {
        Log.d(
            PlayerRuntimeController.TAG,
            "Track AFR: playback already running, skipping display-mode switch (fps=$rawFps)"
        )
        trackAfrAttemptedForCurrentStream = true
        return
    }
    val activity = currentHostActivity()
    if (activity == null) {
        Log.w(PlayerRuntimeController.TAG, "Track AFR skipped: host activity unavailable")
        return
    }

    // Decide first: when the display already shows the best mode there is nothing to hold or quiesce.
    // Unknown settings or an unreadable display hold as before.
    val settingsNow = lastAppliedPlayerSettings
    // A start that follows a switch of this film too closely, a correction or a retry, waits for that one to settle.
    val settling = follows || (from != RateFrom.TRACKS && FilmHeaderRate.stillSettling(
        FrameRateUtils.lastSwitchRequestedAtElapsed, android.os.SystemClock.elapsedRealtime()
    ))
    val needsSwitch = settling || settingsNow?.let {
        FrameRateUtils.wouldSwitchDisplayMode(
            activity = activity,
            frameRate = FrameRateUtils.refineFrameRateForDisplay(
                activity, FrameRateUtils.snapToStandardRate(rawFps), FrameRateUtils.prefers23976(rawFps),
                videoWidth = format.width.takeIf { w -> w > 0 },
                videoHeight = format.height.takeIf { h -> h > 0 },
                resolutionMatchingEnabled = it.resolutionMatchingEnabled,
                otherSizes = FrameRateUtils.OtherSizes(it.afrAllowOtherSizes, dynamicRange)
            ),
            videoWidth = format.width.takeIf { w -> w > 0 },
            videoHeight = format.height.takeIf { h -> h > 0 },
            resolutionMatchingEnabled = it.resolutionMatchingEnabled,
            allowSeamlessSwitch = it.afrAllowSeamlessSwitch,
            interlaced = interlaced,
            otherSizes = FrameRateUtils.OtherSizes(it.afrAllowOtherSizes, dynamicRange)
        )
    } ?: true
    val userDelayMs = (settingsNow?.afrSettleDelaySeconds ?: 0) * 1000L
    val settleFloorMs = trackAfrSettleHoldMs(DebugSwitches.int("debug.nuvio.afr_settle_ms"))
    val deadlineMs = trackAfrDeadlineMs(userDelayMs, settleFloorMs) + FrameRateUtils.pendingRestoreWaitMs(activity)

    trackAfrAttemptedForCurrentStream = true
    if (from == RateFrom.HEADER) headerRateRaw = rawFps
    afrTrackSwitchInFlight = needsSwitch
    if (needsSwitch) StartSteps.begin("frame_rate_switch")
    // Engage the gate for real: playWhenReady is true from player build on
    // the normal path, so without this the player auto-starts at STATE_READY
    // and the stand-down at the start sites gates nothing. The guards above
    // ensure playback is not already running; setting an already-false value
    // is a no-op on the paused/startPaused flows.
    if (needsSwitch) _exoPlayer?.playWhenReady = false
    // Stamp this attempt with the current stream's generation; the
    // finally block stands down if a per-stream reset happened meanwhile.
    val startGeneration = afrTrackGeneration
    val startPlayer = _exoPlayer
    // What was disabled for the switch, for the settle log. afrQuiesce holds
    // the same for the finally, which re-enables exactly that and can never
    // latch a muted state on an unrelated exit path.
    var quiesced = TrackAfrQuiesce.NONE
    var displayModeSwitched = false
    var switchStartElapsedMs = 0L

    scope.launch {
        try {
            withTimeoutOrNull(deadlineMs) {
                val playerSettings = playerSettingsDataStore.playerSettings.first()
                // The viewer changed the source or left meanwhile: neither the TV nor the sound is this film's any more.
                if (afrTrackGeneration != startGeneration || _exoPlayer !== startPlayer) return@withTimeoutOrNull
                val snapped = FrameRateUtils.snapToStandardRate(rawFps)
                val prefer23976TrackBias = FrameRateUtils.prefers23976(rawFps)
                val targetFrameRate = FrameRateUtils.refineFrameRateForDisplay(
                    activity = activity,
                    detectedFps = snapped,
                    prefer23976Near24 = prefer23976TrackBias,
                    videoWidth = format.width.takeIf { it > 0 },
                    videoHeight = format.height.takeIf { it > 0 },
                    resolutionMatchingEnabled = playerSettings.resolutionMatchingEnabled,
                    otherSizes = FrameRateUtils.OtherSizes(playerSettings.afrAllowOtherSizes, dynamicRange)
                )
                val initialDisplayModeId = withContext(Dispatchers.Main) {
                    activity.window?.decorView?.display?.mode?.modeId
                }

                Log.d(
                    PlayerRuntimeController.TAG,
                    "Track AFR: raw=$rawFps snapped=$snapped target=$targetFrameRate " +
                        "size=${format.width}x${format.height} interlaced=$interlaced"
                )

                // The ExoPlayer preflight only reads the frame-rate cache, so
                // without this write the cache is never populated on that
                // engine and every play pays the full post-prepare mode switch
                // and settle.
                //
                // Writing here costs nothing on this play and lets the NEXT
                // play of the same title take the preflight's hit path, where
                // the switch happens before prepare and the settle overlaps
                // loading instead of following it. Dimensions come from the
                // same format used for the switch below, so a later hit
                // preflights with the size that actually applied.
                FrameRateUtils.cacheFrameRate(
                    currentStreamUrl,
                    currentHeaders,
                    FrameRateUtils.FrameRateDetection(
                        raw = rawFps,
                        snapped = snapped,
                        videoWidth = format.width.takeIf { it > 0 },
                        videoHeight = format.height.takeIf { it > 0 },
                        interlaced = interlaced,
                        dynamicRange = dynamicRange
                    ),
                    currentFilename
                )

                // Quiesce audio across the HDMI mode switch. On the
                // Shield, switching display mode tears the audio output down
                // under a live AudioTrack, producing AudioSink write failures
                // (-6) that media3 recovers from but which are the fragile
                // window for passthrough corruption. Releasing the AudioTrack
                // before the switch removes the live-track teardown entirely.
                // Skip under an already-audio-disabled stream (don't fight the
                // existing state machine) and under tunneling (the tunnel
                // clock is the audio track). The player's applied state, not the
                // preference: track selection can turn tunneling off for a stream.
                // Tunnelled TrueHD / DTS-HD on Nvidia, or any TrueHD / DTS-HD with
                // debug.nuvio.afr_quiesce_av=1, takes audio and video down together
                // instead (trackAfrQuiesce).
                quiesced = withContext(Dispatchers.Main) {
                    // Nothing to quiesce when the display already shows the best mode (needsSwitch).
                    if (!needsSwitch) return@withContext TrackAfrQuiesce.NONE
                    val p = _exoPlayer ?: return@withContext TrackAfrQuiesce.NONE
                    // A corrected rate switches again while the first quiesce is still in force. No audio track is
                    // selected then, so a new decision would say AUDIO and leave the video off.
                    if (afrQuiesce != TrackAfrQuiesce.NONE && afrQuiescePlayer === p &&
                        afrQuiesceGeneration == startGeneration
                    ) {
                        return@withContext afrQuiesce
                    }
                    val mode = trackAfrQuiesce(
                        audioDisabled = isAudioDisabledForCurrentPlayback,
                        tunnelingApplied = p.isTunnelingEnabled,
                        losslessAudio = PassthroughWaterLevelPacer.isHbrMime(selectedAudioMimeType(p.currentTracks)),
                        avSwitch = DebugSwitches.flag("debug.nuvio.afr_quiesce_av")
                    )
                    if (mode == TrackAfrQuiesce.NONE || afrTrackGeneration != startGeneration) {
                        return@withContext TrackAfrQuiesce.NONE
                    }
                    afrQuiesce = mode
                    afrQuiescePlayer = p
                    afrQuiesceGeneration = startGeneration
                    val builder = p.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    if (mode == TrackAfrQuiesce.AUDIO_AND_VIDEO) builder.setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    p.trackSelectionParameters = builder.build()
                    mode
                }
                if (quiesced != TrackAfrQuiesce.NONE) {
                    switchStartElapsedMs = android.os.SystemClock.elapsedRealtime()
                }

                val switchRequestedAtMs = android.os.SystemClock.elapsedRealtime()
                val result = FrameRateUtils.matchFrameRateAndWait(
                    activity = activity,
                    frameRate = targetFrameRate,
                    videoWidth = format.width.takeIf { it > 0 },
                    videoHeight = format.height.takeIf { it > 0 },
                    resolutionMatchingEnabled = playerSettings.resolutionMatchingEnabled,
                    allowSeamlessSwitch = playerSettings.afrAllowSeamlessSwitch,
                    interlaced = interlaced,
                    otherSizes = FrameRateUtils.OtherSizes(playerSettings.afrAllowOtherSizes, dynamicRange)
                )

                if (result != null) {
                    val switchedDisplayMode = result.restoreLanded || initialDisplayModeId != null &&
                        initialDisplayModeId != result.appliedMode.modeId
                    mpvAfrMemory = MpvAfrMemory(currentStreamUrl, result.appliedMode.refreshRate, targetFrameRate)
                    _uiState.update {
                        it.copy(
                            displayModeInfo = DisplayModeInfo(
                                width = result.appliedMode.physicalWidth,
                                height = result.appliedMode.physicalHeight,
                                refreshRate = result.appliedMode.refreshRate
                            ),
                            showDisplayModeInfo = true
                        )
                    }
                    if (switchedDisplayMode || settling) {
                        displayModeSwitched = true
                        if (from != RateFrom.TRACKS && afrTrackGeneration == startGeneration) switchedEarly = true
                        val switchToStableMs = android.os.SystemClock.elapsedRealtime() - switchRequestedAtMs
                        Log.d(
                            PlayerRuntimeController.TAG,
                            "Track AFR: display mode switched; switchToStableMs=$switchToStableMs " +
                                "holding playback until the TV settles (floor ${settleFloorMs}ms)"
                        )
                        settleOrCorrect(
                            playerSettings.afrSettleDelaySeconds * 1000L,
                            afrSettleAnchorElapsed(),
                            settleFloorMs
                        )
                        val sinceSwitchMs = if (switchStartElapsedMs > 0L) {
                            android.os.SystemClock.elapsedRealtime() - switchStartElapsedMs
                        } else {
                            -1L
                        }
                        Log.d(
                            PlayerRuntimeController.TAG,
                            "Track AFR settle complete: elapsedSinceSwitchMs=" + sinceSwitchMs +
                                " quiesced=" + quiesced +
                                " firstFrame=" + hasRenderedFirstFrame
                        )
                    }
                }
            } ?: Log.w(
                PlayerRuntimeController.TAG,
                "Track AFR exceeded absolute deadline (${deadlineMs}ms); releasing start gate"
            )
        } finally {
            StartSteps.end("frame_rate_switch")
            // Act only if this coroutine still belongs to the current
            // stream: an old stream's finally otherwise collapses the new
            // stream's start-hold (and could start held playback early).
            if (afrTrackGeneration == startGeneration) {
                afrTrackSwitchInFlight = false
                if (displayModeSwitched) noteOutputChangeForTunnelWatch()
                val correction = rateCorrection.value
                rateCorrection.value = null
                if (correction == null || !correctRate(correction)) {
                    // Symmetric re-enable. Only touch the tracks we disabled
                    // above (afrQuiesce, set together with the disable, so a
                    // deadline between the two cannot leave them off); runs on every
                    // exit path (success, deadline, reset). A per-stream reset
                    // already dropped or ended the quiesce.
                    withContext(NonCancellable + Dispatchers.Main) { endTrackAfrQuiesce(startGeneration) }
                    resumePlaybackAfterTrackAfrIfHeld()
                }
            }
        }
    }
}

/**
 * If the first frame rendered (or tunneled READY fired) while the track-AFR
 * gate held playback paused, start playback now with the same guards the
 * normal start sites use. If the frame hasn't arrived yet, do nothing: the
 * normal onRenderedFirstFrame / tunneled READY path starts playback, its gate
 * now open.
 */
internal fun PlayerRuntimeController.resumePlaybackAfterTrackAfrIfHeld() {
    val player = _exoPlayer ?: return
    if (!hasRenderedFirstFrame) return
    if (userPausedManually) return
    if (isReleasingPlayer) return
    if (player.playWhenReady) return
    if (holdFilmForHdrPicture(player)) return
    Log.d(PlayerRuntimeController.TAG, "Track AFR: settle complete; starting held playback")
    player.playWhenReady = true
    player.play()
}
