package com.nuvio.tv.core.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.DolbyVisionConfig
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor
import com.nuvio.tv.core.util.DebugSwitches
import java.io.ByteArrayOutputStream

/**
 * The sources a real extractor uses: [DolbyVisionMatroskaTransformer]'s switches reach them here. DV4.1:
 * with a [shotList] fetch, 8.4 takes its L1 from the file's playback manifest over the static provider.
 */
@UnstableApi
internal fun defaultRpuSource(
    hdr10PlusEnabled: Boolean,
    seiStaticEnabled: Boolean,
    native: Hdr10PlusNative = Hdr10PlusNative.Library,
    shotList: ShotListManifests.Pending? = null,
): DvRpuSource {
    val composer = StaticDvRpuSource.composerFor(DebugSwitches.flag(StaticDvRpuSource.CANARY_SWITCH))
    val static84 = StaticDvRpuSource(composer)
    return DvRpuSources(
        if (shotList == null) static84 else ShotListDvRpuSource(static84, composer, shotList),
        p81Source(Hdr10PlusDvRpuSource(enabled = hdr10PlusEnabled, native = native, seiStatic = seiStaticEnabled), shotList, native, seiStaticEnabled),
    )
}

/**
 * App-level (AAR mode) implementation of the vendored Matroska extractor's
 * [MatroskaExtractor.DolbyVisionSampleTransformer] seam.
 *
 * Performs the DV7 to DV8.1 conversion for MKV, wired to [DoviBridge]. The
 * extractor calls:
 *
 *  - [onDolbyVisionBlockAdditionalData] when it reads the DV7 enhancement-layer
 *    RPU from a Matroska BlockAdditional; we convert it to an 8.1 RPU NAL.
 *  - [transformHevcSample] just before committing the HEVC sample; we rewrite
 *    the base-layer NALs (dropping EL NALs, converting any in-band RPU) and
 *    append the converted BlockAdditional RPU.
 *  - [onDolbyVisionCodecString] when building the output Format; dvhe.07/dvh1.07
 *    becomes dvhe.08/dvh1.08 to advertise single-layer 8.1.
 *
 * Mode selection, the manual-DV8.1 mode-2 default and its per-RPU fallback to
 * mode 1 all come from [config], so behaviour matches the MP4/TS path in
 * [DolbyVisionExtractorsFactory].
 *
 * DV2.7: a track without Dolby Vision that DV2.3 converts gets its RPUs from
 * [rpuSource] ([prepareDolbyVisionConversion] at track init, which keeps the
 * track native when there is no RPU) and [injectDolbyVisionRpu] per AU,
 * written by one [ConvertedTrackInjector] per track. DV3.1: an HDR10+ track's
 * RPUs change per scene; [onRelease] frees their native builder. DV3.4:
 * [updateDolbyVisionConversion] replaces a track's RPU source when its first AU
 * adds static metadata.
 *
 * With [cmV40Upgrade], an RPU a Dolby Vision track already carries (in the sample and kept
 * as read, or just converted from Profile 7) gains the CM v4.0 extension when it has only
 * CM v2.9 metadata. Unconverted Profile 7 and stripped RPUs are not touched, and neither is
 * a BlockAdditional RPU kept as read, which no path appends to its sample.
 *
 * DV8.6: with [cmV40Look] too, a Profile 8.1 track and a Profile 7 track that converts to 8.1
 * look up the file's playback manifest ([onDolbyVisionTrackIdentity]). Each AU of such a track goes
 * to the manifest's matcher before anything in it changes, and the in-band RPUs of an AU with a shot
 * take that shot's look. A BlockAdditional RPU converted from Profile 7 gets the plain upgrade.
 */
@UnstableApi
internal class DolbyVisionMatroskaTransformer(
    private val config: DolbyVisionConversionConfig,
    private val stripRpuOnly: Boolean = false,
    private val stripHdr10PlusSei: Boolean = false,
    private val injectHdr10Sei: Boolean = false,
    private val zeroDoviLevel5: Boolean = false,
    private val zeroLevel5Rpu: (sample: ByteArray, offset: Int, len: Int) -> Int = DoviBridge::zeroDoviLevel5NonAllocating,
    private val rpuOutputBuffer: () -> ByteArray = { DoviBridge.rpuOutBuffer },
    // CM v2.9 RPUs gain the CM v4.0 extension; null is off.
    private val cmV40Upgrade: DvCmV40Upgrade? = null,
    // DV2.7: the RPUs of tracks converted from HDR10 or HLG, and the scene-refresh debug switch.
    // DV3.2: the HLG composer comes from debug.nuvio.dv_hlg_canary, read once per extractor.
    // DV3.1: 8.1 from HDR10+, off with debug.nuvio.dv_hdr10plus 0 (then the first AU is not scanned).
    private val hdr10PlusEnabled: Boolean = DebugSwitches.flag(Hdr10PlusDvRpuSource.SWITCH) != false,
    // DV3.4: the static metadata of the SEI, off with debug.nuvio.dv_sei_static 0.
    private val seiStaticEnabled: Boolean = DebugSwitches.flag(Hdr10PlusDvRpuSource.SEI_STATIC_SWITCH) != false,
    // DV4.1: the file's playback manifest, fetched by lookup_key while the extractor reads up to the Tracks.
    shotList: ShotListManifests.Pending? = null,
    private val rpuSource: DvRpuSource = defaultRpuSource(hdr10PlusEnabled, seiStaticEnabled, shotList = shotList),
    private val refreshEveryStart: Boolean = DebugSwitches.flag(REFRESH_EVERY_START_SWITCH) == true,
    // DV8.6: the look of the file's playback manifest for the RPUs of Dolby Vision tracks; only with cmV40Upgrade.
    private val cmV40Look: DvCmV40Look? = null,
) : MatroskaExtractor.DolbyVisionSampleTransformer {

    private var lastTransformedLength = 0

    // HDR10 SEI NALs (MDCV/CLLI) built once per stream from the RPU
    // static metadata, injected on the strip path so non-DV HDR10 sinks tone-map
    // correctly. Null until first resolved; empty-checked before use.
    private var cachedHdr10SeiNals: List<ByteArray>? = null

    // Logs the strip-path injection outcome once per stream, so a log capture can
    // tell "injected" from "skipped as already-present".
    private var injectOutcomeLogged = false

    // Reused across samples; grows to the largest frame once.
    private val scratch = ExposedByteArrayOutputStream(64 * 1024)
    // HDR10+ stripping reads from scratch's array, so it writes into its own.
    private val hdr10PlusScratch = ExposedByteArrayOutputStream(64 * 1024)

    // Cached per-stream once resolved. SEI carrying mastering-display/CLL info
    // is typically only sent on keyframes, so we keep checking each sample
    // until we find it or hit the detection window, rather than deciding off
    // just the first frame.
    private var dv5StripDecision: Boolean? = null
    private var dv5DetectionSamplesChecked = 0

    private fun shouldStripDv5Rpu(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        dv5StripDecision?.let { return it }
        val detected = HevcDvRpuStripper.containsHdr10StaticMetadataSei(
            sample, sampleLength, nalUnitLengthFieldLength
        )
        if (detected) {
            dv5StripDecision = true
            android.util.Log.i("DVStrip", "DV5_STRIP_DECISION: hdr10StaticSeiPresent=true -> STRIP")
            return true
        }
        dv5DetectionSamplesChecked++
        if (dv5DetectionSamplesChecked >= DV5_DETECTION_SAMPLE_LIMIT) {
            dv5StripDecision = false
            android.util.Log.i("DVStrip", "DV5_STRIP_DECISION: hdr10StaticSeiPresent=false after $dv5DetectionSamplesChecked samples -> SKIP")
            return false
        }
        return false
    }

    // Reuses the package-private ExposedByteArrayOutputStream from HevcDvRpuStripper.kt

    // True when pendingDolbyVisionBlockAdditionalData holds bytes already
    // converted by the hook below (the extractor stores our return value), so
    // transformHevcSample must append them verbatim rather than converting a
    // second time. The extractor calls the hook and the transform on the same
    // thread in block order, and laced frames sharing one BlockAdditional all
    // see the same (flag, bytes) pair, so the pairing holds.
    private var pendingRpuPreConverted = false
    private var consecutiveRpuFailures = 0
    private var rpuConversionAbandoned = false
    private var droppedRpuCount = 0L

    // EL-type detection runs once per stream, on the first in-band
    // RPU seen by the rewriter. (The BlockAdditional hook path is not probed:
    // the content class that uses it -- P8 hybrids with bare RPUs -- has no
    // enhancement layer to type.)
    private var elTypeProbed = false
    // Once-per-stream RPU static-metadata probe state (diagnostics only).
    private var metadataProbed = false
    private var metadataProbeAttempts = 0
    private var elLayerProbeAttempts = 0

    private fun probeElType(sample: ByteArray, offset: Int, nalSize: Int) {
        val code = DoviBridge.detectRpuElType(sample, offset, nalSize)
        config.stats.recordElType(code)
    }

    /**
     * Reads the RPU's static HDR metadata once per stream for
     * Diagnostics. Called from the top of [transformHevcSample] so it covers
     * both the strip (non-DV sink) and convert paths. Best-effort and
     * read-only; attempt-bounded so a stream whose RPU never rides in-band
     * (e.g. dual-track BlockAdditional, not covered here) can't scan forever.
     */
    private fun probeRpuMetadata(sample: ByteArray, sampleLength: Int, nalUnitLengthFieldLength: Int) {
        if (metadataProbed || metadataProbeAttempts >= METADATA_PROBE_ATTEMPT_LIMIT) return
        if (!DoviBridge.isAvailable()) return
        metadataProbeAttempts++
        HevcDvRpuStripper.findRpuNalLengthDelimited(sample, sampleLength, nalUnitLengthFieldLength)?.let { rpu ->
            metadataProbed = true
            val meta = DoviBridge.getRpuStaticMetadata(sample, rpu.first, rpu.second)
            config.stats.recordRpuMetadata(meta)
            android.util.Log.i(
                "DVMetaProbe",
                "hookA mkv rpuLen=${rpu.second} meta=${meta?.toDiagnosticLine() ?: "null"}"
            )
        }
    }

    /** Off (native): FEL/MEL from the first in-band RPU, and whether the EL rides in the same sample. Read-only. */
    private fun probeElLayer(sample: ByteArray, sampleLength: Int, nalUnitLengthFieldLength: Int) {
        if (elTypeProbed || elLayerProbeAttempts >= METADATA_PROBE_ATTEMPT_LIMIT || !DoviBridge.isAvailable()) return
        elLayerProbeAttempts++
        val rpu = HevcDvRpuStripper.findRpuNalLengthDelimited(sample, sampleLength, nalUnitLengthFieldLength) ?: return
        elTypeProbed = true
        probeElType(sample, rpu.first, rpu.second)
        config.stats.recordElPresent(
            HevcDvRpuStripper.hasEnhancementLayerLengthDelimited(sample, sampleLength, nalUnitLengthFieldLength)
        )
    }

    override fun onDolbyVisionBlockAdditionalData(
        blockAdditionalData: ByteArray?,
        blockAddIdType: Int,
        dolbyVisionConfigBytes: ByteArray?
    ): ByteArray? {
        pendingRpuPreConverted = false
        if (blockAdditionalData == null) return null
        if (stripRpuOnly) return ByteArray(0)
        val profile = resolveProfile(null, dolbyVisionConfigBytes)
        if (!config.shouldConvert(profile)) {
            // Upstream's L5 rewrite only. A BlockAdditional RPU kept as read never reaches its sample
            // (transformHevcSample appends one only when it converts it), so the CM v4.0 upgrade
            // has nothing to change here.
            return if (zeroDoviLevel5 && profile != 7) zeroRpuLevel5Nal(blockAdditionalData) else null
        }
        // Fail fast: a stream that is failing every frame stops burning two
        // libdovi calls per frame for nothing.
        if (rpuConversionAbandoned) {
            registerRpuFailure()
            return null
        }
        // The only conversion site for the BlockAdditional RPU; transformHevcSample
        // appends the stored result verbatim.
        val converted = convertRpuNal(blockAdditionalData, config.conversionMode(profile))
        if (converted != null) {
            pendingRpuPreConverted = true
            consecutiveRpuFailures = 0
            return converted
        }
        registerRpuFailure()
        return null
    }

    /**
     * A failed conversion DROPS the RPU instead of forwarding raw P7 bytes
     * (or an unparseable blob) under dvhe.08 signalling, which would give a
     * stream whose codec string and per-frame metadata disagree. The
     * base layer continues (effectively HDR10). After
     * [RPU_FAILURE_ABANDON_THRESHOLD] consecutive failures the per-frame
     * conversion attempts stop entirely for this stream.
     */
    private fun registerRpuFailure() {
        consecutiveRpuFailures++
        droppedRpuCount++
        config.stats.recordRpuDrop()
        if (consecutiveRpuFailures == 1 || consecutiveRpuFailures % 100 == 0) {
            android.util.Log.w(
                TAG,
                "DV7_MKV: RPU conversion failed; dropping RPU " +
                    "(consecutive=$consecutiveRpuFailures dropped=$droppedRpuCount)"
            )
        }
        if (!rpuConversionAbandoned && consecutiveRpuFailures >= RPU_FAILURE_ABANDON_THRESHOLD) {
            rpuConversionAbandoned = true
            android.util.Log.e(
                TAG,
                "DV7_MKV: $RPU_FAILURE_ABANDON_THRESHOLD consecutive RPU conversion " +
                    "failures; abandoning conversion for this stream " +
                    "(RPUs dropped, base layer continues as HDR10)"
            )
        }
    }

    override fun needsDolbyVisionIdr(): Boolean = runCatching {
        MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
            .any { it.name == OMX_DV_ST_DECODER }
    }.getOrDefault(false)

    // Strip mode removes every RPU, so it never signals a conversion (the gate excludes it too).
    override fun isDolbyVisionConversionEnabled(): Boolean = config.convertNonDolbyVision && !stripRpuOnly

    override fun convertsHdr10Plus(): Boolean = isDolbyVisionConversionEnabled() && hdr10PlusEnabled

    override fun readsSeiStatic(): Boolean = convertsHdr10Plus() && seiStaticEnabled

    override fun onDolbyVisionConversionSignalled(trackId: Int, decision: DvSignallingDecision.Convert) {
        config.stats.recordConvertedTrack(decision.target)
    }

    // DV2.7: one injector per converted track, keyed by track number.
    private val convertedTracks = HashMap<Int, ConvertedTrackInjector>()
    private var injectFailureLogged = false

    override fun prepareDolbyVisionConversion(
        trackId: Int,
        decision: DvSignallingDecision.Convert,
        nalUnitLengthFieldLength: Int,
        facts: DvTrackFacts
    ): DvSignallingDecision {
        // A track prepared again (the first AU after track init, a Tracks element read again) starts over.
        convertedTracks.remove(trackId)?.release()
        return when (val prepared = rpuSource.prepare(decision.target, facts)) {
            is DvRpuSource.Prepared.Ready -> {
                val reason = install(trackId, prepared, nalUnitLengthFieldLength)
                if (reason == null) decision else DvSignallingDecision.Native("no RPU: $reason")
            }
            is DvRpuSource.Prepared.Unavailable -> DvSignallingDecision.Native("no RPU: ${prepared.reason}")
        }
    }

    override fun updateDolbyVisionConversion(
        trackId: Int,
        decision: DvSignallingDecision.Convert,
        nalUnitLengthFieldLength: Int,
        facts: DvTrackFacts
    ) {
        val current = convertedTracks[trackId] ?: return
        val reason = when (val prepared = rpuSource.prepare(decision.target, facts)) {
            is DvRpuSource.Prepared.Ready -> install(trackId, prepared, nalUnitLengthFieldLength)
            is DvRpuSource.Prepared.Unavailable -> prepared.reason
        }
        if (reason == null) {
            current.release()
        } else {
            android.util.Log.w(TAG, "DV_INJECT track $trackId: the first AU's static SEI is not used: $reason")
        }
    }

    /**
     * Makes [prepared] the track's injector and returns null, or the reason it cannot hold every AU's
     * RPU; [prepared] is then released and the track keeps what it had.
     */
    private fun install(trackId: Int, prepared: DvRpuSource.Prepared.Ready, nalUnitLengthFieldLength: Int): String? {
        val first = prepared.rpus.first
        val reason = when {
            nalUnitLengthFieldLength < prepared.rpus.minNalLengthFieldLength ->
                "a $nalUnitLengthFieldLength-byte NAL length cannot hold every RPU of this source"
            !ConvertedTrackInjector.fits(first, nalUnitLengthFieldLength) ->
                "${first.size(true)} bytes do not fit a $nalUnitLengthFieldLength-byte NAL length"
            else -> null
        }
        if (reason != null) {
            // Every AU would go out without its RPU.
            prepared.rpus.release()
            return reason
        }
        convertedTracks[trackId] = ConvertedTrackInjector(prepared.rpus, refreshEveryStart)
        val refresh = if (refreshEveryStart) "frame 0 and every start" else "frame 0 only"
        android.util.Log.i(
            TAG,
            "DV_INJECT track $trackId: ${prepared.label}, RPU ${first.size(true)}/" +
                "${first.size(false)} bytes, scene refresh on $refresh"
        )
        return null
    }

    override fun onHevcMasteringDisplay(trackId: Int, containerPrimaries: FloatArray?, hvcCSeiStatic: DvSeiStatic?) {
        cmV40Upgrade?.onTrack(containerPrimaries, hvcCSeiStatic?.masteringPrimaries, trackId)
    }

    override fun onDolbyVisionTrack(trackId: Int) {
        cmV40Upgrade?.selectTrack(trackId)
        cmV40Look?.selectTrack(trackId)
    }

    override fun onDolbyVisionTrackIdentity(trackId: Int, dolbyVisionConfigBytes: ByteArray, identity: DvTrackIdentity?) {
        val look = cmV40Look ?: return
        val upgrade = cmV40Upgrade ?: return
        if (stripRpuOnly) return
        val kind = lookTrackKind(dolbyVisionConfigBytes) ?: return
        if (look.onTrack(trackId, identity, kind)) upgrade.onLookOpened()
    }

    /**
     * DV8.6: the track's name in the log when its in-band RPUs reach the upgrade as 8.1 RPUs, which a
     * manifest of its HDR10 base layer may give a look: Profile 8 with an HDR10 base layer
     * (compatibility id 1), and Profile 7 that converts. Null for every other track: Profile 5, 8.2, 8.4
     * and unconverted Profile 7.
     */
    private fun lookTrackKind(dolbyVisionConfigBytes: ByteArray): String? =
        when (resolveProfile(null, dolbyVisionConfigBytes)) {
            8 -> "Profile 8.1".takeIf { DolbyVisionBaseLayerColor.compatibilityId(dolbyVisionConfigBytes) == 1 }
            7 -> "Profile 7".takeIf { config.shouldConvert(7) }
            else -> null
        }

    // DV8.6: the raw ticks and lace count of the AU the next transformHevcSample carries, and its shot.
    private var auTicks = 0L
    private var auLaceCount = 1
    private var auTicksKnown = false
    private var auShot: DvCmV40Look.Shot? = null

    override fun onSampleTicks(ticks: Long, laceCount: Int) {
        auTicks = ticks
        auLaceCount = laceCount
        auTicksKnown = true
    }

    /** The AU's shot in its track's manifest; an AU without its ticks is not matched. */
    private fun lookShot(sample: ByteArray, sampleLength: Int): DvCmV40Look.Shot? {
        val look = cmV40Look ?: return null
        if (!auTicksKnown) return null
        auTicksKnown = false
        return look.onAccessUnit(sample, sampleLength, auTicks, auLaceCount)
    }

    override fun onRelease() {
        for (injector in convertedTracks.values) injector.release()
        convertedTracks.clear()
        auShot = null
        cmV40Look?.release()
        cmV40Upgrade?.onRelease()
    }

    override fun injectDolbyVisionRpu(
        trackId: Int,
        sampleLengthDelimitedData: ByteArray?,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        streamStart: Boolean,
        timeUs: Long,
        ticks: Long,
        laceCount: Int
    ): ByteArray? {
        val sample = sampleLengthDelimitedData ?: return null
        val injector = convertedTracks[trackId] ?: return null
        lastTransformedLength = sampleLength
        // The HDR10+ payload is read here, before the strip mode below removes it.
        if (!injector.inject(sample, sampleLength, nalUnitLengthFieldLength, streamStart, timeUs, ticks, laceCount, scratch)) {
            // The extractor's Annex B writer refuses the same sample; the RPU cannot go anywhere.
            if (!injectFailureLogged) {
                injectFailureLogged = true
                android.util.Log.w(TAG, "DV_INJECT track $trackId: a sample's NAL lengths do not parse; kept as read")
            }
            return null
        }
        val injected = finishScratch()
        return stripHdr10PlusIfEnabled(injected, lastTransformedLength, nalUnitLengthFieldLength) ?: injected
    }

    override fun onReset() {
        for (injector in convertedTracks.values) injector.onReset()
        auShot = null
        auTicksKnown = false
        cmV40Look?.onReset()
    }

    override fun shouldTransform(codecs: String?, dolbyVisionConfigBytes: ByteArray?): Boolean {
        if (stripHdr10PlusSei) return true
        val isDv = isHevcDolbyVision(codecs, dolbyVisionConfigBytes)
        if (stripRpuOnly) return isDv
        val profile = resolveProfile(codecs, dolbyVisionConfigBytes)
        // Unconverted Profile 7 (the AM9's native FEL path) keeps its RPUs untouched until a rewrite is tried on it.
        if (rewritesRpus && isDv && profile != 7) return true
        if (config.observeProfile7 && isDv && profile == 7) return true
        return config.shouldConvert(profile)
    }

    override fun probesFirstSample(codecs: String?, dolbyVisionConfigBytes: ByteArray?): Boolean =
        config.relabelUnlabelledP5 && UnlabelledDolbyVision.isCandidate(null, codecs, dolbyVisionConfigBytes)

    override fun relabelFromFirstSample(
        format: Format,
        sampleLengthDelimitedData: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Format? {
        val relabelled = UnlabelledDolbyVision.relabel(
            format, sampleLengthDelimitedData, sampleLength, nalUnitLengthFieldLength
        ) ?: return null
        config.stats.recordSourceProfile(5)
        android.util.Log.i(TAG, "Unlabelled Dolby Vision Profile 5 track, playing as ${relabelled.codecs}")
        return relabelled
    }

    private fun isHevcDolbyVision(codecs: String?, dolbyVisionConfigBytes: ByteArray?): Boolean {
        val lower = codecs?.trim()?.lowercase()
        if (lower != null && (
                lower.startsWith("dav1.") ||
                lower.startsWith("av01.") ||
                lower.startsWith("dvav.") ||
                lower.startsWith("dva1.")
            )
        ) {
            return false
        }
        return lower?.startsWith("dvhe.") == true ||
            lower?.startsWith("dvh1.") == true ||
            (dolbyVisionConfigBytes != null && dolbyVisionConfigBytes.isNotEmpty())
    }

    override fun onHevcSample(
        sampleSizeBytes: Int,
        blockAdditionalData: ByteArray?,
        dolbyVisionConfigBytes: ByteArray?
    ) {
        // Telemetry-only seam; nothing to do.
    }

    override fun lastTransformedSampleLength(): Int = lastTransformedLength

    // HUD: media time of the sample the next transformHevcSample call carries.
    private var sampleTimeUs = C.TIME_UNSET

    override fun onSampleTimeUs(timeUs: Long) {
        sampleTimeUs = timeUs
    }

    /** Live RPU display-management summary for the HUD, from the source RPU (before conversion), every ~0.5 s. */
    private fun sampleLiveDm(sample: ByteArray, sampleLength: Int, nalUnitLengthFieldLength: Int) {
        val timeUs = sampleTimeUs
        if (timeUs == C.TIME_UNSET || !DoviBridge.isAvailable()) return
        val writer = config.stats.LIVE_DM_WRITER_EXTRACTOR
        if (!config.stats.shouldSampleLiveDm(writer, timeUs)) return
        val rpu = HevcDvRpuStripper.findRpuNalLengthDelimited(sample, sampleLength, nalUnitLengthFieldLength)
        config.stats.recordLiveDm(
            writer, timeUs, rpu?.let { DoviBridge.getRpuDmInfo(sample, it.first, it.second) }
        )
    }

    override fun transformHevcSample(
        sampleLengthDelimitedData: ByteArray?,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        blockAdditionalData: ByteArray?,
        dolbyVisionConfigBytes: ByteArray?
    ): ByteArray? {
        val sample = sampleLengthDelimitedData ?: return null
        val profile = resolveProfile(null, dolbyVisionConfigBytes)

        lastTransformedLength = sampleLength

        probeRpuMetadata(sample, sampleLength, nalUnitLengthFieldLength)
        sampleLiveDm(sample, sampleLength, nalUnitLengthFieldLength)
        cmV40Upgrade?.onAccessUnit(sample, sampleLength, nalUnitLengthFieldLength)
        // DV8.6: the AU as stored, before the EL strip, gives the shot its in-band RPUs take.
        auShot = lookShot(sample, sampleLength)

        if (stripRpuOnly) {
            if (profile == 5) {
                if (!shouldStripDv5Rpu(sample, sampleLength, nalUnitLengthFieldLength)) {
                    if (rewritesRpus && rewriteRpusInMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength)) {
                        val sanitized = finishScratch()
                        return stripHdr10PlusIfEnabled(sanitized, lastTransformedLength, nalUnitLengthFieldLength) ?: sanitized
                    }
                    return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
                }
            }
            // Use the shared ExposedByteArrayOutputStream scratch buffer to avoid GC allocations on every frame
            val changed = HevcDvRpuStripper.stripRpuLengthDelimited(
                sample, sampleLength, nalUnitLengthFieldLength, scratch
            )
            if (changed) {
                val stripped = finishScratch()
                val afterHdr10Plus =
                    stripHdr10PlusIfEnabled(stripped, lastTransformedLength, nalUnitLengthFieldLength) ?: stripped
                return injectHdr10SeiIfEnabled(
                    afterHdr10Plus, lastTransformedLength, profile, nalUnitLengthFieldLength
                ) ?: afterHdr10Plus
            }
            return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
        }

        val shouldConvertSample = config.shouldConvert(profile) && !(profile == 5 && !config.convertDv5Rpu)
        if (!shouldConvertSample) {
            if (config.observeProfile7 && profile == 7) probeElLayer(sample, sampleLength, nalUnitLengthFieldLength)
            if (rewritesRpus && profile != 7 && rewriteRpusInMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength)) {
                val sanitized = finishScratch()
                return stripHdr10PlusIfEnabled(sanitized, lastTransformedLength, nalUnitLengthFieldLength) ?: sanitized
            }
            return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
        }

        val mode = config.conversionMode(profile)
        val baseChanged = rewriteMp4HevcSampleInto(sample, sampleLength, nalUnitLengthFieldLength, mode)

        if (blockAdditionalData == null) {
            if (!baseChanged) {
                return stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
            }
            val dvResult = finishScratch()
            return stripHdr10PlusIfEnabled(dvResult, lastTransformedLength, nalUnitLengthFieldLength) ?: dvResult
        }

        // The hook failed to convert this RPU (or conversion is
        // abandoned): drop it rather than appending raw P7 bytes / the
        // unparsed blob under dvhe.08 signalling. Emit the (possibly
        // EL-stripped) base layer only.
        if (!pendingRpuPreConverted) {
            return if (baseChanged) {
                val dvResult = finishScratch()
                stripHdr10PlusIfEnabled(dvResult, lastTransformedLength, nalUnitLengthFieldLength) ?: dvResult
            } else {
                stripHdr10PlusIfEnabled(sample, sampleLength, nalUnitLengthFieldLength) ?: sample
            }
        }

        if (!baseChanged) {
            scratch.reset()
            scratch.write(sample, 0, sampleLength)
        }
        // The BlockAdditional bytes were already converted in
        // onDolbyVisionBlockAdditionalData (single conversion site); append
        // them verbatim.
        if (!appendLengthDelimitedNalToScratch(blockAdditionalData, nalUnitLengthFieldLength)) {
            return null
        }
        val dvResult = finishScratch()
        return stripHdr10PlusIfEnabled(dvResult, lastTransformedLength, nalUnitLengthFieldLength) ?: dvResult
    }

    private fun finishScratch(): ByteArray {
        lastTransformedLength = scratch.size()
        return scratch.backingArray()
    }

    private val av1StripOut = ExposedByteArrayOutputStream(256 * 1024)

    override fun transformAv1Sample(sample: ByteArray, sampleLength: Int): ByteArray? {
        if (!stripHdr10PlusSei) return null
        av1StripOut.reset()
        val written = Av1Hdr10PlusStripper.stripHdr10PlusObus(sample, sampleLength, av1StripOut)
        if (written < 0) return null
        lastTransformedLength = written
        return av1StripOut.backingArray()
    }

    override fun onDolbyVisionCodecString(
        codecs: String?,
        dolbyVisionConfigBytes: ByteArray?
    ): String? {
        if (stripRpuOnly) {
            return null
        }
        val profile = resolveProfile(codecs, dolbyVisionConfigBytes)
        if (!config.shouldConvert(profile)) return null
        config.stats.recordSourceProfile(profile)
        config.stats.recordConversionMode(config.conversionMode(profile))
        val normalized = normalizeDolbyVisionCodecString(codecs)
        return if (normalized != null && normalized != codecs) {
            config.stats.recordCodecStringRewrite()
            normalized
        } else {
            null
        }
    }

    /**
     * Applies HDR10+ SEI stripping to [data] if [stripHdr10PlusSei] is enabled.
     * Returns null when the feature is off or no HDR10+ was found; otherwise
     * returns a reused buffer holding the stripped bytes and updates [lastTransformedLength].
     */
    private fun stripHdr10PlusIfEnabled(
        data: ByteArray,
        len: Int,
        nalLengthFieldLength: Int
    ): ByteArray? {
        if (!stripHdr10PlusSei) return null
        if (!HevcHdr10PlusStripper.stripHdr10PlusLengthDelimited(data, len, nalLengthFieldLength, hdr10PlusScratch)) {
            return null
        }
        lastTransformedLength = hdr10PlusScratch.size()
        return hdr10PlusScratch.backingArray()
    }

    /**
     * Injects the source RPU's HDR10 static-metadata SEI (MDCV always,
     * CLLI when known) into [data] on the strip path, so a non-DV HDR10 sink
     * tone-maps against the master. Only for P7/P8.1, only when the base layer
     * does not already carry HDR10 static SEI, and only once the RPU metadata has
     * been read this stream. Returns null (caller keeps [data]) when nothing is
     * injected; otherwise returns the enlarged bytes and updates
     * [lastTransformedLength]. [len] is the valid length of [data], which may be
     * an oversized scratch buffer.
     */
    private fun injectHdr10SeiIfEnabled(
        data: ByteArray,
        len: Int,
        profile: Int?,
        nalLengthFieldLength: Int
    ): ByteArray? {
        if (!injectHdr10Sei) return null
        if (profile != 8) {
            logInjectOutcomeOnce("skipped: profile $profile not DV8 (P8.1)")
            return null
        }
        val nals = cachedHdr10SeiNals ?: run {
            val meta = config.stats.getLastRpuMetadata() ?: return null
            val built = Hdr10SeiInjector.buildSeiNals(meta)
            if (built.isEmpty()) return null   // don't cache empty; retry next sample
            cachedHdr10SeiNals = built
            built
        }
        if (Hdr10SeiInjector.hasHdr10StaticSei(data, len, annexB = false, nalLengthFieldLength = nalLengthFieldLength)) {
            logInjectOutcomeOnce("skipped: base already carries HDR10 SEI")
            return null
        }
        val injected = Hdr10SeiInjector.injectLengthDelimited(data, len, nalLengthFieldLength, nals)
        logInjectOutcomeOnce("injected MDCV+CLLI (+${injected.size - len} bytes, ${nals.size} NAL(s))")
        lastTransformedLength = injected.size
        return injected
    }

    private fun logInjectOutcomeOnce(msg: String) {
        if (!injectOutcomeLogged) {
            injectOutcomeLogged = true
            android.util.Log.i("DVInject", "MKV strip: $msg")
        }
    }

    // ── Conversion + NAL helpers ──

    private fun convertRpuNal(nal: ByteArray, primaryMode: Int): ByteArray? {
        return synchronized(DoviBridge.rpuOutBufferLock) {
            val outLen = DoviBridge.convertDv7RpuToDv81NonAllocating(
                nal, 0, nal.size, primaryMode, zeroLevel5 = zeroDoviLevel5
            )
            if (outLen > 0) {
                config.stats.recordRpusConverted(primaryMode)
                return convertedRpu(outLen)
            }
            if (config.allowMode2Fallback && primaryMode == 2) {
                val fallbackLen = DoviBridge.convertDv7RpuToDv81NonAllocating(
                    nal, 0, nal.size, 1, zeroLevel5 = zeroDoviLevel5
                )
                if (fallbackLen > 0) {
                    config.stats.recordRpusConverted(1)
                    return convertedRpu(fallbackLen)
                }
            }
            null
        }
    }

    /**
     * The converted 8.1 RPU in the first [outLen] bytes of [DoviBridge.rpuOutBuffer], with CM v4.0 when that is on.
     * Only the BlockAdditional RPU comes here, before its AU is read, so it takes no shot's look (DV8.6).
     */
    private fun convertedRpu(outLen: Int): ByteArray =
        cmV40Upgrade?.upgrade(DoviBridge.rpuOutBuffer, 0, outLen) ?: DoviBridge.rpuOutBuffer.copyOfRange(0, outLen)

    // The rewrites of an RPU the track already carries: zeroed L5 offsets, then the CM v4.0 extension.
    private val rewritesRpus = zeroDoviLevel5 || cmV40Upgrade != null
    private var rewrittenRpu = ByteArray(0)

    /**
     * Applies the rewrites that are on to the RPU NAL of [nalSize] bytes at [offset]: the new
     * length, with the NAL at the start of [rewrittenRpu], or 0 when the NAL stays as it is.
     */
    private fun rewriteRpu(sample: ByteArray, offset: Int, nalSize: Int): Int {
        var data: ByteArray? = null
        var length = nalSize
        if (zeroDoviLevel5) {
            val outLen = zeroLevel5Rpu(sample, offset, nalSize)
            if (outLen > 0) {
                data = rpuOutputBuffer()
                length = outLen
            }
        }
        val upgraded = if (data == null) {
            cmV40Upgrade?.upgrade(sample, offset, nalSize, auShot)
        } else {
            cmV40Upgrade?.upgrade(data, 0, length, auShot)
        }
        if (upgraded != null) {
            data = upgraded
            length = upgraded.size
        }
        rewrittenRpu = data ?: return 0
        return length
    }

    private fun zeroRpuLevel5Nal(nal: ByteArray): ByteArray? = synchronized(DoviBridge.rpuOutBufferLock) {
        val outLen = zeroLevel5Rpu(nal, 0, nal.size)
        if (outLen > 0) rpuOutputBuffer().copyOfRange(0, outLen) else null
    }

    /**
     * Rewrites only UNSPEC 62 RPU NALs that [rewriteRpu] changes (non-zero Dolby Vision Level 5
     * offsets, CM v2.9 without the CM v4.0 extension), leaving all other NALs (including
     * enhancement layer NALs on native DV7) untouched.
     * Avoids copying into [scratch] unless at least one RPU NAL is actually modified.
     */
    private fun rewriteRpusInMp4HevcSampleInto(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        if (nalUnitLengthFieldLength !in 1..4) return false
        var offset = 0
        var changed = false
        val out = scratch
        while (offset + nalUnitLengthFieldLength <= sampleLength) {
            val nalFieldStart = offset
            val nalSize = readLengthField(sample, offset, nalUnitLengthFieldLength)
            if (nalSize < 0) return false
            offset += nalUnitLengthFieldLength
            if (nalSize > sampleLength - offset) return false
            val nalType = if (nalSize >= 1) nalUnitTypeAt(sample, offset) else -1
            if (nalType == NAL_TYPE_UNSPEC62) {
                synchronized(DoviBridge.rpuOutBufferLock) {
                    val outLen = rewriteRpu(sample, offset, nalSize)
                    if (outLen > 0) {
                        if (!changed) {
                            out.reset()
                            if (nalFieldStart > 0) {
                                out.write(sample, 0, nalFieldStart)
                            }
                            changed = true
                        }
                        if (!writeLengthField(out, outLen, nalUnitLengthFieldLength)) return false
                        out.write(rewrittenRpu, 0, outLen)
                    } else if (changed) {
                        if (!writeLengthField(out, nalSize, nalUnitLengthFieldLength)) return false
                        out.write(sample, offset, nalSize)
                    }
                }
            } else if (changed) {
                if (!writeLengthField(out, nalSize, nalUnitLengthFieldLength)) return false
                out.write(sample, offset, nalSize)
            }
            offset += nalSize
        }
        if (offset != sampleLength || !changed) return false
        return out.size() > 0
    }

    private fun rewriteMp4HevcSampleInto(
        sample: ByteArray,
        sampleLength: Int,
        nalUnitLengthFieldLength: Int,
        mode: Int
    ): Boolean {
        if (nalUnitLengthFieldLength !in 1..4) return false
        var offset = 0
        var changed = false
        val out = scratch
        out.reset()
        while (offset + nalUnitLengthFieldLength <= sampleLength) {
            val nalSize = readLengthField(sample, offset, nalUnitLengthFieldLength)
            if (nalSize < 0) return false
            offset += nalUnitLengthFieldLength
            if (nalSize > sampleLength - offset) return false
            val nalType = if (nalSize >= 1) nalUnitTypeAt(sample, offset) else -1
            val layerId = nuhLayerIdAt(sample, offset, nalSize)
            when {
                // Enhancement-layer NAL that isn't the RPU: drop it.
                layerId > 0 && nalType != NAL_TYPE_UNSPEC62 -> changed = true
                // In-band EL strip: the P7 EL rides in unspec63 wrapper
                // NALs at layer 0 on single-track remuxes, so the layer-id
                // filter above never matches it. A DV8.1 stream must not carry
                // an enhancement layer -- forwarding these under dvhe.08
                // signalling makes the Amlogic DV core fall back to HDR10.
                nalType == NAL_TYPE_UNSPEC63 -> changed = true
                // RPU NAL: convert directly from sample buffer without JVM allocations
                nalType == NAL_TYPE_UNSPEC62 -> {
                    // One-shot FEL/MEL detection on the first in-band
                    // RPU, plus the soft preserve-mapping-on-FEL guard.
                    if (!elTypeProbed) {
                        elTypeProbed = true
                        probeElType(sample, offset, nalSize)
                    }
                    val converted = synchronized(DoviBridge.rpuOutBufferLock) {
                        val outLen = if (rpuConversionAbandoned) {
                            -1
                        } else {
                            DoviBridge.convertDv7RpuToDv81NonAllocating(
                                sample, offset, nalSize, mode, zeroLevel5 = zeroDoviLevel5
                            )
                        }
                        if (outLen > 0) {
                            val upgraded = cmV40Upgrade?.upgrade(DoviBridge.rpuOutBuffer, 0, outLen, auShot)
                            if (upgraded != null) {
                                if (!writeLengthField(out, upgraded.size, nalUnitLengthFieldLength)) return false
                                out.write(upgraded, 0, upgraded.size)
                            } else {
                                if (!writeLengthField(out, outLen, nalUnitLengthFieldLength)) return false
                                out.write(DoviBridge.rpuOutBuffer, 0, outLen)
                            }
                        }
                        outLen > 0
                    }
                    if (converted) {
                        changed = true
                        consecutiveRpuFailures = 0
                        config.stats.recordRpusConverted(mode)
                    } else {
                        // Conversion failed: DROP the RPU rather than forwarding
                        // the original P7 RPU under dvhe.08 signalling.
                        changed = true
                        registerRpuFailure()
                    }
                }
                // Base-layer NAL: forward straight from the sample buffer, no copy.
                else -> {
                    if (!writeLengthField(out, nalSize, nalUnitLengthFieldLength)) return false
                    out.write(sample, offset, nalSize)
                }
            }
            offset += nalSize
        }
        if (offset != sampleLength) return false
        if (!changed) return false
        return out.size() > 0
    }

    private fun appendLengthDelimitedNalToScratch(
        nalPayload: ByteArray,
        nalUnitLengthFieldLength: Int
    ): Boolean {
        if (nalUnitLengthFieldLength !in 1..4 || nalPayload.isEmpty()) return false
        val maxNalSize = when (nalUnitLengthFieldLength) {
            1 -> 0xFF
            2 -> 0xFFFF
            3 -> 0xFFFFFF
            else -> Int.MAX_VALUE
        }
        if (nalPayload.size > maxNalSize) return false
        if (!writeLengthField(scratch, nalPayload.size, nalUnitLengthFieldLength)) return false
        scratch.write(nalPayload)
        return true
    }

    private fun normalizeDolbyVisionCodecString(codecs: String?): String? {
        val raw = codecs?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split('.').toMutableList()
        if (parts.size < 2) return null
        val prefix = parts[0].lowercase()
        if (prefix != "dvhe" && prefix != "dvh1") return null
        val profileValue = parts[1].toIntOrNull() ?: return null
        if (profileValue != 5 && profileValue != 7) return null
        val width = parts[1].length.coerceAtLeast(2)
        parts[1] = "8".padStart(width, '0')
        return parts.joinToString(".")
    }

    private fun downgradeDolbyVisionCodecStringToHevc(codecs: String?): String? {
        val raw = codecs?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split('.').toMutableList()
        if (parts.size < 2) return null
        return when (parts[0].lowercase()) {
            "dvhe" -> { parts[0] = "hvc1"; parts.joinToString(".") }
            "dvh1" -> { parts[0] = "hev1"; parts.joinToString(".") }
            else -> null
        }
    }

    private fun resolveProfile(codecs: String?, configBytes: ByteArray?): Int? {
        if (configBytes != null && configBytes.isNotEmpty()) {
            val parsedProfile = runCatching {
                DolbyVisionConfig.parse(ParsableByteArray(configBytes))?.profile
            }.getOrNull()
            if (parsedProfile != null) return parsedProfile
        }
        return resolveProfileFromCodecString(codecs)
    }

    private fun resolveProfileFromCodecString(codecs: String?): Int? {
        val raw = codecs?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split('.')
        if (parts.size < 2) return null
        val prefix = parts[0].lowercase()
        if (prefix != "dvhe" && prefix != "dvh1") return null
        return parts[1].toIntOrNull()
    }

    private fun nalUnitTypeAt(sample: ByteArray, offset: Int): Int =
        (sample[offset].toInt() ushr 1) and 0x3F

    private fun nuhLayerIdAt(sample: ByteArray, offset: Int, nalSize: Int): Int {
        if (nalSize < 2) return 0
        val b0 = sample[offset].toInt() and 0x01
        val b1 = sample[offset + 1].toInt() and 0xF8
        return (b0 shl 5) or (b1 ushr 3)
    }

    private fun getNuhLayerId(nalPayload: ByteArray): Int {
        if (nalPayload.size < 2) return 0
        val b0 = nalPayload[0].toInt() and 0x01
        val b1 = nalPayload[1].toInt() and 0xF8
        return (b0 shl 5) or (b1 ushr 3)
    }

    private fun normalizeNuhLayerIdToZero(nalPayload: ByteArray): ByteArray {
        if (nalPayload.size < 2 || getNuhLayerId(nalPayload) == 0) return nalPayload
        val out = nalPayload.copyOf()
        out[0] = (out[0].toInt() and 0xFE).toByte()
        out[1] = (out[1].toInt() and 0x07).toByte()
        return out
    }

    private fun readLengthField(data: ByteArray, offset: Int, lengthBytes: Int): Int {
        var value = 0
        for (i in 0 until lengthBytes) {
            value = (value shl 8) or (data[offset + i].toInt() and 0xFF)
        }
        return value
    }

    private fun writeLengthField(out: ByteArrayOutputStream, value: Int, lengthBytes: Int): Boolean {
        if (value < 0) return false
        val maxNalSize = when (lengthBytes) {
            1 -> 0xFF
            2 -> 0xFFFF
            3 -> 0xFFFFFF
            4 -> Int.MAX_VALUE
            else -> return false
        }
        if (value > maxNalSize) return false
        for (shift in (lengthBytes - 1) downTo 0) {
            out.write((value ushr (shift * 8)) and 0xFF)
        }
        return true
    }

    private companion object {
        const val NAL_TYPE_UNSPEC62 = 62
        // unspec63 is the Dolby single-track carriage wrapper for the
        // P7 enhancement layer (EL rides at nuh_layer_id 0 inside type-63
        // NALs on FraMeSToR-class UHD remuxes).
        const val NAL_TYPE_UNSPEC63 = 63
        const val DV5_DETECTION_SAMPLE_LIMIT = 15
        // Bound the diagnostics RPU probe (see probeRpuMetadata).
        const val METADATA_PROBE_ATTEMPT_LIMIT = 30
        const val TAG = "DolbyVisionMkvXform"

        /** `adb shell setprop debug.nuvio.dv_refresh_every_start 1`: see [ConvertedTrackInjector]. */
        const val REFRESH_EVERY_START_SWITCH = "debug.nuvio.dv_refresh_every_start"

        // Consecutive conversion failures before per-frame
        // attempts stop for the stream (~2.5s of 24fps video). Real failure
        // modes here (wrong parser lock, non-RPU BlockAdditional layout) are
        // all-or-nothing, so a run this long means every frame will fail.
        const val RPU_FAILURE_ABANDON_THRESHOLD = 60
    }
}

internal const val OMX_DV_ST_DECODER = "OMX.dolby.vision.dvhe.st.decoder"
