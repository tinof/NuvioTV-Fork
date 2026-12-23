package com.nuvio.tv.core.player

import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.HlgComposer
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.ShotRpu
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The shot-list provider of ROADMAP DV4.1 (`docs/dv-conversion/DESIGN.md` 2.8): a converted track takes
 * its L1 from the playback manifest that hdr-analyze's `mkvdovi manifest` measured for the same file. At
 * track init the manifest fetched by `lookup_key` ([manifest]) must pass the source and track checks and
 * the target's own check; then every AU goes through the manifest's matcher ([ShotListTrackRpus]).
 *
 * - Profile 8.4 (HLG): the composer check. [fallback]'s static 8.4 RPU is every AU's fallback, and a track
 *   without a manifest, or one whose checks fail, keeps [fallback]'s prepared source as it is.
 * - Profile 8.1 (PQ, DV4.10), only with [static81]: the profile check. An HDR10+ track ([fallback] Ready)
 *   keeps its own RPUs and is not looked up. Any other PQ track converts only under a manifest that passes
 *   every check, with [static81]'s RPU before the first validated IRAP and after a rejection; without one
 *   it gets [fallback]'s answer and stays native HDR10. Its Format waits for the lookup: track init asks
 *   here before the formats are published. After a drop, a track this source gave the manifest is already
 *   Dolby Vision in this playback and is prepared again with [static81] alone; any other track, and a new
 *   extractor for the same file, stays native. Without [static81] an 8.1 target keeps [fallback]'s answer.
 *
 * A live manifest (DV4.21, [LiveManifestFeed]) passes the same checks with its header alone, also before its
 * first chunk, and its track gets a [LiveManifestReader], which brings the shots as they come.
 *
 * A manifest's look (DV4.14) goes into every shot's RPU unless [applyLook] is false ([DvManifestLook], read once
 * per extractor); the log line of an accepted manifest names the look.
 *
 * Known limits of 8.1: with `debug.nuvio.dv_hdr10plus` 0 the first AU's static SEI is not read
 * ([DolbyVisionMatroskaTransformer.readsSeiStatic]), so [static81] has the container and the hvcC only; an
 * HDR10+ track whose payload is only in its first AU is looked up before that AU is read, so with a
 * manifest it falls back to the static RPU, not to HDR10+.
 */
@UnstableApi
internal class ShotListDvRpuSource(
    private val fallback: DvRpuSource,
    private val composer: HlgComposer,
    private val manifest: ShotListManifests.Pending?,
    private val native: PlaybackManifestNative = PlaybackManifestNative.Library,
    private val static81: DvRpuSource? = null,
    private val applyLook: Boolean = DvManifestLook.fromSwitch(),
    private val log: (String) -> Unit = { android.util.Log.i(TAG, it) },
) : DvRpuSource {

    // The 8.1 tracks this source gave the manifest ([trackKey]); one source per extractor.
    private val accepted81 = mutableSetOf<String>()

    override fun prepare(target: DvSignallingDecision.Target, facts: DvTrackFacts): DvRpuSource.Prepared {
        val prepared = fallback.prepare(target, facts)
        if (manifest == null) return prepared
        return when (target) {
            DvSignallingDecision.Target.PROFILE_8_4 -> prepare84(prepared, facts, manifest)
            DvSignallingDecision.Target.PROFILE_8_1 ->
                static81?.let { prepare81(prepared, facts, manifest, it) } ?: prepared
        }
    }

    private fun prepare84(
        prepared: DvRpuSource.Prepared,
        facts: DvTrackFacts,
        manifest: ShotListManifests.Pending,
    ): DvRpuSource.Prepared {
        if (prepared !is DvRpuSource.Prepared.Ready) return prepared
        val target = DvSignallingDecision.Target.PROFILE_8_4
        val identity = facts.identity
            ?: return prepared.also {
                say("the track's identity is not known at track init; no manifest, profile ${target.label}, ${kept(prepared)}")
            }
        val opened = open(manifest, identity, target, kept(prepared)) ?: return prepared
        return DvRpuSource.Prepared.Ready(
            ShotListTrackRpus(
                opened.session,
                prepared.rpus,
                opened.key,
                onDrop = manifest::markDropped,
                profile = target.label,
                composer = composer.name,
                live = opened.reader(),
                log = log,
            ),
            "shot list ${opened.key}, fallback ${prepared.label}",
        )
    }

    private fun prepare81(
        prepared: DvRpuSource.Prepared,
        facts: DvTrackFacts,
        manifest: ShotListManifests.Pending,
        static81: DvRpuSource,
    ): DvRpuSource.Prepared {
        if (prepared is DvRpuSource.Prepared.Ready) return prepared
        val target = DvSignallingDecision.Target.PROFILE_8_1
        val identity = facts.identity
            ?: return prepared.also {
                say("the track's identity is not known at track init; no manifest, profile ${target.label}, ${kept(prepared)}")
            }
        val track = trackKey(identity)
        if (manifest.dropped) {
            if (track !in accepted81) {
                return prepared.also {
                    say("no manifest used: dropped earlier in this playback, profile ${target.label}, ${kept(prepared)}")
                }
            }
            val fallbackPrepared = static81.prepare(target, facts)
            say("no manifest used: dropped earlier in this playback, profile ${target.label}, ${kept(fallbackPrepared)}")
            return fallbackPrepared
        }
        val opened = open(manifest, identity, target, kept(prepared)) ?: return prepared
        val static = when (val made = static81.prepare(target, facts)) {
            is DvRpuSource.Prepared.Ready -> made
            is DvRpuSource.Prepared.Unavailable -> {
                opened.session.close()
                say(
                    "manifest ${opened.key} not used: no static 8.1 fallback (${made.reason}), " +
                        "digest ${opened.session.digest}, profile ${target.label}, ${kept(made)}"
                )
                return made
            }
        }
        accepted81 += track
        return DvRpuSource.Prepared.Ready(
            ShotListTrackRpus(
                opened.session,
                static.rpus,
                opened.key,
                onDrop = manifest::markDropped,
                profile = target.label,
                composer = COMPOSER_NA,
                live = opened.reader(),
                log = log,
            ),
            "shot list ${opened.key}, fallback ${static.label}",
        )
    }

    private class Opened(val session: PlaybackManifestSession, val key: String, private val live: LiveManifestFeed?) {
        /** What brings a live manifest's shots; only for a session that goes to a track, which closes it. */
        fun reader(): LiveManifestReader? = live?.let { LiveManifestReader(it, session) }
    }

    /** The manifest's session when it describes this file and track for [target], or null (logged). */
    private fun open(
        manifest: ShotListManifests.Pending,
        identity: DvTrackIdentity,
        target: DvSignallingDecision.Target,
        kept: String,
    ): Opened? {
        val fetched = manifest.awaitWithLive()
        if (fetched == null) {
            val reason = if (manifest.dropped) "dropped earlier in this playback" else "no manifest from the lookup"
            say("no manifest used: $reason, profile ${target.label}, $kept")
            return null
        }
        val key = fetched.identity.lookupKeyHex.take(12)
        val digest = PlaybackManifestSession.digestOf(fetched.json)
        val answer = if (fetched.live == null) {
            PlaybackManifestSession.open(fetched.json, native, applyLook)
        } else {
            PlaybackManifestSession.openLive(fetched.json, native, applyLook)
        }
        val session = when (val opened = answer) {
            is Outcome.Ok -> opened.value
            is Outcome.Failed -> return null.also {
                say("manifest $key refused by the parser: ${opened.code}, digest $digest, profile ${target.label}, $kept")
            }
        }
        val refusal = refusal(session, fetched.identity, identity, target)
        if (refusal != null) {
            session.close()
            say("manifest $key not used: $refusal, digest ${session.digest}, profile ${target.label}, $kept")
            return null
        }
        say(
            "manifest $key accepted for the track, ${identity.width}x${identity.height}, " +
                "digest ${session.digest}, profile ${target.label}, composer ${composerLabel(target)}, " +
                "${session.lookDescription()}, look switch ${DvManifestLook.switchState(applyLook)}" +
                if (fetched.live == null) "" else ", live"
        )
        return Opened(session, key, fetched.live)
    }

    /** Why the manifest does not describe this file and track, or null when every check passes. */
    private fun refusal(
        session: PlaybackManifestSession,
        source: ManifestSourceIdentity,
        track: DvTrackIdentity,
        target: DvSignallingDecision.Target,
    ): String? {
        val sourceCode = session.checkSource(source.sizeBytes, source.headSha256, source.tailSha256, source.lookupKey)
        if (sourceCode != Code.OK) return "source check $sourceCode"
        val timeBase = timeBase(track.timestampScaleNs) ?: return "TimestampScale ${track.timestampScaleNs} out of range"
        val trackCode = session.checkTrack(
            ManifestSourceIdentity.sha256(track.codecPrivate),
            track.width,
            track.height,
            timeBase.first,
            timeBase.second,
        )
        if (trackCode != Code.OK) return "track check $trackCode"
        when (target) {
            DvSignallingDecision.Target.PROFILE_8_4 -> {
                val composerCode = session.checkComposer(composer)
                if (composerCode != Code.OK) return "composer check $composerCode for $composer"
            }
            DvSignallingDecision.Target.PROFILE_8_1 -> {
                val profileCode = session.checkProfile81()
                if (profileCode != Code.OK) return "profile check $profileCode: not an 8.1 manifest"
            }
        }
        // A builder the library refuses would fail on the first injected AU; refuse it here instead.
        val builder = session.builder()
        if (builder is Outcome.Failed) return "builder ${builder.code}"
        return null
    }

    private fun composerLabel(target: DvSignallingDecision.Target): String = when (target) {
        DvSignallingDecision.Target.PROFILE_8_4 -> composer.name
        DvSignallingDecision.Target.PROFILE_8_1 -> COMPOSER_NA
    }

    private fun kept(prepared: DvRpuSource.Prepared): String = when (prepared) {
        is DvRpuSource.Prepared.Ready -> "keeps ${prepared.label}"
        is DvRpuSource.Prepared.Unavailable -> "track stays native"
    }

    private fun say(message: String) = log("DV_MANIFEST: $message")

    companion object {
        private const val TAG = "DvShotList"
        private const val NS_PER_SECOND = 1_000_000_000L
        private const val COMPOSER_NA = "n/a"

        /**
         * `adb shell setprop debug.nuvio.dv_manifest_hdr10 1` (DV4.10): PQ tracks take a playback manifest
         * too ([p81Source]), 0: they do not. Set, it wins over the player setting (DV4.13, on by default since DV4.11);
         * read once per extractor.
         */
        const val HDR10_SWITCH = "debug.nuvio.dv_manifest_hdr10"

        /** [timestampScaleNs] / 10^9 s in lowest terms, as the track check takes it, or null past Int. */
        internal fun timeBase(timestampScaleNs: Long): Pair<Int, Int>? {
            if (timestampScaleNs <= 0) return null
            val divisor = gcd(timestampScaleNs, NS_PER_SECOND)
            val num = timestampScaleNs / divisor
            val den = NS_PER_SECOND / divisor
            if (num > Int.MAX_VALUE) return null
            return num.toInt() to den.toInt()
        }

        /** One track of the file, as far as this source tells tracks apart: its CodecPrivate and size. */
        internal fun trackKey(identity: DvTrackIdentity): String =
            "${ManifestSourceIdentity.sha256(identity.codecPrivate).toHex()} ${identity.width}x${identity.height}"

        private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
    }
}

/**
 * The RPUs of a track with a playback manifest (ROADMAP DV4.1). Each AU goes to the manifest's matcher
 * with its raw ticks, its stored bytes and whether its block is laced (`AuInput`, DV4.7):
 *
 * - [AuVerdict.Inject]: the shot's RPU from the manifest's builder, with the matcher's scene refresh;
 * - [AuVerdict.Fallback] (before the first IRAP after a start or a seek, a non-picture AU, a picture
 *   outside the coverage): [fallback]'s RPU;
 * - [AuVerdict.Pending] (a live manifest only, DV4.20): [live] brings the next chunk, for which it may wait, and
 *   the matcher is asked again for the same AU (DV4.21). Without a chunk [fallback]'s RPU, and the matcher skips
 *   to the next IRAP in finished shots;
 * - [AuVerdict.Rejected], or a matcher or builder failure: [fallback]'s RPU for the rest of the playback,
 *   seeks included; [onDrop] keeps the file's manifest dropped when the track is prepared again.
 *
 * An AU whose provider differs from the AU before it in the same generation is marked
 * [AuRpu.providerSwitch], so [ConvertedTrackInjector] sets the scene refresh by `DESIGN.md` 2.2. The first
 * AU after a reset has no AU before it and carries no switch. Owns [session], [live] and [fallback] until
 * [release].
 */
@UnstableApi
internal class ShotListTrackRpus(
    private val session: PlaybackManifestSession,
    private val fallback: TrackRpus,
    private val name: String,
    private val onDrop: () -> Unit = {},
    private val profile: String = "unknown",
    private val composer: String = "n/a",
    private val live: LiveManifestReader? = null,
    private val log: (String) -> Unit = { android.util.Log.i(TAG, it) },
) : TrackRpus {

    override val first: ShotRpu get() = fallback.first

    // Every shot has its own L1; an 8.4 RPU is far below 64 KiB.
    override val minNalLengthFieldLength: Int get() = maxOf(2, fallback.minNalLengthFieldLength)

    private var dropped = false
    private var dropReason: String? = null
    // Whether the previous AU of this generation had the manifest's RPU; null at its start.
    private var previousFromManifest: Boolean? = null
    private var injected = 0L
    private var fellBack = 0L
    private var graded = 0L
    private var measuredL1 = 0L
    private var lookUnknown = 0L
    private var gradedLookName: String? = null
    private var fellBackNoShot = 0L
    private var fellBackRefusedArg = 0L
    private var fellBackAtEdge = 0L
    private var fellBackAfterDrop = 0L
    private var loggedGraded = false
    private var loggedMeasuredL1 = false
    private var loggedLookUnknown = false
    private var loggedFallback = false
    // Since the matcher skipped an AU at a live manifest's edge, until it joins again.
    private var pastEdge = false
    // A release may come from another thread while the loading thread is in [next], waiting at the edge. Each side
    // writes its own flag before it reads the other's, so the summary comes from whichever is last, with every AU.
    @Volatile
    private var released = false
    @Volatile
    private var inNext = false
    private val summarized = AtomicBoolean()

    private enum class FallbackReason { NO_SHOT, AT_EDGE, REFUSED_ARGUMENT, AFTER_DROP }

    private val shots = object : LinkedHashMap<Int, ShotRpu>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ShotRpu>?) = size > SHOT_CACHE
    }

    override fun next(sample: ByteArray, length: Int, nalUnitLengthFieldLength: Int, au: AuInput): AuRpu {
        inNext = true
        try {
            return rpuOf(sample, length, nalUnitLengthFieldLength, au)
        } finally {
            inNext = false
            if (released) summarize()
        }
    }

    private fun rpuOf(sample: ByteArray, length: Int, nalUnitLengthFieldLength: Int, au: AuInput): AuRpu {
        val fallbackReason: FallbackReason
        if (!dropped) {
            var outcome = session.next(au.ticks, sample, 0, length, au.laced)
            // The session's lock is free while the reader waits.
            while (live != null && outcome == PENDING && live.onPending()) {
                outcome = session.next(au.ticks, sample, 0, length, au.laced)
            }
            when (outcome) {
                is Outcome.Ok -> when (val verdict = outcome.value) {
                    is AuVerdict.Inject -> {
                        pastEdge = false
                        val shot = shot(verdict)
                        if (shot != null) return fromManifest(shot, verdict, au)
                        fallbackReason = FallbackReason.AFTER_DROP
                    }
                    AuVerdict.Fallback -> fallbackReason = if (pastEdge) FallbackReason.AT_EDGE else FallbackReason.NO_SHOT
                    // Only a live manifest says this (DV4.20): its next chunk is not here, and waiting is not safe.
                    AuVerdict.Pending -> {
                        val code = session.skipPending()
                        if (code != Code.OK) drop("the matcher skip failed: $code")
                        pastEdge = live != null
                        fallbackReason = when {
                            dropped -> FallbackReason.AFTER_DROP
                            pastEdge -> FallbackReason.AT_EDGE
                            else -> FallbackReason.NO_SHOT
                        }
                    }
                    is AuVerdict.Rejected -> {
                        drop("rejected (${verdict.reason}) at decode index ${verdict.decodeIndex ?: "?"}, AU ${au.decodeIndex} of the generation")
                        fallbackReason = FallbackReason.AFTER_DROP
                    }
                }
                // A refused argument leaves the matcher as it was: this AU only keeps the fallback.
                is Outcome.Failed -> if (outcome.code == Code.BAD_ARGUMENT) {
                    fallbackReason = FallbackReason.REFUSED_ARGUMENT
                } else {
                    drop("the matcher failed: ${outcome.code}")
                    fallbackReason = FallbackReason.AFTER_DROP
                }
            }
        } else {
            fallbackReason = FallbackReason.AFTER_DROP
        }
        return fromFallback(sample, length, nalUnitLengthFieldLength, au, fallbackReason)
    }

    private fun shot(verdict: AuVerdict.Inject): ShotRpu? {
        shots[verdict.shot]?.let { return it }
        return when (val rendered = session.renderShot(verdict.shot, verdict.l1)) {
            is Outcome.Ok -> rendered.value.also { shots[verdict.shot] = it }
            is Outcome.Failed -> null.also { drop("shot ${verdict.shot} could not be rendered: ${rendered.code}") }
        }
    }

    private fun fromManifest(shot: ShotRpu, verdict: AuVerdict.Inject, au: AuInput): AuRpu {
        val switched = previousFromManifest == false
        previousFromManifest = true
        injected++
        when (val output = session.shotOutput()) {
            PlaybackManifestSession.ShotOutput.GRADED -> {
                graded++
                if (!loggedGraded) {
                    loggedGraded = true
                    val look = session.lookName()
                    gradedLookName = (look as? Outcome.Ok)?.value
                    say("manifest $name first output: graded, shot ${verdict.shot}, look ${lookLabel(look, output)}, decode index ${au.decodeIndex}, ticks ${au.ticks}")
                }
            }
            PlaybackManifestSession.ShotOutput.MEASURED_L1 -> {
                measuredL1++
                if (!loggedMeasuredL1) {
                    loggedMeasuredL1 = true
                    say("manifest $name first output: measured L1, shot ${verdict.shot}, look ${lookLabel(session.lookName(), output)}, decode index ${au.decodeIndex}, ticks ${au.ticks}")
                }
            }
            PlaybackManifestSession.ShotOutput.LOOK_UNKNOWN -> {
                lookUnknown++
                if (!loggedLookUnknown) {
                    loggedLookUnknown = true
                    say("manifest $name first output: look unknown, shot ${verdict.shot}, look ${lookLabel(session.lookName(), output)}, decode index ${au.decodeIndex}, ticks ${au.ticks}")
                }
            }
        }
        return AuRpu(shot, verdict.sceneRefresh, providerSwitch = switched)
    }

    private fun fromFallback(
        sample: ByteArray,
        length: Int,
        nalUnitLengthFieldLength: Int,
        au: AuInput,
        reason: FallbackReason,
    ): AuRpu {
        val rpu = fallback.next(sample, length, nalUnitLengthFieldLength, au)
        val switched = previousFromManifest == true
        previousFromManifest = false
        fellBack++
        when (reason) {
            FallbackReason.NO_SHOT -> fellBackNoShot++
            FallbackReason.AT_EDGE -> fellBackAtEdge++
            FallbackReason.REFUSED_ARGUMENT -> fellBackRefusedArg++
            FallbackReason.AFTER_DROP -> fellBackAfterDrop++
        }
        if (!loggedFallback) {
            loggedFallback = true
            say("manifest $name first output: fallback (${fallbackReasonLabel(reason)}), decode index ${au.decodeIndex}, ticks ${au.ticks}")
        }
        return if (switched) AuRpu(rpu.shot, rpu.sceneRefresh, providerSwitch = true) else rpu
    }

    private fun lookLabel(look: Outcome<String?>, output: PlaybackManifestSession.ShotOutput): String = when (look) {
        is Outcome.Failed -> "unknown (${look.code})"
        is Outcome.Ok -> when {
            look.value == null -> "none"
            output == PlaybackManifestSession.ShotOutput.GRADED -> look.value
            else -> "${look.value} (not selected)"
        }
    }

    private fun fallbackReasonLabel(reason: FallbackReason): String = when (reason) {
        FallbackReason.NO_SHOT -> "no shot from the matcher"
        FallbackReason.AT_EDGE -> "at the live edge"
        FallbackReason.REFUSED_ARGUMENT -> "refused argument"
        FallbackReason.AFTER_DROP -> dropReason?.let { "after drop: $it" } ?: "after drop"
    }

    private fun drop(reason: String) {
        // After the release every call fails, which says nothing about the manifest.
        if (dropped || released) return
        dropped = true
        dropReason = reason
        onDrop()
        say("manifest $name dropped: $reason; the fallback for the rest of the playback")
    }

    override fun onReset() {
        previousFromManifest = null
        pastEdge = false
        if (!dropped) {
            val code = session.reset()
            if (code != Code.OK) drop("the matcher reset failed: $code")
        }
        fallback.onReset()
    }

    override fun release() {
        if (released) return
        released = true
        live?.close()
        if (!inNext) summarize()
        session.close()
        fallback.release()
    }

    /** Logs the release line, once. */
    private fun summarize() {
        if (summarized.compareAndSet(false, true)) say(releaseSummary())
    }

    private fun releaseSummary(): String {
        val manifestSplit = buildList {
            if (graded > 0L) add("$graded graded (${gradedLookName ?: "unknown"})")
            if (measuredL1 > 0L) add("$measuredL1 measured L1")
            if (lookUnknown > 0L) add("$lookUnknown look unknown")
        }
        val fallbackSplit = buildList {
            if (fellBackNoShot > 0L) add("$fellBackNoShot no shot from the matcher")
            if (fellBackAtEdge > 0L) add("$fellBackAtEdge at the live edge")
            if (fellBackRefusedArg > 0L) add("$fellBackRefusedArg refused argument")
            if (fellBackAfterDrop > 0L) {
                val reason = dropReason?.let { " ($it)" } ?: ""
                add("$fellBackAfterDrop after drop$reason")
            }
        }
        val details = buildList {
            if (manifestSplit.isNotEmpty()) add("manifest: ${manifestSplit.joinToString(", ")}")
            if (fallbackSplit.isNotEmpty()) add("fallback: ${fallbackSplit.joinToString(", ")}")
            if (live != null) add("live: ${live.waitSummary()}")
            add("digest ${session.digest}, profile $profile, composer $composer, look switch ${DvManifestLook.switchState(session.applyLook)}")
        }
        return "manifest $name: $injected AUs from the manifest, $fellBack from the fallback (${details.joinToString("; ")})"
    }

    private fun say(message: String) = log("DV_MANIFEST: $message")

    private companion object {
        const val TAG = "DvShotList"
        const val SHOT_CACHE = 32
        val PENDING = Outcome.Ok(AuVerdict.Pending)
    }
}
