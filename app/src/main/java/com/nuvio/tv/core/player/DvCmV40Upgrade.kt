package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.UpgradedRpu
import com.nuvio.tv.core.player.DoviRpuGuard.Verdict

/**
 * Dolby Vision CM v2.9 → CM v4.0 for the RPUs a track already carries: each RPU without CM v4.0
 * metadata gets L254, L3, L9, L11 and optionally an L8, through `libnuvio_rpu.so`
 * (`native/rpu_builder/src/cm_upgrade.rs`). An RPU that already carries CM v4.0 stays as it is, and
 * so does one the library cannot read.
 *
 * The library never sees an RPU [DoviRpuGuard] refuses, as libdovi does not (`dovi_rpu_guard.h`): the
 * `dolby_vision` crate reads the whole RPU before it compares the checksum, and sizes two allocations
 * from counts in it. The library and the check take an RPU NAL with the header `7C 01`; one whose
 * header carries a layer or temporal id is read through a copy with that header and keeps its own.
 *
 * What the stream can and cannot give:
 *  - L9 (source primaries): the track's mastering display when [Options.sourcePrimaries] is on and
 *    it names P3-D65, BT.709 or BT.2020; else P3-D65. It is read at track init from the container
 *    and the hvcC ([onTrack]), and only when neither states it from the first access unit delivered
 *    ([onAccessUnit]): that one differs between a playback from the start and a resumed one.
 *  - L8 (trims): a display in CM v4.0 mode ignores L2, so [Options.saturationTrims] and
 *    [Options.luminanceTrims] copy the 100-nit L2 into an L8. On the one title compared with its
 *    own CM v4.0 release (2026-12-06) the saturation pair was equal in L2 and L8 and the luminance
 *    trims were not, which is why only the first is on by default.
 *  - L3 (the colorist's L1 offsets) and L11 beyond "cinema" are not in a CM v2.9 stream. L11 stays at
 *    `dovi_tool`'s safe default, and so does L3, a neutral block, unless the RPU takes a look.
 *  - A look (DV8.6): an RPU whose AU has a shot in the title's playback manifest ([DvCmV40Look.Shot])
 *    takes that shot's look ([DoviRpuBuilder.upgradeCmV40Look]). L1 stays as read, L3 adds the look's
 *    mid-tone lift to its average, the look's trims go on top of the L8 above, and a stream L2 whose
 *    target the look also trims takes the look's saturation. When the look fails where the plain
 *    upgrade does not, the RPU gets the plain upgrade and the manifest is dropped.
 *
 * The first RPU of each outcome is logged, and [onRelease] logs how many RPUs had which outcome:
 * a title whose RPUs are only partly upgraded changes its mapping from frame to frame. With a
 * manifest ([onLookOpened]) it also counts the RPUs with its look, those whose L1 average plus the
 * look's lift passes their L1 maximum, and the shot starts whose RPU has no `scene_refresh_flag`,
 * apart from those whose flag cannot be read.
 *
 * One instance per extractor, called on its loading thread. L9 is kept per track ([selectTrack]):
 * a file can hold video tracks with different mastering displays.
 */
internal class DvCmV40Upgrade(
    private val options: Options = Options(),
    private val native: Native = Native(DoviRpuBuilder::upgradeCmV40),
    private val log: (String) -> Unit = { android.util.Log.i(TAG, it) },
    private val check: Check = Check { nal, offset, length ->
        DoviRpuGuard.check(nal, offset, length, escaped = true).verdict
    },
    // DV8.6: the stream's scene_refresh_flag, read only at a manifest shot's first picture.
    private val sceneRefresh: RpuSceneRefreshReader = DoviBridgeSceneRefreshReader,
    // The player's CM badge: told once per extractor that an RPU became CM v4.0, and once that one took the look.
    private val onUpgraded: (look: Boolean) -> Unit = {},
) {
    data class Options(
        val sourcePrimaries: Boolean = true,
        val saturationTrims: Boolean = true,
        val luminanceTrims: Boolean = false,
    ) {
        /** `l8FromL2` of [DoviRpuBuilder.upgradeCmV40]. */
        val l8FromL2: Int
            get() = (if (saturationTrims) DoviRpuBuilder.L8_FROM_L2_SATURATION else 0) or
                (if (luminanceTrims) DoviRpuBuilder.L8_FROM_L2_LUMINANCE else 0)
    }

    /** [DoviRpuBuilder.upgradeCmV40], replaceable in JVM tests, which have no library. */
    fun interface Native {
        fun upgrade(
            nal: ByteArray,
            offset: Int,
            length: Int,
            sourcePrimaries: Int,
            l8FromL2: Int
        ): Outcome<ByteArray?>
    }

    /** [DoviRpuGuard.check] for an RPU NAL, replaceable in JVM tests whose RPUs are a few marker bytes. */
    fun interface Check {
        fun verdict(nal: ByteArray, offset: Int, length: Int): Verdict
    }

    // A track's L9: its index once decided, which then holds for the whole stream, so L9 never
    // changes mid-title, and where it came from.
    private class L9(var index: Int? = null, var source: String = FROM_DEFAULT)

    private val l9ByTrack = HashMap<Int, L9>()
    private var l9 = l9Of(DEFAULT_TRACK)

    private fun l9Of(trackId: Int): L9 = l9ByTrack.getOrPut(trackId) { L9() }

    /** The track whose access units and RPUs the next calls carry. */
    fun selectTrack(trackId: Int) {
        l9 = l9Of(trackId)
    }
    private var upgradeLogged = false
    private var lookLogged = false
    private var keepLogged = false
    private var failureLogged = false
    private var refusalLogged = false
    private var upgradeReported = false
    private var lookReported = false
    private var upgradedCount = 0L
    private var keptCount = 0L
    private var refusedCount = 0L
    private var failedCount = 0L
    // DV8.6: whether a track of this extractor has a manifest, and what its look did.
    private var lookOpened = false
    private var lookCount = 0L
    private var overshootCount = 0L
    private var startWithoutRefreshCount = 0L
    private var startUnreadCount = 0L
    private var plainHeader = ByteArray(0)

    /** A track has a manifest whose shots its RPUs may take ([DvCmV40Look.onTrack]): [onRelease] counts the look. */
    fun onLookOpened() {
        lookOpened = true
    }

    /**
     * Decides L9 of [trackId] at track init from the mastering display it states before any sample: the
     * container's (Matroska MasteringMetadata, R G B as x y pairs), then the hvcC's SEI, the order
     * the conversion of HDR10+ tracks reads them in. Both are the same wherever playback starts.
     * Without either, [onAccessUnit] decides.
     */
    fun onTrack(containerPrimaries: FloatArray?, hvcCPrimaries: FloatArray?, trackId: Int = DEFAULT_TRACK) {
        val track = l9Of(trackId)
        if (track.index != null || !options.sourcePrimaries) return
        val fromContainer = Hdr10PlusDvRpuSource.gamutOf(containerPrimaries)
        val index = fromContainer ?: Hdr10PlusDvRpuSource.gamutOf(hvcCPrimaries) ?: return
        track.index = index
        track.source = if (fromContainer != null) FROM_CONTAINER else FROM_STREAM
    }

    /**
     * Decides L9 from the first access unit the extractor delivers for the track, a keyframe with
     * its SEI at a start and after a seek, unless [onTrack] has. Later access units do not change it.
     */
    fun onAccessUnit(sample: ByteArray, sampleLength: Int, nalUnitLengthFieldLength: Int) {
        if (l9.index != null) return
        val fromSei = if (options.sourcePrimaries) {
            val sei = HevcInitNals.readAuPrefix(sample, sampleLength, sampleLength, nalUnitLengthFieldLength).seiStatic
            Hdr10PlusDvRpuSource.gamutOf(sei?.masteringPrimaries)
        } else {
            null
        }
        l9.index = fromSei ?: DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT
        l9.source = if (fromSei != null) FROM_STREAM else FROM_DEFAULT
    }

    /**
     * The RPU NAL in [nal] with CM v4.0 metadata, or null when it stays as it is. An RPU that
     * arrives before L9 is decided (a Matroska BlockAdditional converted from Profile 7, on a track
     * whose container and hvcC state no mastering display) fixes it at the safe default. With the
     * AU's [shot] (DV8.6) the RPU also takes that shot's look.
     */
    fun upgrade(nal: ByteArray, offset: Int, length: Int, shot: DvCmV40Look.Shot? = null): ByteArray? {
        val index = l9.index ?: DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT.also { l9.index = it }
        if (length < 2 || offset < 0 || offset > nal.size - length || !isRpuNal(nal[offset])) {
            return refused(Verdict.BAD_START)
        }
        // Before the copy below; the guard refuses the same size.
        if (length > DoviRpuGuard.MAX_RPU_BYTES) return refused(Verdict.TOO_LARGE)
        val header0 = nal[offset]
        val header1 = nal[offset + 1]
        val plain = header0 == RPU_HEADER_0 && header1 == RPU_HEADER_1
        val data = if (plain) nal else withPlainHeader(nal, offset, length)
        val start = if (plain) offset else 0
        val verdict = check.verdict(data, start, length)
        if (verdict != Verdict.OK) return refused(verdict)
        var fromLook = false
        val outcome = if (shot == null) {
            plainUpgrade(data, start, length, index)
        } else {
            when (val looked = shot.upgrade(data, start, length, index, options.l8FromL2)) {
                is Outcome.Ok -> looked.also { fromLook = shot.withLook }
                // An RPU the plain upgrade takes as well: the manifest's fault, so it is dropped.
                is Outcome.Failed -> plainUpgrade(data, start, length, index).also {
                    if (it is Outcome.Ok) shot.lookFailed(looked.code)
                }
            }
        }
        return when (outcome) {
            is Outcome.Ok -> {
                val result = outcome.value
                val upgraded = result?.nal
                if (upgraded != null && !plain && upgraded.size >= 2) {
                    upgraded[0] = header0
                    upgraded[1] = header1
                }
                if (upgraded != null) upgradedCount++ else keptCount++
                if (upgraded != null && !(if (fromLook) lookReported else upgradeReported)) {
                    if (fromLook) lookReported = true else upgradeReported = true
                    onUpgraded(fromLook)
                }
                if (result != null && fromLook) {
                    lookCount++
                    if (result.overshoot) overshootCount++
                    // Read only at a shot's first picture.
                    if (shot?.start == true) {
                        when (sceneRefresh.sceneRefresh(data, start, length)) {
                            false -> startWithoutRefreshCount++
                            null -> startUnreadCount++
                            true -> Unit
                        }
                    }
                    if (!lookLogged) {
                        lookLogged = true
                        log("DV_CM40: CM v2.9 RPUs of the manifest's shots get CM v4.0 metadata with the look (${describe(index, look = true)})")
                    }
                } else if (upgraded != null && !upgradeLogged) {
                    upgradeLogged = true
                    log("DV_CM40: CM v2.9 RPUs get CM v4.0 metadata (${describe(index, look = false)})")
                } else if (upgraded == null && !keepLogged) {
                    keepLogged = true
                    log("DV_CM40: an RPU stays as it is (it carries CM v4.0 already, or no display management data)")
                }
                upgraded
            }
            is Outcome.Failed -> {
                failedCount++
                if (!failureLogged) {
                    failureLogged = true
                    log("DV_CM40: an RPU stays as it is, the library answered ${outcome.code}")
                }
                null
            }
        }
    }

    /** [native]'s upgrade, as the look's call answers it: the plain upgrade never overshoots. */
    private fun plainUpgrade(data: ByteArray, start: Int, length: Int, index: Int): Outcome<UpgradedRpu?> =
        when (val outcome = native.upgrade(data, start, length, index, options.l8FromL2)) {
            is Outcome.Ok -> Outcome.Ok(outcome.value?.let { UpgradedRpu(it, overshoot = false) })
            is Outcome.Failed -> outcome
        }

    private fun refused(verdict: Verdict): ByteArray? {
        refusedCount++
        if (!refusalLogged) {
            refusalLogged = true
            log("DV_CM40: an RPU stays as it is, the RPU check answered $verdict")
        }
        return null
    }

    /**
     * Logs what became of the RPUs since the last call, when there were any. The extractor is
     * released when the player closes the title.
     */
    fun onRelease() {
        if (upgradedCount + keptCount + refusedCount + failedCount == 0L) return
        val unread = if (startUnreadCount == 0L) "" else ", $startUnreadCount shot starts whose scene refresh could not be read"
        val look = if (!lookOpened) "" else {
            "; $lookCount with the manifest's look, $overshootCount of them with an L1 average plus lift " +
                "above the L1 maximum, $startWithoutRefreshCount shot starts without a stream scene refresh$unread"
        }
        log(
            "DV_CM40: closed: $upgradedCount RPUs upgraded, " +
                "$keptCount kept (CM v4.0 already, or no display management data), " +
                "$refusedCount refused by the RPU check, $failedCount failed in the library$look"
        )
        upgradedCount = 0
        keptCount = 0
        refusedCount = 0
        failedCount = 0
        lookOpened = false
        lookCount = 0
        overshootCount = 0
        startWithoutRefreshCount = 0
        startUnreadCount = 0
    }

    /** The NAL at [offset] in a buffer of this instance, with the header `7C 01`. */
    private fun withPlainHeader(nal: ByteArray, offset: Int, length: Int): ByteArray {
        if (plainHeader.size < length) plainHeader = ByteArray(length)
        System.arraycopy(nal, offset, plainHeader, 0, length)
        plainHeader[0] = RPU_HEADER_0
        plainHeader[1] = RPU_HEADER_1
        return plainHeader
    }

    private fun describe(index: Int, look: Boolean): String {
        val name = when (index) {
            DoviRpuBuilder.PRIMARIES_P3_D65 -> "P3-D65"
            DoviRpuBuilder.PRIMARIES_BT709 -> "BT.709"
            DoviRpuBuilder.PRIMARIES_BT2020 -> "BT.2020"
            else -> "P3-D65"
        }
        val l8 = when {
            options.saturationTrims && options.luminanceTrims -> "saturation and luminance trims of the 100-nit L2"
            options.saturationTrims -> "saturation trims of the 100-nit L2"
            options.luminanceTrims -> "luminance trims of the 100-nit L2"
            look -> "a neutral L8"
            else -> "none"
        }
        if (look) {
            return "L1 as read, L9 $name from ${l9.source}, L8 $l8 plus the look's trims, " +
                "L3 the look's mid-tone lift, L11 cinema"
        }
        return "L9 $name from ${l9.source}, L8 $l8, L3 neutral, L11 cinema"
    }

    private companion object {
        const val TAG = "DvCmV40Upgrade"

        // The track of a caller that names none.
        const val DEFAULT_TRACK = -1

        // Where L9 came from, as the log line names it.
        const val FROM_CONTAINER = "the container's mastering display"
        const val FROM_STREAM = "the stream's mastering display"
        const val FROM_DEFAULT = "the safe default"

        // An HEVC NAL of type 62 in layer 0, temporal id 0: the header libdovi and the crate write.
        const val RPU_HEADER_0: Byte = 0x7C
        const val RPU_HEADER_1: Byte = 0x01
        const val NAL_TYPE_UNSPEC62 = 62

        fun isRpuNal(header0: Byte): Boolean = ((header0.toInt() and 0xFF) ushr 1) and 0x3F == NAL_TYPE_UNSPEC62
    }
}
