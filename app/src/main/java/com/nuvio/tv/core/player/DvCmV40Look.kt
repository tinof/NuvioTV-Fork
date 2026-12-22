package com.nuvio.tv.core.player

import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.UpgradedRpu

/**
 * ROADMAP DV8.6 (`docs/dv-conversion/CM29_LOOK_PLAN.md`): the look of a title's playback manifest for the
 * RPUs a Dolby Vision track already carries. hdr-analyze's `mkvdovi manifest` measures the HDR10 base layer
 * of a labelled Profile 8.1 or Profile 7 release with CM v2.9 metadata and gives each shot a look (DV4.14);
 * [DvCmV40Upgrade] writes the AU's shot's look into each RPU it upgrades to CM v4.0
 * ([DoviRpuBuilder.upgradeCmV40Look], DV8.5).
 *
 * - [onTrack], at track init once the TimestampScale is known: waits for the file's manifest
 *   ([ShotListManifests.Pending.await], at most the wait of the HDR10 path), then runs the source, track
 *   and 8.1 checks of that path. A track that passes them gets a [PlaybackManifestSession]; any other
 *   track keeps the plain CM v4.0 upgrade.
 * - [onAccessUnit], for each AU of the [selectTrack] track before anything in it changes: the AU as
 *   stored, its raw ticks and its block's lacing go to the manifest's matcher. An injected AU's [Shot]
 *   goes to the upgrade; every other AU gets the plain upgrade.
 * - A rejection or a matcher failure drops the manifest for the rest of the playback, seeks included,
 *   and for an extractor made again for the same file ([ShotListManifests.Pending.markDropped]).
 * - [applyLook] false ([DvManifestLook.SWITCH] `off`) keeps the session, whose upgrade is then the
 *   plain one.
 *
 * The caller decides which tracks qualify (Profile 8.1, and Profile 7 that converts to 8.1). One
 * instance per extractor, called on its loading thread; [release] closes every session.
 */
@UnstableApi
internal class DvCmV40Look(
    private val manifest: ShotListManifests.Pending,
    private val native: PlaybackManifestNative = PlaybackManifestNative.Library,
    private val applyLook: Boolean = DvManifestLook.fromSwitch(),
    private val log: (String) -> Unit = { android.util.Log.i(TAG, it) },
) {

    /**
     * The shot of an AU in its track's manifest, for the RPUs of that AU. [start]: the AU is the shot's
     * first picture. [withLook]: the upgrade writes a look ([applyLook], and the manifest has one).
     */
    class Shot internal constructor(
        private val session: PlaybackManifestSession,
        val index: Int,
        val start: Boolean,
        val withLook: Boolean,
        private val onLookFailed: (Code) -> Unit,
    ) {
        /** [PlaybackManifestSession.upgradeCmV40] for this shot. */
        fun upgrade(nal: ByteArray, offset: Int, length: Int, sourcePrimaries: Int, l8FromL2: Int): Outcome<UpgradedRpu?> =
            session.upgradeCmV40(index, nal, offset, length, sourcePrimaries, l8FromL2)

        /** The look failed with [code] on an RPU the plain upgrade takes: the manifest is dropped. */
        fun lookFailed(code: Code) = onLookFailed(code)
    }

    private inner class Track(val session: PlaybackManifestSession, val key: String, val withLook: Boolean) {
        var dropped = false
        var withShot = 0L
        var withoutShot = 0L
        val onLookFailed: (Code) -> Unit = { code -> drop(this, "the look could not be written ($code)") }
    }

    private val tracks = HashMap<Int, Track>()
    private var selected = NO_TRACK

    /**
     * Opens the manifest for [trackId] when it describes the file and this track ([identity]); [kind]
     * names the track in the log. A track prepared again (a Tracks element read again) starts over.
     * Returns whether the track has a session.
     */
    fun onTrack(trackId: Int, identity: DvTrackIdentity?, kind: String): Boolean {
        tracks.remove(trackId)?.let(::close)
        if (identity == null) {
            say("the $kind track's identity is not known at track init; no manifest, plain CM v4.0")
            return false
        }
        val fetched = manifest.await() ?: return false
        val key = fetched.identity.lookupKeyHex.take(12)
        val session = when (val opened = PlaybackManifestSession.open(fetched.json, native, applyLook)) {
            is Outcome.Ok -> opened.value
            is Outcome.Failed -> {
                say("manifest $key refused by the parser: ${opened.code}; plain CM v4.0")
                return false
            }
        }
        val refusal = refusal(session, fetched.identity, identity)
        if (refusal != null) {
            session.close()
            say("manifest $key not used for the $kind track: $refusal; plain CM v4.0")
            return false
        }
        val name = session.lookName()
        val withLook = applyLook && name is Outcome.Ok && name.value != null
        tracks[trackId] = Track(session, key, withLook)
        say("manifest $key accepted for the $kind track, ${identity.width}x${identity.height}, ${describe(name)}")
        return true
    }

    /** The track whose AUs the next calls carry. */
    fun selectTrack(trackId: Int) {
        selected = trackId
    }

    /**
     * The shot of the AU in the first [length] bytes of [sample], as stored, or null: its track has no
     * manifest, the manifest was dropped, or the matcher gives the AU no shot. [ticks] and [laceCount]
     * are [AuInput.ticks] and [AuInput.laceCount].
     */
    fun onAccessUnit(sample: ByteArray, length: Int, ticks: Long, laceCount: Int): Shot? {
        val track = tracks[selected] ?: return null
        if (!track.dropped) {
            when (val outcome = track.session.next(ticks, sample, 0, length, laceCount > 1)) {
                is Outcome.Ok -> when (val verdict = outcome.value) {
                    is AuVerdict.Inject -> {
                        track.withShot++
                        return Shot(track.session, verdict.shot, verdict.sceneRefresh, track.withLook, track.onLookFailed)
                    }
                    AuVerdict.Fallback -> Unit
                    // Only a live manifest says this (DV4.20), and this path opens finished ones.
                    AuVerdict.Pending -> track.session.skipPending()
                    is AuVerdict.Rejected ->
                        drop(track, "rejected (${verdict.reason}) at decode index ${verdict.decodeIndex ?: "?"}")
                }
                // A refused argument leaves the matcher as it was: only this AU has no shot.
                is Outcome.Failed -> if (outcome.code != Code.BAD_ARGUMENT) drop(track, "the matcher failed: ${outcome.code}")
            }
        }
        track.withoutShot++
        return null
    }

    /** The extractor reads from a new position, after a seek or a resync. A drop stays. */
    fun onReset() {
        for (track in tracks.values) {
            if (track.dropped) continue
            val code = track.session.reset()
            if (code != Code.OK) drop(track, "the matcher reset failed: $code")
        }
    }

    /** Logs each track's counts and closes every session; a second call does nothing. */
    fun release() {
        for (track in tracks.values) close(track)
        tracks.clear()
    }

    private fun close(track: Track) {
        say("manifest ${track.key}: ${track.withShot} AUs with a shot, ${track.withoutShot} without")
        track.session.close()
    }

    private fun drop(track: Track, reason: String) {
        if (track.dropped) return
        track.dropped = true
        manifest.markDropped()
        say("manifest ${track.key} dropped: $reason; plain CM v4.0 for the rest of the playback")
    }

    /** Why the manifest does not describe this file and track, or null when every check passes. */
    private fun refusal(session: PlaybackManifestSession, source: ManifestSourceIdentity, track: DvTrackIdentity): String? {
        val sourceCode = session.checkSource(source.sizeBytes, source.headSha256, source.tailSha256, source.lookupKey)
        if (sourceCode != Code.OK) return "source check $sourceCode"
        val timeBase = ShotListDvRpuSource.timeBase(track.timestampScaleNs)
            ?: return "TimestampScale ${track.timestampScaleNs} out of range"
        val trackCode = session.checkTrack(
            ManifestSourceIdentity.sha256(track.codecPrivate),
            track.width,
            track.height,
            timeBase.first,
            timeBase.second,
        )
        if (trackCode != Code.OK) return "track check $trackCode"
        val profileCode = session.checkProfile81()
        if (profileCode != Code.OK) return "profile check $profileCode: not an 8.1 manifest"
        return null
    }

    private fun say(message: String) = log("DV_MANIFEST: $message")

    private fun describe(name: Outcome<String?>): String = when (name) {
        is Outcome.Failed -> "look unknown (${name.code})"
        is Outcome.Ok -> when {
            name.value == null -> "no look, plain CM v4.0"
            applyLook -> "look ${name.value} written into the stream's RPUs"
            else -> "look ${name.value} not written (${DvManifestLook.SWITCH} off), plain CM v4.0"
        }
    }

    private companion object {
        const val TAG = "DvCmV40Look"
        const val NO_TRACK = Int.MIN_VALUE
    }
}
