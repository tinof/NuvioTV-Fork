package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Handle
import com.nuvio.tv.core.player.DoviRpuBuilder.HlgComposer
import com.nuvio.tv.core.player.DoviRpuBuilder.L1
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.QualityClass
import com.nuvio.tv.core.player.DoviRpuBuilder.RejectReason
import com.nuvio.tv.core.player.DoviRpuBuilder.ShotRpu
import com.nuvio.tv.core.util.DebugSwitches
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shot-list provider of ROADMAP DV4.1 on a stand-in for libnuvio_rpu.so: which manifest a track
 * takes at init, and what each AU gets from the matcher's verdicts. The matcher's own checks (pts,
 * size, CRC, order) are hdr-analyze's (P15.2, P15.3); here they arrive as verdicts.
 */
class ShotListDvRpuSourceTest {

    private val p84 = DvSignallingDecision.Target.PROFILE_8_4
    private val p81 = DvSignallingDecision.Target.PROFILE_8_1
    private val staticRpu = ShotRpu(byteArrayOf(0x7C, 0x01, 0x51), byteArrayOf(0x7C, 0x01, 0x50))
    private val identity = DvTrackIdentity(byteArrayOf(1, 2, 3), 3840, 2160, 1_000_000)
    private val facts = DvTrackFacts(identity = identity)
    private val fileIdentity = ManifestSourceIdentity(5, ByteArray(32) { 1 }, ByteArray(32) { 2 })
    private val manifest = FetchedManifest(fileIdentity, "{}".toByteArray())

    /** The static fallback: one RPU, and it records resets and the release. */
    private inner class Fallback : TrackRpus {
        var resets = 0
        var released = 0
        override val first = staticRpu
        override fun next(sample: ByteArray, length: Int, nalUnitLengthFieldLength: Int, au: AuInput) = AuRpu(staticRpu, false)
        override fun onReset() { resets++ }
        override fun release() { released++ }
    }

    private val fallbackRpus = Fallback()
    private val fallback = DvRpuSource { target, _ ->
        if (target == p84) DvRpuSource.Prepared.Ready(fallbackRpus, "static 8.4") else DvRpuSource.Prepared.Unavailable("no static 8.1")
    }

    private fun pending(fetched: FetchedManifest? = manifest, savedHdr10: Boolean = false) =
        ShotListManifests.Pending(CompletableFuture.completedFuture(fetched), waitMs = 0, savedHdr10 = savedHdr10)

    private fun source(
        native: FakePlaybackManifestNative,
        fetched: FetchedManifest? = manifest,
        composer: HlgComposer = HlgComposer.BT2100,
        applyLook: Boolean = true,
    ) = ShotListDvRpuSource(fallback, composer, pending(fetched), native, applyLook = applyLook)

    // The shot index differs from every L1 value, so a swap of the two shows.
    private fun inject(min: Int, refresh: Boolean = false, shot: Int = min / 10) =
        Outcome.Ok(AuVerdict.Inject(L1(min, min + 1, min + 2), refresh, shot, QualityClass.FULL))

    private fun au(ticks: Long, laceCount: Int = 1, index: Long = 0) = AuInput(ticks * 1000, ticks, laceCount, index)

    private fun shotList(native: FakePlaybackManifestNative, applyLook: Boolean = true): ShotListTrackRpus {
        val prepared = source(native, applyLook = applyLook).prepare(p84, facts) as DvRpuSource.Prepared.Ready
        return prepared.rpus as ShotListTrackRpus
    }

    private fun next(rpus: TrackRpus, au: AuInput, sample: ByteArray = byteArrayOf(9, 9, 9)) = rpus.next(sample, sample.size, 4, au)

    @Test
    fun `a manifest that passes every check gives the track the shot list over its static fallback`() {
        val native = FakePlaybackManifestNative()
        val prepared = source(native).prepare(p84, facts) as DvRpuSource.Prepared.Ready
        assertTrue(prepared.rpus is ShotListTrackRpus)
        assertEquals("shot list ${fileIdentity.lookupKeyHex.take(12)}, fallback static 8.4", prepared.label)
        assertSame(staticRpu, prepared.rpus.first)
        assertEquals(2, prepared.rpus.minNalLengthFieldLength)
        assertEquals(
            listOf("parse", "createMatcher 1", "checkSource 1 5", "checkTrack 1 3840x2160 1/1000", "checkComposer 1 BT2100", "createBuilder 1", "lookName 1"),
            native.calls,
        )
    }

    @Test
    fun `a different encode of the same title fails the source or track check and keeps the static fallback`() {
        val native = FakePlaybackManifestNative().apply { checkResult = Code.MANIFEST }
        val prepared = source(native).prepare(p84, facts) as DvRpuSource.Prepared.Ready
        assertSame(fallbackRpus, prepared.rpus)
        assertEquals("static 8.4", prepared.label)
        assertTrue("every handle released", native.live.isEmpty())
    }

    @Test
    fun `a manifest for another composer keeps the static fallback`() {
        val native = FakePlaybackManifestNative().apply { composerResult = Code.MANIFEST }
        val prepared = source(native, composer = HlgComposer.CANARY).prepare(p84, facts) as DvRpuSource.Prepared.Ready
        assertSame(fallbackRpus, prepared.rpus)
        assertEquals(listOf(HlgComposer.CANARY), native.composers)
        assertTrue(native.live.isEmpty())
    }

    @Test
    fun `no manifest, a parser refusal, a refused builder or an unknown track identity keep the static fallback`() {
        val cases = listOf(
            FakePlaybackManifestNative() to null,
            FakePlaybackManifestNative().apply { parseResult = Code.MANIFEST } to manifest,
            FakePlaybackManifestNative().apply { createBuilderResult = Code.MANIFEST } to manifest,
        )
        for ((native, fetched) in cases) {
            val prepared = source(native, fetched).prepare(p84, facts) as DvRpuSource.Prepared.Ready
            assertSame(fallbackRpus, prepared.rpus)
            assertTrue(native.live.isEmpty())
        }
        val native = FakePlaybackManifestNative()
        val prepared = source(native).prepare(p84, DvTrackFacts()) as DvRpuSource.Prepared.Ready
        assertSame(fallbackRpus, prepared.rpus)
        assertTrue("no manifest call without an identity", native.calls.isEmpty())
    }

    @Test
    fun `an 8_1 target is the fallback's answer and the manifest is not opened`() {
        val native = FakePlaybackManifestNative()
        val prepared = source(native).prepare(p81, facts)
        assertTrue(prepared is DvRpuSource.Prepared.Unavailable)
        assertTrue(native.calls.isEmpty())
    }

    @Test
    fun `the time base is TimestampScale over a second in lowest terms`() {
        assertEquals(1 to 1000, ShotListDvRpuSource.timeBase(1_000_000))
        assertEquals(11_111 to 1_000_000_000, ShotListDvRpuSource.timeBase(11_111))
        assertEquals(1 to 1, ShotListDvRpuSource.timeBase(1_000_000_000))
        assertEquals(null, ShotListDvRpuSource.timeBase(0))
        assertEquals(null, ShotListDvRpuSource.timeBase(1_000_000_000L * Int.MAX_VALUE + 1_000_000_000L))
    }

    @Test
    fun `each AU goes to the matcher with its raw ticks, its stored bytes and whether its block is laced`() {
        val native = FakePlaybackManifestNative()
        val rpus = shotList(native)
        native.calls.clear()
        next(rpus, au(1001, laceCount = 3), byteArrayOf(1, 2, 3, 4))
        assertEquals(listOf("next 2 1001 0+4 true"), native.calls)
    }

    @Test
    fun `injected AUs get their shot's RPU and the matcher's scene refresh, each shot rendered once`() {
        val native = FakePlaybackManifestNative()
        val rpus = shotList(native)
        native.verdicts += listOf(inject(10, refresh = true), inject(10), inject(20, refresh = true))
        val a = next(rpus, au(0))
        val b = next(rpus, au(40))
        val c = next(rpus, au(80))
        assertArrayEquals(rpuOf(L1(10, 11, 12)).bytes(true), a.shot.bytes(true))
        assertTrue(a.sceneRefresh)
        assertFalse(b.sceneRefresh)
        assertSame(a.shot, b.shot)
        assertArrayEquals(rpuOf(L1(20, 21, 22)).bytes(false), c.shot.bytes(false))
        assertTrue(c.sceneRefresh)
        assertEquals(listOf("renderManifest 3 1 10/11/12", "renderManifest 3 2 20/21/22"), native.calls.filter { it.startsWith("render") })
        assertFalse(a.providerSwitch || b.providerSwitch || c.providerSwitch)
    }

    @Test
    fun `a manifest's look reaches each shot's RPU through the verdict's shot index`() {
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = shotList(native)
        native.verdicts += listOf(inject(10, refresh = true), inject(10), inject(20, refresh = true, shot = 7))
        val a = next(rpus, au(0))
        val b = next(rpus, au(40))
        val c = next(rpus, au(80))
        assertArrayEquals(lookRpuOf(1, L1(10, 11, 12)).bytes(true), a.shot.bytes(true))
        assertSame(a.shot, b.shot)
        assertArrayEquals(lookRpuOf(7, L1(20, 21, 22)).bytes(true), c.shot.bytes(true))
        assertEquals(listOf("renderManifest 3 1 10/11/12", "renderManifest 3 7 20/21/22"), native.calls.filter { it.startsWith("render") })
    }

    @Test
    fun `with the look switch off a manifest with a look gives L1 only through the old call`() {
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = shotList(native, applyLook = false)
        native.verdicts += listOf(inject(10, refresh = true), inject(20, refresh = true))
        assertArrayEquals(rpuOf(L1(10, 11, 12)).bytes(true), next(rpus, au(0)).shot.bytes(true))
        assertArrayEquals(rpuOf(L1(20, 21, 22)).bytes(true), next(rpus, au(40)).shot.bytes(true))
        assertEquals(listOf("render 3 10/11/12", "render 3 20/21/22"), native.calls.filter { it.startsWith("render") })
    }

    @Test
    fun `the look switch is read when the source is made, and off turns the look off`() {
        mockkObject(DebugSwitches)
        try {
            every { DebugSwitches.property(any()) } returns null
            every { DebugSwitches.property(DvManifestLook.SWITCH) } returns "off"
            val off = FakePlaybackManifestNative().apply { look = "auto" }
            val offRpus = (ShotListDvRpuSource(fallback, HlgComposer.BT2100, pending(), off).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
            every { DebugSwitches.property(DvManifestLook.SWITCH) } returns null
            val on = FakePlaybackManifestNative().apply { look = "auto" }
            val onRpus = (ShotListDvRpuSource(fallback, HlgComposer.BT2100, pending(), on).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
            for ((native, rpus) in listOf(off to offRpus, on to onRpus)) {
                native.verdicts += inject(10, refresh = true)
                next(rpus, au(0))
            }
            assertEquals(listOf("render 3 10/11/12"), off.calls.filter { it.startsWith("render") })
            assertEquals(listOf("renderManifest 3 1 10/11/12"), on.calls.filter { it.startsWith("render") })
        } finally {
            unmockkObject(DebugSwitches)
        }
        assertEquals("debug.nuvio.dv_manifest_look", DvManifestLook.SWITCH)
    }

    @Test
    fun `AUs before the first IRAP keep the fallback, and the first injected AU after them is a provider switch`() {
        val native = FakePlaybackManifestNative()
        val rpus = shotList(native)
        native.verdicts += listOf(Outcome.Ok(AuVerdict.Fallback), inject(10), inject(10))
        val before = next(rpus, au(0))
        val irap = next(rpus, au(40))
        val after = next(rpus, au(80))
        assertSame(staticRpu, before.shot)
        assertFalse(before.providerSwitch)
        assertTrue(irap.providerSwitch)
        assertFalse(after.providerSwitch)
    }

    @Test
    fun `a live manifest's pending AU gets the fallback, and the matcher skips to a later keyframe`() {
        val native = FakePlaybackManifestNative()
        val session = (PlaybackManifestSession.openLive("{}".toByteArray(), native) as Outcome.Ok).value
        var drops = 0
        val rpus = ShotListTrackRpus(session, fallbackRpus, "live", onDrop = { drops++ }, log = {})
        native.verdicts += listOf(inject(10), Outcome.Ok(AuVerdict.Pending), Outcome.Ok(AuVerdict.Fallback), inject(20), Outcome.Ok(AuVerdict.Pending))
        next(rpus, au(0))
        val waiting = next(rpus, au(40))
        assertSame(staticRpu, waiting.shot)
        assertTrue(waiting.providerSwitch)
        assertSame(staticRpu, next(rpus, au(80)).shot)
        val joined = next(rpus, au(120))
        assertArrayEquals(rpuOf(L1(20, 21, 22)).bytes(false), joined.shot.bytes(false))
        assertTrue(joined.providerSwitch)
        assertEquals(
            listOf("next 1 0", "next 1 40", "skip 1", "next 1 80", "next 1 120"),
            native.calls.filter { it.startsWith("next") || it.startsWith("skip") }.map { it.substringBefore(" 0+") },
        )
        assertEquals(0, drops)

        // A skip that fails leaves the matcher at an AU that never comes again: the manifest is dropped.
        native.skipResult = Code.PANIC
        assertSame(staticRpu, next(rpus, au(160)).shot)
        assertEquals(1, drops)
        val asked = native.calls.size
        assertSame(staticRpu, next(rpus, au(200)).shot)
        assertEquals(asked, native.calls.size)
        rpus.release()
        assertTrue(native.live.isEmpty())
    }

    @Test
    fun `a different encode rejected by the matcher mid-stream gets the fallback from that AU on, seeks included`() {
        val native = FakePlaybackManifestNative()
        val rpus = shotList(native)
        native.verdicts += listOf(inject(10, refresh = true), inject(10), Outcome.Ok(AuVerdict.Rejected(RejectReason.SIZE, 2)), inject(10))
        next(rpus, au(0))
        next(rpus, au(40))
        val rejected = next(rpus, au(80))
        val later = next(rpus, au(120))
        assertSame(staticRpu, rejected.shot)
        assertTrue("the first fallback AU is a provider switch", rejected.providerSwitch)
        assertSame(staticRpu, later.shot)
        assertFalse(later.providerSwitch)
        val nexts = native.calls.count { it.startsWith("next") }
        assertEquals("the matcher is not asked again", 3, nexts)
        rpus.onReset()
        assertSame(staticRpu, next(rpus, au(0)).shot)
        assertFalse(native.calls.any { it.startsWith("reset") })
        assertEquals(3, native.calls.count { it.startsWith("next") })
    }

    @Test
    fun `a manifest the matcher rejected stays dropped when the track is prepared again, also by a new extractor`() {
        val native = FakePlaybackManifestNative()
        val fetch = pending()
        val source = ShotListDvRpuSource(fallback, HlgComposer.BT2100, fetch, native)
        val first = (source.prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += Outcome.Ok(AuVerdict.Rejected(RejectReason.CRC, 4))
        next(first, au(0))
        first.release()
        // Tracks read a second time (Tracks behind the Clusters) prepare the same track again.
        assertSame(fallbackRpus, (source.prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus)
        val another = ShotListDvRpuSource(fallback, HlgComposer.BT2100, fetch, native)
        assertSame(fallbackRpus, (another.prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus)
        assertTrue(native.live.isEmpty())
    }

    @Test
    fun `a matcher failure or a shot that cannot be rendered drops the manifest like a rejection`() {
        val failing = FakePlaybackManifestNative()
        val a = shotList(failing)
        failing.verdicts += listOf(inject(10), Outcome.Failed(Code.UNKNOWN), inject(10))
        next(a, au(0))
        assertTrue(next(a, au(40)).providerSwitch)
        assertSame(staticRpu, next(a, au(80)).shot)

        val unrenderable = FakePlaybackManifestNative()
        val b = shotList(unrenderable)
        unrenderable.renderResult = Code.UNKNOWN
        unrenderable.verdicts += listOf(inject(10), inject(10))
        assertSame(staticRpu, next(b, au(0)).shot)
        assertSame(staticRpu, next(b, au(40)).shot)
        assertEquals(1, unrenderable.calls.count { it.startsWith("next") })
    }

    @Test
    fun `a refused argument keeps the fallback for that AU only`() {
        val native = FakePlaybackManifestNative()
        val rpus = shotList(native)
        native.verdicts += listOf(Outcome.Failed(Code.BAD_ARGUMENT), inject(10))
        assertSame(staticRpu, next(rpus, au(0)).shot)
        assertArrayEquals(rpuOf(L1(10, 11, 12)).bytes(false), next(rpus, au(40)).shot.bytes(false))
    }

    @Test
    fun `a seek resets the matcher and the fallback, and the first AU after it is no switch`() {
        val native = FakePlaybackManifestNative()
        val rpus = shotList(native)
        native.verdicts += listOf(inject(10), inject(20))
        next(rpus, au(0))
        rpus.onReset()
        assertEquals(1, native.calls.count { it.startsWith("reset") })
        assertEquals(1, fallbackRpus.resets)
        assertFalse(next(rpus, au(400)).providerSwitch)
    }

    @Test
    fun `release frees the manifest, its matcher and builder, and the fallback, once`() {
        val native = FakePlaybackManifestNative()
        val rpus = shotList(native)
        rpus.release()
        rpus.release()
        assertTrue(native.live.isEmpty())
        assertEquals(3, native.released.size)
        assertEquals(1, fallbackRpus.released)
    }

    // DV4.10: the 8.1 branch, for PQ tracks.

    private val noHdr10Plus = DvRpuSource.Prepared.Unavailable("no HDR10+ SEI in the hvcC or the first AU (static HDR10 is DV3.3)")
    private val hdr10PlusFallback = DvRpuSource { _, _ -> noHdr10Plus }
    private val staticNative = FakeHdr10PlusNative()

    private fun source81(
        native: FakePlaybackManifestNative,
        fetch: ShotListManifests.Pending = pending(),
        hdr10Plus: DvRpuSource = hdr10PlusFallback,
        static81: DvRpuSource = Static81DvRpuSource(staticNative),
    ) = ShotListDvRpuSource(hdr10Plus, HlgComposer.BT2100, fetch, native, static81)

    /** A fetch whose manifest the source must not wait for. */
    private fun unasked() = ShotListManifests.Pending(
        object : Future<FetchedManifest?> by CompletableFuture() {
            override fun get(timeout: Long, unit: TimeUnit): FetchedManifest? = error("the manifest was awaited")
        },
        waitMs = 0,
    )

    @Test
    fun `an 8_1 manifest that passes every check converts a PQ track, the static 8_1 RPU its fallback`() {
        val native = FakePlaybackManifestNative()
        val prepared = source81(native).prepare(p81, facts) as DvRpuSource.Prepared.Ready
        assertTrue(prepared.rpus is ShotListTrackRpus)
        assertEquals(
            listOf("parse", "createMatcher 1", "checkSource 1 5", "checkTrack 1 3840x2160 1/1000", "checkProfile81 1", "createBuilder 1", "lookName 1"),
            native.calls,
        )
        val key = fileIdentity.lookupKeyHex.take(12)
        assertTrue(prepared.label, prepared.label.startsWith("shot list $key, fallback static 8.1, L1 0/1229/3079 from MaxCLL not stated"))
        assertEquals(1229, fakeAvgOf(prepared.rpus.first))
        assertEquals("the static builder is released at once", listOf(Handle(1)), staticNative.released)
        prepared.rpus.release()
        assertTrue(native.live.isEmpty())
    }

    @Test
    fun `without a usable manifest a PQ track gets the HDR10+ answer and no static RPU is made`() {
        val timeout = ShotListManifests.Pending(CompletableFuture<FetchedManifest?>(), waitMs = 0)
        val cases = listOf(
            "no manifest" to (FakePlaybackManifestNative() to pending(null)),
            "a timeout" to (FakePlaybackManifestNative() to timeout),
            "a parser refusal" to (FakePlaybackManifestNative().apply { parseResult = Code.MANIFEST } to pending()),
            "another file or track" to (FakePlaybackManifestNative().apply { checkResult = Code.MANIFEST } to pending()),
            "an 8.4 manifest" to (FakePlaybackManifestNative().apply { profile81Result = Code.MANIFEST } to pending()),
            "a refused builder" to (FakePlaybackManifestNative().apply { createBuilderResult = Code.MANIFEST } to pending()),
        )
        for ((case, setup) in cases) {
            val (native, fetch) = setup
            assertSame(case, noHdr10Plus, source81(native, fetch).prepare(p81, facts))
            assertTrue(case, native.live.isEmpty())
            assertFalse(case, native.calls.any { it.startsWith("checkComposer") })
        }
        val native = FakePlaybackManifestNative()
        assertSame(noHdr10Plus, source81(native, unasked()).prepare(p81, DvTrackFacts()))
        assertTrue("no manifest call without an identity", native.calls.isEmpty())
        assertTrue("a no-manifest path never makes the static RPU", staticNative.created.isEmpty())
    }

    @Test
    fun `an HDR10+ track keeps its own RPUs and is not looked up`() {
        val hdr10PlusRpus = DvRpuSource.Prepared.Ready(StaticTrackRpus(staticRpu), "HDR10+ 8.1")
        val native = FakePlaybackManifestNative()
        val source = source81(native, unasked(), hdr10Plus = { _, _ -> hdr10PlusRpus })
        assertSame(hdr10PlusRpus, source.prepare(p81, facts))
        assertTrue(native.calls.isEmpty())
        assertTrue(staticNative.created.isEmpty())
    }

    @Test
    fun `a static RPU that fails under an accepted manifest keeps the track native and frees the session`() {
        val native = FakePlaybackManifestNative()
        val failing = Static81DvRpuSource(FakeHdr10PlusNative().apply { failRender = true })
        assertEquals(
            DvRpuSource.Prepared.Unavailable("static 8.1: renderShot failed: RPU"),
            source81(native, static81 = failing).prepare(p81, facts),
        )
        assertTrue("every handle released", native.live.isEmpty())
    }

    @Test
    fun `a rejection hands over to the static RPU, and the track prepared again after it is static`() {
        val native = FakePlaybackManifestNative()
        val fetch = pending()
        val source = source81(native, fetch)
        val first = (source.prepare(p81, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(inject(10, refresh = true), Outcome.Ok(AuVerdict.Rejected(RejectReason.SIZE, 1)))
        assertArrayEquals(rpuOf(L1(10, 11, 12)).bytes(true), next(first, au(0)).shot.bytes(true))
        val rejected = next(first, au(40))
        assertEquals(1229, fakeAvgOf(rejected.shot))
        assertTrue(rejected.providerSwitch)
        assertTrue(fetch.dropped)
        first.release()
        // A Tracks element read again prepares the track again: it is Dolby Vision already, so static.
        val again = source.prepare(p81, facts) as DvRpuSource.Prepared.Ready
        assertTrue(again.rpus is StaticTrackRpus)
        assertTrue(again.label, again.label.startsWith("static 8.1, L1 0/1229/3079"))
        assertEquals("the manifest is not opened again", 1, native.calls.count { it == "parse" })
        assertTrue(native.live.isEmpty())
    }

    @Test
    fun `after a drop a new extractor or a track that never took the manifest stays native`() {
        val native = FakePlaybackManifestNative()
        val fetch = pending()
        val source = source81(native, fetch)
        val first = (source.prepare(p81, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += Outcome.Ok(AuVerdict.Rejected(RejectReason.CRC, 0))
        next(first, au(0))
        first.release()
        val made = staticNative.created.size
        // A second PQ track of the same extractor, with its own CodecPrivate.
        val other = DvTrackFacts(identity = DvTrackIdentity(byteArrayOf(4, 5, 6), 3840, 2160, 1_000_000))
        assertSame(noHdr10Plus, source.prepare(p81, other))
        // A replay on the same player: a new extractor, so a new source, over the same dropped fetch.
        assertSame(noHdr10Plus, source81(native, fetch).prepare(p81, facts))
        assertEquals("no static RPU for either", made, staticNative.created.size)
        assertEquals(1, native.calls.count { it == "parse" })
        // The track that took the manifest is still static.
        assertTrue(source.prepare(p81, facts) is DvRpuSource.Prepared.Ready)
    }

    @Test
    fun `a second track that took the manifest too keeps the static RPU after another track's drop`() {
        val native = FakePlaybackManifestNative()
        val source = source81(native)
        val other = DvTrackFacts(identity = DvTrackIdentity(byteArrayOf(4, 5, 6), 3840, 2160, 1_000_000))
        val first = (source.prepare(p81, facts) as DvRpuSource.Prepared.Ready).rpus
        assertTrue((source.prepare(p81, other) as DvRpuSource.Prepared.Ready).rpus is ShotListTrackRpus)
        native.verdicts += Outcome.Ok(AuVerdict.Rejected(RejectReason.CRC, 0))
        next(first, au(0))
        assertTrue((source.prepare(p81, other) as DvRpuSource.Prepared.Ready).rpus is StaticTrackRpus)
    }

    @Test
    fun `the 8_4 path does not take an 8_1 manifest's static source`() {
        val native = FakePlaybackManifestNative()
        val prepared = source81(native, hdr10Plus = fallback).prepare(p84, facts) as DvRpuSource.Prepared.Ready
        assertTrue(native.calls.contains("checkComposer 1 BT2100"))
        assertFalse(native.calls.any { it.startsWith("checkProfile81") })
        assertEquals("shot list ${fileIdentity.lookupKeyHex.take(12)}, fallback static 8.4", prepared.label)
        assertTrue(staticNative.created.isEmpty())
    }

    @Test
    fun `with the switch unset or no fetch the 8_1 source is the HDR10+ source itself`() {
        mockkObject(DebugSwitches)
        try {
            every { DebugSwitches.flag(any()) } returns null
            assertSame(hdr10PlusFallback, p81Source(hdr10PlusFallback, pending(), staticNative, seiStatic = true))
            every { DebugSwitches.flag(ShotListDvRpuSource.HDR10_SWITCH) } returns false
            assertSame(hdr10PlusFallback, p81Source(hdr10PlusFallback, pending(), staticNative, seiStatic = true))
            every { DebugSwitches.flag(ShotListDvRpuSource.HDR10_SWITCH) } returns true
            assertSame(hdr10PlusFallback, p81Source(hdr10PlusFallback, null, staticNative, seiStatic = true))
            assertTrue(p81Source(hdr10PlusFallback, pending(), staticNative, seiStatic = true) is ShotListDvRpuSource)
        } finally {
            unmockkObject(DebugSwitches)
        }
        assertEquals("debug.nuvio.dv_manifest_hdr10", ShotListDvRpuSource.HDR10_SWITCH)
    }

    @Test
    fun `the saved HDR10 setting turns HDR10 manifests on, and a set switch wins over it`() {
        fun on(switch: Boolean?, saved: Boolean): Boolean {
            every { DebugSwitches.flag(ShotListDvRpuSource.HDR10_SWITCH) } returns switch
            return p81Source(hdr10PlusFallback, pending(savedHdr10 = saved), staticNative, seiStatic = true) is ShotListDvRpuSource
        }
        mockkObject(DebugSwitches)
        try {
            every { DebugSwitches.flag(any()) } returns null
            assertTrue(on(switch = null, saved = true))
            assertFalse(on(switch = null, saved = false))
            assertFalse(on(switch = false, saved = true))
            assertTrue(on(switch = true, saved = false))
        } finally {
            unmockkObject(DebugSwitches)
        }
    }

    @Test
    fun `with HDR10+ off the switch still gives a PQ track its manifest, the static L1 from the container`() {
        val native = FakePlaybackManifestNative()
        mockkObject(DebugSwitches)
        val source = try {
            every { DebugSwitches.flag(any()) } returns null
            every { DebugSwitches.flag(ShotListDvRpuSource.HDR10_SWITCH) } returns true
            p81Source(Hdr10PlusDvRpuSource(enabled = false, native = staticNative), pending(), staticNative, seiStatic = true, manifestNative = native)
        } finally {
            unmockkObject(DebugSwitches)
        }
        val container = DvTrackFacts(maxContentLightLevel = 500, identity = identity)
        val prepared = source.prepare(p81, container) as DvRpuSource.Prepared.Ready
        assertTrue(prepared.label, "fallback static 8.1, L1 0/1229/2771 from MaxCLL 500 (container), MaxFALL not stated" in prepared.label)
        // A known limit: with HDR10+ off the extractor does not read the first AU's static SEI.
        val config = DolbyVisionConversionConfig(active = false, convertNonDolbyVision = true, stats = DolbyVisionStatsSession())
        assertFalse(DolbyVisionMatroskaTransformer(config, hdr10PlusEnabled = false, seiStaticEnabled = true).readsSeiStatic())
    }

    // DV4.16: lookup, acceptance, look selection, first output and release summary logs.

    private val key = fileIdentity.lookupKeyHex.take(12)
    private val jsonDigest = PlaybackManifestSession.digestOf(manifest.json)

    private fun loggedSource(
        native: FakePlaybackManifestNative,
        lines: MutableList<String>,
        fetch: ShotListManifests.Pending = pending(),
        composer: HlgComposer = HlgComposer.BT2100,
        applyLook: Boolean = true,
    ) = ShotListDvRpuSource(fallback, composer, fetch, native, applyLook = applyLook, log = { lines += it })

    private fun loggedSource81(
        native: FakePlaybackManifestNative,
        lines: MutableList<String>,
        fetch: ShotListManifests.Pending = pending(),
        applyLook: Boolean = true,
    ) = ShotListDvRpuSource(hdr10PlusFallback, HlgComposer.BT2100, fetch, native, Static81DvRpuSource(staticNative), applyLook = applyLook, log = { lines += it })

    @Test
    fun `acceptance never claims a written grade before the first AU`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val prepared = loggedSource(native, lines).prepare(p84, facts) as DvRpuSource.Prepared.Ready
        assertEquals(
            listOf(
                "DV_MANIFEST: manifest $key accepted for the track, 3840x2160, " +
                    "digest $jsonDigest, profile 8.4, composer BT2100, look auto selected, look switch on"
            ),
            lines,
        )
        assertTrue(lines.none { "graded" in it || "applied" in it || "written" in it })
        prepared.rpus.release()
    }

    @Test
    fun `graded playback logs first graded output once and summarizes counts with cached lookName`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = (loggedSource(native, lines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(inject(10, refresh = true), inject(20, refresh = true, shot = 2))
        next(rpus, au(0, index = 0))
        next(rpus, au(40, index = 1))
        rpus.release()

        assertEquals(1, native.calls.count { it.startsWith("lookName") })
        assertEquals(
            "DV_MANIFEST: manifest $key first output: graded, shot 1, look auto, decode index 0, ticks 0",
            lines[1],
        )
        assertEquals(
            "DV_MANIFEST: manifest $key: 2 AUs from the manifest, 0 from the fallback " +
                "(manifest: 2 graded (auto); digest $jsonDigest, profile 8.4, composer BT2100, look switch on)",
            lines[2],
        )
        assertEquals(3, lines.size)
    }

    @Test
    fun `switch off with a look present logs measured L1 and never says graded`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = (loggedSource(native, lines, applyLook = false).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(inject(10, refresh = true), inject(20, refresh = true))
        assertArrayEquals(rpuOf(L1(10, 11, 12)).bytes(true), next(rpus, au(0, index = 0)).shot.bytes(true))
        assertArrayEquals(rpuOf(L1(20, 21, 22)).bytes(true), next(rpus, au(40, index = 1)).shot.bytes(true))
        rpus.release()

        assertEquals(
            "DV_MANIFEST: manifest $key accepted for the track, 3840x2160, " +
                "digest $jsonDigest, profile 8.4, composer BT2100, " +
                "look auto not selected, L1 only (debug.nuvio.dv_manifest_look off), look switch off",
            lines[0],
        )
        assertEquals(
            "DV_MANIFEST: manifest $key first output: measured L1, shot 1, look auto (not selected), decode index 0, ticks 0",
            lines[1],
        )
        assertEquals(
            "DV_MANIFEST: manifest $key: 2 AUs from the manifest, 0 from the fallback " +
                "(manifest: 2 measured L1; digest $jsonDigest, profile 8.4, composer BT2100, look switch off)",
            lines[2],
        )
        assertTrue(lines.toString(), lines.none { "graded" in it || "applied" in it })
    }

    @Test
    fun `absent look logs measured L1 with no look and never says graded`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { look = null }
        val rpus = (loggedSource(native, lines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(inject(10, refresh = true), inject(20, refresh = true))
        next(rpus, au(0, index = 0))
        next(rpus, au(40, index = 1))
        rpus.release()

        assertEquals(
            "DV_MANIFEST: manifest $key accepted for the track, 3840x2160, " +
                "digest $jsonDigest, profile 8.4, composer BT2100, no look, L1 only, look switch on",
            lines[0],
        )
        assertEquals(
            "DV_MANIFEST: manifest $key first output: measured L1, shot 1, look none, decode index 0, ticks 0",
            lines[1],
        )
        assertEquals(
            "DV_MANIFEST: manifest $key: 2 AUs from the manifest, 0 from the fallback " +
                "(manifest: 2 measured L1; digest $jsonDigest, profile 8.4, composer BT2100, look switch on)",
            lines[2],
        )
        assertTrue(lines.toString(), lines.none { "graded" in it })
    }

    @Test
    fun `absent and earlier-dropped manifests log profile, reason and what the track keeps`() {
        val lines84Missing = mutableListOf<String>()
        assertSame(fallbackRpus, (loggedSource(FakePlaybackManifestNative(), lines84Missing, fetch = pending(null)).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus)
        assertEquals(listOf("DV_MANIFEST: no manifest used: no manifest from the lookup, profile 8.4, keeps static 8.4"), lines84Missing)

        val dropped84 = pending().apply { markDropped() }
        val lines84Dropped = mutableListOf<String>()
        assertSame(fallbackRpus, (loggedSource(FakePlaybackManifestNative(), lines84Dropped, fetch = dropped84).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus)
        assertEquals(listOf("DV_MANIFEST: no manifest used: dropped earlier in this playback, profile 8.4, keeps static 8.4"), lines84Dropped)

        val lines81Missing = mutableListOf<String>()
        assertSame(noHdr10Plus, loggedSource81(FakePlaybackManifestNative(), lines81Missing, fetch = pending(null)).prepare(p81, facts))
        assertEquals(listOf("DV_MANIFEST: no manifest used: no manifest from the lookup, profile 8.1, track stays native"), lines81Missing)

        val dropped81 = pending().apply { markDropped() }
        val lines81Dropped = mutableListOf<String>()
        assertSame(noHdr10Plus, loggedSource81(FakePlaybackManifestNative(), lines81Dropped, fetch = dropped81).prepare(p81, facts))
        assertEquals(listOf("DV_MANIFEST: no manifest used: dropped earlier in this playback, profile 8.1, track stays native"), lines81Dropped)
    }

    @Test
    fun `refusals by parser, checks and mid-stream matcher log digest, profile, kept fallback and counts`() {
        val parserLines = mutableListOf<String>()
        val parserNative = FakePlaybackManifestNative().apply { parseResult = Code.MANIFEST }
        assertSame(fallbackRpus, (loggedSource(parserNative, parserLines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus)
        assertEquals(
            listOf("DV_MANIFEST: manifest $key refused by the parser: MANIFEST, digest $jsonDigest, profile 8.4, keeps static 8.4"),
            parserLines,
        )

        val composerLines = mutableListOf<String>()
        val composerNative = FakePlaybackManifestNative().apply { composerResult = Code.MANIFEST }
        assertSame(fallbackRpus, (loggedSource(composerNative, composerLines, composer = HlgComposer.CANARY).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus)
        assertEquals(
            listOf("DV_MANIFEST: manifest $key not used: composer check MANIFEST for CANARY, digest $jsonDigest, profile 8.4, keeps static 8.4"),
            composerLines,
        )

        val p81Lines = mutableListOf<String>()
        val p81Native = FakePlaybackManifestNative().apply { profile81Result = Code.MANIFEST }
        assertSame(noHdr10Plus, loggedSource81(p81Native, p81Lines).prepare(p81, facts))
        assertEquals(
            listOf("DV_MANIFEST: manifest $key not used: profile check MANIFEST: not an 8.1 manifest, digest $jsonDigest, profile 8.1, track stays native"),
            p81Lines,
        )

        val streamLines = mutableListOf<String>()
        val streamNative = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = (loggedSource(streamNative, streamLines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        streamNative.verdicts += listOf(inject(10), Outcome.Ok(AuVerdict.Rejected(RejectReason.SIZE, 1)))
        next(rpus, au(0, index = 0))
        assertSame(staticRpu, next(rpus, au(40, index = 1)).shot)
        assertSame(staticRpu, next(rpus, au(80, index = 2)).shot)
        rpus.release()

        val dropReason = "rejected (SIZE) at decode index 1, AU 1 of the generation"
        assertEquals("DV_MANIFEST: manifest $key first output: graded, shot 1, look auto, decode index 0, ticks 0", streamLines[1])
        assertEquals("DV_MANIFEST: manifest $key dropped: $dropReason; the fallback for the rest of the playback", streamLines[2])
        assertEquals("DV_MANIFEST: manifest $key first output: fallback (after drop: $dropReason), decode index 1, ticks 40", streamLines[3])
        assertEquals(
            "DV_MANIFEST: manifest $key: 1 AUs from the manifest, 2 from the fallback " +
                "(manifest: 1 graded (auto); fallback: 2 after drop ($dropReason); " +
                "digest $jsonDigest, profile 8.4, composer BT2100, look switch on)",
            streamLines[4],
        )
    }

    @Test
    fun `render failure on the first shot counts as fallback and never logs graded`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply {
            look = "auto"
            renderResult = Code.UNKNOWN
        }
        val rpus = (loggedSource(native, lines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(inject(10), inject(10))
        assertSame(staticRpu, next(rpus, au(0, index = 0)).shot)
        assertSame(staticRpu, next(rpus, au(40, index = 1)).shot)
        rpus.release()

        val dropReason = "shot 1 could not be rendered: UNKNOWN"
        assertTrue(lines.toString(), lines.none { "graded" in it })
        assertEquals("DV_MANIFEST: manifest $key dropped: $dropReason; the fallback for the rest of the playback", lines[1])
        assertEquals("DV_MANIFEST: manifest $key first output: fallback (after drop: $dropReason), decode index 0, ticks 0", lines[2])
        assertEquals(
            "DV_MANIFEST: manifest $key: 0 AUs from the manifest, 2 from the fallback " +
                "(fallback: 2 after drop ($dropReason); digest $jsonDigest, profile 8.4, composer BT2100, look switch on)",
            lines[3],
        )
    }

    @Test
    fun `unreadable look name logs look unknown and never says graded`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { lookResult = Code.UNAVAILABLE }
        val rpus = (loggedSource(native, lines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(inject(10), inject(20))
        next(rpus, au(0, index = 0))
        next(rpus, au(40, index = 1))
        rpus.release()

        assertEquals(
            "DV_MANIFEST: manifest $key accepted for the track, 3840x2160, " +
                "digest $jsonDigest, profile 8.4, composer BT2100, look unknown (UNAVAILABLE), selected if the manifest has one, look switch on",
            lines[0],
        )
        assertEquals(
            "DV_MANIFEST: manifest $key first output: look unknown, shot 1, look unknown (UNAVAILABLE), decode index 0, ticks 0",
            lines[1],
        )
        assertEquals(
            "DV_MANIFEST: manifest $key: 2 AUs from the manifest, 0 from the fallback " +
                "(manifest: 2 look unknown; digest $jsonDigest, profile 8.4, composer BT2100, look switch on)",
            lines[2],
        )
        assertTrue(lines.toString(), lines.none { "graded" in it })
    }

    @Test
    fun `seek keeps running counts and emits each first-output line only once`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = (loggedSource(native, lines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(
            Outcome.Ok(AuVerdict.Fallback),
            inject(10),
            Outcome.Ok(AuVerdict.Fallback),
            inject(20),
            inject(30),
        )
        next(rpus, au(0, index = 0))
        next(rpus, au(40, index = 1))
        rpus.onReset()
        next(rpus, au(400, index = 0))
        next(rpus, au(440, index = 1))
        next(rpus, au(480, index = 2))
        rpus.release()

        assertEquals(1, lines.count { "first output: fallback" in it })
        assertEquals(1, lines.count { "first output: graded" in it })
        assertEquals(
            "DV_MANIFEST: manifest $key: 3 AUs from the manifest, 2 from the fallback " +
                "(manifest: 3 graded (auto); fallback: 2 no shot from the matcher; " +
                "digest $jsonDigest, profile 8.4, composer BT2100, look switch on)",
            lines.last(),
        )
    }

    @Test
    fun `release counter splits add up to manifest and fallback totals`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = (loggedSource(native, lines).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(
            Outcome.Ok(AuVerdict.Fallback),
            inject(10),
            inject(20),
            Outcome.Failed(Code.BAD_ARGUMENT),
            Outcome.Ok(AuVerdict.Rejected(RejectReason.CRC, 4)),
        )
        next(rpus, au(0, index = 0))
        next(rpus, au(40, index = 1))
        next(rpus, au(80, index = 2))
        next(rpus, au(120, index = 3))
        next(rpus, au(160, index = 4))
        next(rpus, au(200, index = 5))
        rpus.release()

        val release = lines.last()
        val totals = Regex("""manifest \w+: (\d+) AUs from the manifest, (\d+) from the fallback""").find(release)!!.groupValues
        val manifestTotal = totals[1].toLong()
        val fallbackTotal = totals[2].toLong()
        val manifestPart = Regex("""manifest: ([^;]+)""").find(release)!!.groupValues[1]
        val fallbackPart = Regex("""fallback: ([^;]+)""").find(release)!!.groupValues[1]
        val manifestSum = Regex("""(\d+) (?:graded|measured L1|look unknown)""").findAll(manifestPart).sumOf { it.groupValues[1].toLong() }
        val fallbackSum = Regex("""(\d+) (?:no shot from the matcher|refused argument|after drop)""").findAll(fallbackPart).sumOf { it.groupValues[1].toLong() }
        assertEquals(2L, manifestTotal)
        assertEquals(4L, fallbackTotal)
        assertEquals(manifestTotal, manifestSum)
        assertEquals(fallbackTotal, fallbackSum)
        assertTrue(release, "1 no shot from the matcher, 1 refused argument, 2 after drop (rejected (CRC) at decode index 4, AU 4 of the generation)" in release)
    }

    @Test
    fun `profile 8_1 acceptance, first outputs and release report profile 8_1 and composer n_a`() {
        val lines = mutableListOf<String>()
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = (loggedSource81(native, lines).prepare(p81, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(Outcome.Ok(AuVerdict.Fallback), inject(10, refresh = true, shot = 3))
        next(rpus, au(0, index = 0))
        next(rpus, au(40, index = 1))
        rpus.release()

        assertEquals(
            "DV_MANIFEST: manifest $key accepted for the track, 3840x2160, " +
                "digest $jsonDigest, profile 8.1, composer n/a, look auto selected, look switch on",
            lines[0],
        )
        assertEquals("DV_MANIFEST: manifest $key first output: fallback (no shot from the matcher), decode index 0, ticks 0", lines[1])
        assertEquals("DV_MANIFEST: manifest $key first output: graded, shot 3, look auto, decode index 1, ticks 40", lines[2])
        assertEquals(
            "DV_MANIFEST: manifest $key: 1 AUs from the manifest, 1 from the fallback " +
                "(manifest: 1 graded (auto); fallback: 1 no shot from the matcher; " +
                "digest $jsonDigest, profile 8.1, composer n/a, look switch on)",
            lines[3],
        )
    }

    @Test
    fun `no manifest log line contains a URL`() {
        val urlManifest = FetchedManifest(fileIdentity, """{"url":"https://manifests.example.com/abc.dvmanifest.json"}""".toByteArray())
        val lines = mutableListOf<String>()

        loggedSource(FakePlaybackManifestNative(), lines, fetch = pending(null)).prepare(p84, facts)
        loggedSource(FakePlaybackManifestNative().apply { parseResult = Code.MANIFEST }, lines, fetch = pending(urlManifest)).prepare(p84, facts)
        loggedSource(FakePlaybackManifestNative().apply { checkResult = Code.MANIFEST }, lines, fetch = pending(urlManifest)).prepare(p84, facts)

        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val rpus = (loggedSource(native, lines, fetch = pending(urlManifest)).prepare(p84, facts) as DvRpuSource.Prepared.Ready).rpus
        native.verdicts += listOf(Outcome.Ok(AuVerdict.Fallback), inject(10), Outcome.Ok(AuVerdict.Rejected(RejectReason.SIZE, 2)))
        next(rpus, au(0, index = 0))
        next(rpus, au(40, index = 1))
        next(rpus, au(80, index = 2))
        rpus.release()

        assertTrue(lines.isNotEmpty())
        for (line in lines) {
            assertTrue(line, line.startsWith("DV_MANIFEST: "))
            assertFalse(line, "://" in line)
            assertFalse(line, "http" in line.lowercase())
            assertFalse(line, "example.com" in line)
            assertFalse(line, ".dvmanifest.json" in line)
        }
    }
}
