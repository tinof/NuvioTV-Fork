package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Handle
import com.nuvio.tv.core.player.DoviRpuBuilder.HlgComposer
import com.nuvio.tv.core.player.DoviRpuBuilder.L1
import com.nuvio.tv.core.player.DoviRpuBuilder.LiveManifestHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.LiveProgress
import com.nuvio.tv.core.player.DoviRpuBuilder.ManifestHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.MatcherHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.ShotRpu
import com.nuvio.tv.core.player.DoviRpuBuilder.UpgradedRpu

/**
 * The playback manifest calls of [DoviRpuBuilder] (ROADMAP DV4.6), behind an interface so that JVM
 * tests can stand in for `libnuvio_rpu.so`. A live manifest (DV4.20) goes to them as its
 * [LiveManifestHandle.manifest] and [LiveManifestHandle.matcher].
 */
internal interface PlaybackManifestNative {
    fun parse(json: ByteArray): Outcome<ManifestHandle>
    fun openLive(header: ByteArray): Outcome<LiveManifestHandle>
    fun append(live: LiveManifestHandle, chunk: ByteArray): Outcome<LiveProgress>
    fun checkSource(
        manifest: ManifestHandle,
        sizeBytes: Long,
        headSha256: ByteArray,
        tailSha256: ByteArray,
        lookupKey: ByteArray
    ): Code
    fun checkTrack(
        manifest: ManifestHandle,
        codecPrivateSha256: ByteArray,
        width: Int,
        height: Int,
        timeBaseNum: Int,
        timeBaseDen: Int
    ): Code
    fun checkComposer(manifest: ManifestHandle, composer: HlgComposer): Code
    fun checkProfile81(manifest: ManifestHandle): Code
    fun createBuilder(manifest: ManifestHandle): Outcome<Handle>
    fun renderShot(builder: Handle, l1: L1): Outcome<ShotRpu>
    fun renderManifestShot(builder: Handle, shot: Int, l1: L1): Outcome<ShotRpu>
    fun lookName(manifest: ManifestHandle): Outcome<String?>
    fun upgradeCmV40(nal: ByteArray, offset: Int, length: Int, sourcePrimaries: Int, l8FromL2: Int): Outcome<ByteArray?>
    fun upgradeCmV40Look(
        manifest: ManifestHandle,
        shot: Int,
        nal: ByteArray,
        offset: Int,
        length: Int,
        sourcePrimaries: Int,
        l8FromL2: Int
    ): Outcome<UpgradedRpu?>
    fun createMatcher(manifest: ManifestHandle): Outcome<MatcherHandle>
    fun next(matcher: MatcherHandle, pts: Long, data: ByteArray, offset: Int, length: Int, laced: Boolean): Outcome<AuVerdict>
    fun skipPending(matcher: MatcherHandle): Code
    fun reset(matcher: MatcherHandle): Code
    fun release(manifest: ManifestHandle): Code
    fun release(matcher: MatcherHandle): Code
    fun release(builder: Handle): Code

    object Library : PlaybackManifestNative {
        override fun parse(json: ByteArray) = DoviRpuBuilder.parseManifest(json)

        override fun openLive(header: ByteArray) = DoviRpuBuilder.openLiveManifest(header)

        override fun append(live: LiveManifestHandle, chunk: ByteArray) = DoviRpuBuilder.appendLiveChunk(live, chunk)

        override fun checkSource(
            manifest: ManifestHandle,
            sizeBytes: Long,
            headSha256: ByteArray,
            tailSha256: ByteArray,
            lookupKey: ByteArray
        ) = DoviRpuBuilder.checkManifestSource(manifest, sizeBytes, headSha256, tailSha256, lookupKey)

        override fun checkTrack(
            manifest: ManifestHandle,
            codecPrivateSha256: ByteArray,
            width: Int,
            height: Int,
            timeBaseNum: Int,
            timeBaseDen: Int
        ) = DoviRpuBuilder.checkManifestTrack(manifest, codecPrivateSha256, width, height, timeBaseNum, timeBaseDen)

        override fun checkComposer(manifest: ManifestHandle, composer: HlgComposer) =
            DoviRpuBuilder.checkManifestComposer(manifest, composer)

        override fun checkProfile81(manifest: ManifestHandle) = DoviRpuBuilder.checkManifestProfile81(manifest)

        override fun createBuilder(manifest: ManifestHandle) = DoviRpuBuilder.createManifestBuilder(manifest)

        override fun renderShot(builder: Handle, l1: L1) = DoviRpuBuilder.renderShot(builder, l1)

        override fun renderManifestShot(builder: Handle, shot: Int, l1: L1) =
            DoviRpuBuilder.renderManifestShot(builder, shot, l1)

        override fun lookName(manifest: ManifestHandle) = DoviRpuBuilder.manifestLookName(manifest)

        override fun upgradeCmV40(nal: ByteArray, offset: Int, length: Int, sourcePrimaries: Int, l8FromL2: Int) =
            DoviRpuBuilder.upgradeCmV40(nal, offset, length, sourcePrimaries, l8FromL2)

        override fun upgradeCmV40Look(
            manifest: ManifestHandle,
            shot: Int,
            nal: ByteArray,
            offset: Int,
            length: Int,
            sourcePrimaries: Int,
            l8FromL2: Int
        ) = DoviRpuBuilder.upgradeCmV40Look(nal, offset, length, sourcePrimaries, l8FromL2, manifest, shot)

        override fun createMatcher(manifest: ManifestHandle) = DoviRpuBuilder.createMatcher(manifest)

        override fun next(matcher: MatcherHandle, pts: Long, data: ByteArray, offset: Int, length: Int, laced: Boolean) =
            DoviRpuBuilder.matchAu(matcher, pts, data, offset, length, laced)

        override fun skipPending(matcher: MatcherHandle) = DoviRpuBuilder.skipPending(matcher)

        override fun reset(matcher: MatcherHandle) = DoviRpuBuilder.resetMatcher(matcher)

        override fun release(manifest: ManifestHandle) = DoviRpuBuilder.releaseManifest(manifest)

        override fun release(matcher: MatcherHandle) = DoviRpuBuilder.releaseMatcher(matcher)

        override fun release(builder: Handle) = DoviRpuBuilder.release(builder)
    }
}

/**
 * One playback's manifest (ROADMAP DV4.6): the parsed manifest, its AU matcher and, once asked for,
 * the manifest's RPU builder, all released together by [close]. The DV4.1 provider opens one per
 * title after it fetched the manifest by `lookup_key`, runs the checks, and feeds every AU to [next].
 *
 * - A failed [next] is sticky, except a refused argument ([Code.BAD_ARGUMENT]), which leaves the
 *   matcher as it was. Any other failure may come after the matcher moved on without its verdict
 *   reaching here, so the session answers that failure from then on and the caller falls back for
 *   the rest of the playback, as it does for [AuVerdict.Rejected].
 * - [renderShot] writes the look the manifest carries (DV4.14) unless [applyLook] is false
 *   ([DvManifestLook.SWITCH] `off`); then, and for a manifest without a look, L1 only.
 * - [upgradeCmV40] (DV8.5) puts a shot's look into an RPU a Dolby Vision track delivers, under the
 *   same [applyLook]; without it the plain CM v4.0 upgrade. [DvCmV40Look] opens one per such track (DV8.6).
 * - After [close] every call fails with [Code.UNKNOWN_HANDLE] and touches no native state.
 * - Every method is synchronized: the extractor's loading thread calls [next] and [reset], the
 *   player's thread may call [close], and a third may [append].
 *
 * [openLive] gives the same session for a manifest that is still being made (DV4.20): it starts with the
 * header, whose checks and look are those of the finished manifest, and gets its shots through [append].
 * [next] then answers [AuVerdict.Pending] for an AU no chunk covers yet, which is no failure: the caller asks
 * again for the same AU after a chunk, or calls [skipPending] and uses its own RPU. A shot renders once its
 * chunk is here, also with a [builder] made before it.
 */
internal class PlaybackManifestSession private constructor(
    private val native: PlaybackManifestNative,
    manifest: ManifestHandle,
    matcher: MatcherHandle,
    /** The live manifest that [manifest] and [matcher] both name, or null for a finished one. */
    live: LiveManifestHandle?,
    /** First 12 lower-case hex characters of the SHA-256 of the manifest JSON (live: the header) as fetched. */
    val digest: String,
    /** Whether this session selects the manifest's look ([DvManifestLook.SWITCH]). */
    val applyLook: Boolean,
) : AutoCloseable {
    /** What a rendered shot from this session carries. */
    enum class ShotOutput {
        /** [applyLook] is true and the manifest has a known, non-null look name. */
        GRADED,
        /** [applyLook] is false, or the manifest has no look (`Ok(null)`). */
        MEASURED_L1,
        /** [applyLook] is true and the look name could not be read (`Outcome.Failed`). */
        LOOK_UNKNOWN,
    }

    private var manifest: ManifestHandle? = manifest
    private var matcher: MatcherHandle? = matcher
    private var live: LiveManifestHandle? = live
    private var progress: LiveProgress? = live?.let { NO_CHUNK }
    private var builder: Handle? = null
    private var failure: Code? = null
    private var cachedLookName: Outcome<String?>? = null

    /**
     * Whether no chunk follows: the last one of a live manifest is here. A finished manifest is always complete.
     * A complete session never answers [AuVerdict.Pending]. Keeps its value after [close].
     */
    val isComplete: Boolean
        @Synchronized get() = progress?.complete ?: true

    /**
     * The presentation index below which every picture has its shot, 0 before the first chunk; null for a finished
     * manifest, which has no edge. Keeps its value after [close].
     */
    val coveredTo: Long?
        @Synchronized get() = progress?.coveredTo

    companion object {
        private const val DIGEST_HEX_LENGTH = 12

        /** A live manifest that has only its header. */
        private val NO_CHUNK = LiveProgress(coveredTo = 0, nextChunk = 0, complete = false)

        /** What [append] answers for a chunk that changed nothing. */
        private val CHUNK_REFUSALS =
            setOf(Code.BAD_ARGUMENT, Code.MANIFEST, Code.LIVE_CHUNK_HELD, Code.LIVE_CHUNK_GAP)

        /** First 12 lower-case hex characters of the SHA-256 of the manifest JSON bytes as fetched. */
        fun digestOf(json: ByteArray): String =
            ManifestSourceIdentity.sha256(json).toHex().take(DIGEST_HEX_LENGTH)

        /**
         * Parses [json] and creates its matcher; nothing stays in the native table on a failure. [applyLook]
         * false writes L1 only from a manifest with a look ([DvManifestLook.applies]).
         */
        fun open(
            json: ByteArray,
            native: PlaybackManifestNative = PlaybackManifestNative.Library,
            applyLook: Boolean = true,
        ): Outcome<PlaybackManifestSession> {
            val manifest = when (val parsed = native.parse(json)) {
                is Outcome.Ok -> parsed.value
                is Outcome.Failed -> return parsed
            }
            val matcher = when (val created = native.createMatcher(manifest)) {
                is Outcome.Ok -> created.value
                is Outcome.Failed -> {
                    native.release(manifest)
                    return created
                }
            }
            return Outcome.Ok(PlaybackManifestSession(native, manifest, matcher, null, digestOf(json), applyLook))
        }

        /**
         * Opens a live manifest (DV4.20) from its [header]'s JSON, without a chunk; the chunks go to [append].
         * [Code.MANIFEST] for a header the parser refuses, a finished manifest included. [applyLook] as in [open].
         */
        fun openLive(
            header: ByteArray,
            native: PlaybackManifestNative = PlaybackManifestNative.Library,
            applyLook: Boolean = true,
        ): Outcome<PlaybackManifestSession> {
            val live = when (val opened = native.openLive(header)) {
                is Outcome.Ok -> opened.value
                is Outcome.Failed -> return opened
            }
            return Outcome.Ok(
                PlaybackManifestSession(native, live.manifest, live.matcher, live, digestOf(header), applyLook)
            )
        }
    }

    /**
     * Adds the live manifest's next [chunk] (its JSON as fetched), at any point of the playback, and says how far
     * the manifest reaches now. A refused chunk changes nothing and is not sticky: [Code.LIVE_CHUNK_HELD] for one
     * that is here already, [Code.LIVE_CHUNK_GAP] for one after a missing one, [Code.MANIFEST] for one that does
     * not parse or belongs to another file, [Code.BAD_ARGUMENT] for one that is too long. Any other failure may
     * come after the library took the chunk, so it is sticky, as in [next]. A finished manifest takes no chunk:
     * [Code.UNKNOWN_HANDLE].
     */
    @Synchronized
    fun append(chunk: ByteArray): Outcome<LiveProgress> {
        val live = live ?: return Outcome.Failed(Code.UNKNOWN_HANDLE)
        failure?.let { return Outcome.Failed(it) }
        val appended = native.append(live, chunk)
        when (appended) {
            is Outcome.Ok -> progress = appended.value
            is Outcome.Failed -> if (appended.code !in CHUNK_REFUSALS) failure = appended.code
        }
        return appended
    }

    /** See [DoviRpuBuilder.checkManifestSource]. */
    @Synchronized
    fun checkSource(sizeBytes: Long, headSha256: ByteArray, tailSha256: ByteArray, lookupKey: ByteArray): Code {
        val manifest = manifest ?: return Code.UNKNOWN_HANDLE
        return native.checkSource(manifest, sizeBytes, headSha256, tailSha256, lookupKey)
    }

    /** See [DoviRpuBuilder.checkManifestTrack]. */
    @Synchronized
    fun checkTrack(codecPrivateSha256: ByteArray, width: Int, height: Int, timeBaseNum: Int, timeBaseDen: Int): Code {
        val manifest = manifest ?: return Code.UNKNOWN_HANDLE
        return native.checkTrack(manifest, codecPrivateSha256, width, height, timeBaseNum, timeBaseDen)
    }

    /** See [DoviRpuBuilder.checkManifestComposer]. */
    @Synchronized
    fun checkComposer(composer: HlgComposer): Code {
        val manifest = manifest ?: return Code.UNKNOWN_HANDLE
        return native.checkComposer(manifest, composer)
    }

    /** See [DoviRpuBuilder.checkManifestProfile81]. */
    @Synchronized
    fun checkProfile81(): Code {
        val manifest = manifest ?: return Code.UNKNOWN_HANDLE
        return native.checkProfile81(manifest)
    }

    /** The manifest's RPU builder, created on the first call and owned by the session. */
    @Synchronized
    fun builder(): Outcome<Handle> {
        builder?.let { return Outcome.Ok(it) }
        val manifest = manifest ?: return Outcome.Failed(Code.UNKNOWN_HANDLE)
        val created = native.createBuilder(manifest)
        if (created is Outcome.Ok) builder = created.value
        return created
    }

    /**
     * The RPUs of the verdict's [shot] from the manifest's builder (DV4.1): [l1] with the manifest's
     * `RpuParams` and, with [applyLook], the trims of the manifest's look for that shot (DV4.14).
     */
    @Synchronized
    fun renderShot(shot: Int, l1: L1): Outcome<ShotRpu> = when (val builder = builder()) {
        is Outcome.Ok ->
            if (applyLook) native.renderManifestShot(builder.value, shot, l1) else native.renderShot(builder.value, l1)
        is Outcome.Failed -> builder
    }

    /**
     * The RPU NAL in [nal] with the CM v4.0 extension and, with [applyLook], the look of the verdict's
     * [shot] ([DoviRpuBuilder.upgradeCmV40Look], DV8.5). Without [applyLook] it is
     * [DoviRpuBuilder.upgradeCmV40]'s upgrade, which never overshoots. `Ok(null)` when the RPU stays as it is.
     */
    @Synchronized
    fun upgradeCmV40(
        shot: Int,
        nal: ByteArray,
        offset: Int,
        length: Int,
        sourcePrimaries: Int,
        l8FromL2: Int
    ): Outcome<UpgradedRpu?> {
        val manifest = manifest ?: return Outcome.Failed(Code.UNKNOWN_HANDLE)
        if (applyLook) return native.upgradeCmV40Look(manifest, shot, nal, offset, length, sourcePrimaries, l8FromL2)
        return when (val plain = native.upgradeCmV40(nal, offset, length, sourcePrimaries, l8FromL2)) {
            is Outcome.Ok -> Outcome.Ok(plain.value?.let { UpgradedRpu(it, overshoot = false) })
            is Outcome.Failed -> plain
        }
    }

    /** The name of the manifest's look ([DoviRpuBuilder.manifestLookName]), `Ok(null)` without one (DV8.6). Read once and cached. */
    @Synchronized
    fun lookName(): Outcome<String?> {
        val manifest = manifest ?: return Outcome.Failed(Code.UNKNOWN_HANDLE)
        cachedLookName?.let { return it }
        return native.lookName(manifest).also { cachedLookName = it }
    }

    /** The log's words for the manifest's selected look ([DvManifestLook.describe]). */
    @Synchronized
    fun lookDescription(): String = DvManifestLook.describe(lookName(), applyLook)

    /** What a rendered shot from this session carries. */
    @Synchronized
    fun shotOutput(): ShotOutput {
        if (!applyLook) return ShotOutput.MEASURED_L1
        return when (val name = lookName()) {
            is Outcome.Ok -> if (name.value != null) ShotOutput.GRADED else ShotOutput.MEASURED_L1
            is Outcome.Failed -> ShotOutput.LOOK_UNKNOWN
        }
    }

    /**
     * See [DoviRpuBuilder.matchAu]; a refused argument ([Code.BAD_ARGUMENT]) is not sticky. A live manifest
     * can answer [AuVerdict.Pending]; the caller must then ask for the same AU again, or call [skipPending] before
     * the next one, which the matcher would otherwise reject as out of order once its chunk is here.
     */
    @Synchronized
    fun next(pts: Long, data: ByteArray, offset: Int, length: Int, laced: Boolean): Outcome<AuVerdict> {
        val matcher = matcher ?: return Outcome.Failed(Code.UNKNOWN_HANDLE)
        failure?.let { return Outcome.Failed(it) }
        val verdict = native.next(matcher, pts, data, offset, length, laced)
        if (verdict is Outcome.Failed && verdict.code != Code.BAD_ARGUMENT) failure = verdict.code
        return verdict
    }

    /**
     * After an [AuVerdict.Pending] AU, to go on with the AU after it: the matcher waits for the next keyframe in
     * finished shots, as after a seek. A rejection, and a sticky failure, stay.
     */
    @Synchronized
    fun skipPending(): Code {
        val matcher = matcher ?: return Code.UNKNOWN_HANDLE
        failure?.let { return it }
        return native.skipPending(matcher)
    }

    /** After a seek or a flush. A rejection, and a sticky failure, stay. */
    @Synchronized
    fun reset(): Code {
        val matcher = matcher ?: return Code.UNKNOWN_HANDLE
        failure?.let { return it }
        return native.reset(matcher)
    }

    /** Releases the matcher, the builder and the manifest; a second call does nothing. */
    @Synchronized
    override fun close() {
        // A live manifest is its own matcher: one handle, released once, as the manifest.
        if (live == null) matcher?.let { native.release(it) }
        builder?.let { native.release(it) }
        manifest?.let { native.release(it) }
        matcher = null
        live = null
        builder = null
        manifest = null
        cachedLookName = null
    }
}
