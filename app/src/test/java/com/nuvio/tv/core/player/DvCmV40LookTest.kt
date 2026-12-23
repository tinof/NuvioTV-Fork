package com.nuvio.tv.core.player

import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.L1
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.QualityClass
import com.nuvio.tv.core.player.DoviRpuBuilder.RejectReason
import com.nuvio.tv.core.player.DoviRpuGuard.Verdict
import android.net.Uri
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleParser
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService

/**
 * ROADMAP DV8.6: the look of a playback manifest for the RPUs of a Dolby Vision track, through
 * [DolbyVisionMatroskaTransformer] with [DvCmV40Look] and [DvCmV40Upgrade] on fake libraries. The
 * session's library ([FakePlaybackManifestNative]) marks an RPU with a look by `0x4C` and the shot after
 * `0x40`; the plain upgrade appends `0x40` only.
 */
@UnstableApi
class DvCmV40LookTest {

    private val idr = byteArrayOf(0x26, 0x01, 0x11, 0x22, 0x33)
    // An enhancement-layer NAL in the unspec63 wrapper, as a Profile 7 single-track remux carries it.
    private val el = byteArrayOf(0x7E, 0x01, 0x44, 0x55)
    private val rpu = byteArrayOf(0x7C, 0x01, 0x19, 0x08, 0x09, 0x0A, 0x0B)
    private val p7Rpu = byteArrayOf(0x7C, 0x01, 0x07, 0x07, 0x07)
    // What the fake libdovi gives for p7Rpu: the converted 8.1 RPU.
    private val converted = byteArrayOf(0x7C, 0x01, 0x08, 0x01, 0x02, 0x03)

    private val identity = DvTrackIdentity(byteArrayOf(0x01, 0x02, 0x03), 3840, 2160, 1_000_000)
    private val source = ManifestSourceIdentity(1, ByteArray(32), ByteArray(32))
    private val l1 = L1(10, 11, 12)

    // dvcC: version 1.0, profile, level 6, RPU and BL present (EL for Profile 7), compatibility id.
    private fun dvcC(profile: Int, compatibilityId: Int): ByteArray {
        val el = if (profile == 7) 1 else 0
        val bits = (profile shl 9) or (6 shl 3) or (1 shl 2) or (el shl 1) or 1
        return byteArrayOf(1, 0, (bits ushr 8).toByte(), bits.toByte(), (compatibilityId shl 4).toByte()) + ByteArray(19)
    }

    private val p81 = dvcC(8, 1)
    private val p7 = dvcC(7, 6)

    private val native = FakePlaybackManifestNative().apply { look = "auto" }
    private val lines = mutableListOf<String>()
    private val plainCalls = mutableListOf<List<Byte>>()
    private val plainNative = DvCmV40Upgrade.Native { nal, offset, length, _, _ ->
        plainCalls += nal.copyOfRange(offset, offset + length).toList()
        Outcome.Ok(upgradedOf(nal, offset, length))
    }
    private val refreshReads = mutableListOf<List<Byte>>()
    private val reports = mutableListOf<Boolean>()
    private var streamRefresh: Boolean? = true
    private val pending = ShotListManifests.Pending(CompletableFuture.completedFuture(FetchedManifest(source, "{}".toByteArray())), 0)

    @After
    fun unmockBridge() = unmockkObject(DoviBridge)

    private fun inject(shot: Int, start: Boolean = false) = Outcome.Ok(AuVerdict.Inject(l1, start, shot, QualityClass.FULL))

    private fun transformer(
        config: DolbyVisionConversionConfig = DolbyVisionConversionConfig(active = false, stats = DolbyVisionStatsSession()),
        applyLook: Boolean = true,
        withUpgrade: Boolean = true,
        stripRpuOnly: Boolean = false,
    ) = DolbyVisionMatroskaTransformer(
        config = config,
        stripRpuOnly = stripRpuOnly,
        cmV40Upgrade = DvCmV40Upgrade(
            DvCmV40Upgrade.Options(),
            plainNative,
            log = { lines += it },
            check = { _, _, _ -> Verdict.OK },
            sceneRefresh = { nal, offset, length ->
                refreshReads += nal.copyOfRange(offset, offset + length).toList()
                streamRefresh
            },
            onUpgraded = { reports += it },
        ).takeIf { withUpgrade },
        cmV40Look = DvCmV40Look(pending, native, applyLook, log = { lines += it }),
    )

    private fun sample(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            for (shift in 24 downTo 0 step 8) out.write((nal.size ushr shift) and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    /** One AU of track 1 as the extractor hands it over: the track, then the ticks, then the sample. */
    private fun DolbyVisionMatroskaTransformer.au(sample: ByteArray, ticks: Long, config: ByteArray, laceCount: Int = 1): ByteArray {
        onDolbyVisionTrack(1)
        onSampleTicks(ticks, laceCount)
        val out = transformHevcSample(sample, sample.size, 4, null, config) ?: return sample
        return out.copyOf(lastTransformedSampleLength())
    }

    private fun looked(nal: ByteArray, shot: Int) = upgradedOf(nal, 0, nal.size) + byteArrayOf(0x4C, shot.toByte())

    private fun plain(nal: ByteArray) = upgradedOf(nal, 0, nal.size)

    private fun nexts() = native.calls.filter { it.startsWith("next") }

    private fun closedLine() = lines.single { it.startsWith("DV_CM40: closed:") }

    /** libdovi converting [p7Rpu] to [converted] into its output buffer, as the native library does. */
    private fun convertingProfile7() {
        mockkObject(DoviBridge)
        every { DoviBridge.convertDv7RpuToDv81NonAllocating(any(), any(), any(), any(), any()) } answers {
            System.arraycopy(converted, 0, DoviBridge.rpuOutBuffer, 0, converted.size)
            converted.size
        }
    }

    // Which tracks open a session.

    @Test
    fun `a live manifest is no manifest for a Dolby Vision track`() {
        val timing = FakeLiveTiming()
        val answer = LiveManifestAnswer("run", LiveManifestAnswer.State.RUNNING, 0, 0.0, "{}".toByteArray(), emptyList())
        val feed = LiveManifestFeed("key", "{}".toByteArray(), answer, { _, _ -> error("asked") }, LiveEdgeBuffer(timing::nowMs), timing) {}
        val live = ShotListManifests.Pending(CompletableFuture.completedFuture(FetchedManifest(source, feed.header, feed)), 0)
        assertFalse(DvCmV40Look(live, native, log = { lines += it }).onTrack(1, identity, "Profile 8.1"))
        assertTrue(native.calls.isEmpty())
        assertTrue("nobody reads it", timing.pollers.isEmpty())
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `a Profile 8_1 track passes the source, track and 8_1 checks and opens one session`() {
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        assertEquals(
            listOf("parse", "createMatcher 1", "checkSource 1 1", "checkTrack 1 3840x2160 1/1000", "checkProfile81 1", "lookName 1"),
            native.calls
        )
        assertTrue(lines.single().startsWith("DV_MANIFEST: manifest ${source.lookupKeyHex.take(12)} accepted for the Profile 8.1 track"))
        assertTrue(lines.single(), lines.single().endsWith("look auto written into the stream's RPUs"))
    }

    @Test
    fun `Profile 5, 8_2, 8_4 and unconverted Profile 7 tracks open no session`() {
        val inactive = DolbyVisionConversionConfig(active = false, stats = DolbyVisionStatsSession())
        val nativeFel = DolbyVisionConversionConfig(active = true, nativeProfile7 = true, stats = DolbyVisionStatsSession())
        for ((config, bytes) in listOf(
            inactive to dvcC(5, 0),
            inactive to dvcC(8, 2),
            inactive to dvcC(8, 4),
            inactive to p7,
            nativeFel to p7,
        )) {
            transformer(config).onDolbyVisionTrackIdentity(1, bytes, identity)
        }
        assertTrue(native.calls.toString(), native.calls.isEmpty())
    }

    @Test
    fun `without the upgrade, or under the RPU strip, no session opens`() {
        transformer(withUpgrade = false).onDolbyVisionTrackIdentity(1, p81, identity)
        transformer(stripRpuOnly = true).onDolbyVisionTrackIdentity(1, p81, identity)
        assertTrue(native.calls.isEmpty())
    }

    @Test
    fun `a manifest that fails a check is closed and the track keeps the plain upgrade`() {
        native.profile81Result = Code.MANIFEST
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        assertTrue(native.live.isEmpty())
        assertTrue(lines.single(), lines.single().contains("not used for the Profile 8.1 track: profile check MANIFEST"))
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 0, p81))
        assertTrue(nexts().isEmpty())
    }

    @Test
    fun `a track whose identity is not known opens no session`() {
        transformer().onDolbyVisionTrackIdentity(1, p81, null)
        assertTrue(native.calls.isEmpty())
        assertTrue(lines.single(), lines.single().contains("identity is not known"))
    }

    @Test
    fun `a track announced again starts over and leaves no session behind`() {
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        assertEquals(2, native.calls.count { it == "parse" })
        assertEquals(listOf(2L, 1L), native.released)
        t.onRelease()
        assertTrue(native.live.isEmpty())
    }

    // Where the shot goes.

    @Test
    fun `a Profile 8_1 track's in-band RPU takes the AU's shot, and an AU without one the plain upgrade`() {
        native.verdicts += listOf(inject(3, start = true), Outcome.Ok(AuVerdict.Fallback), inject(4))
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)

        assertArrayEquals(sample(idr, looked(rpu, 3)), t.au(sample(idr, rpu), 1001, p81))
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 1042, p81))
        assertArrayEquals(sample(idr, looked(rpu, 4)), t.au(sample(idr, rpu), 1083, p81, laceCount = 2))

        // The matcher gets the AU as stored, with its raw ticks and its block's lacing.
        val stored = sample(idr, rpu).size
        assertEquals(listOf("next 2 1001 0+$stored false", "next 2 1042 0+$stored false", "next 2 1083 0+$stored true"), nexts())
        assertEquals(listOf(rpu.toList()), plainCalls)
    }

    @Test
    fun `a converted Profile 7 track's in-band RPU takes the AU's shot after the EL strip`() {
        convertingProfile7()
        native.verdicts += inject(5)
        val t = transformer(DolbyVisionConversionConfig(active = true, stats = DolbyVisionStatsSession()))
        t.onDolbyVisionTrackIdentity(1, p7, identity)
        assertTrue(lines.single(), lines.single().contains("accepted for the Profile 7 track"))

        val au = sample(idr, el, p7Rpu)
        assertArrayEquals(sample(idr, looked(converted, 5)), t.au(au, 0, p7))
        // The matcher read the AU before the EL strip.
        assertEquals(listOf("next 2 0 0+${au.size} false"), nexts())
        assertTrue(native.calls.any { it.startsWith("upgradeLook 1 5 0+${converted.size}") })
    }

    @Test
    fun `a BlockAdditional RPU converted from Profile 7 gets the plain upgrade, even right after an AU with a shot`() {
        convertingProfile7()
        native.verdicts += inject(5)
        val t = transformer(DolbyVisionConversionConfig(active = true, stats = DolbyVisionStatsSession()))
        t.onDolbyVisionTrackIdentity(1, p7, identity)
        t.au(sample(idr, p7Rpu), 0, p7)
        val looks = native.calls.count { it.startsWith("upgradeLook") }

        t.onDolbyVisionTrack(1)
        val appended = t.onDolbyVisionBlockAdditionalData(p7Rpu, 0x64766343, p7)

        assertArrayEquals(plain(converted), appended)
        assertEquals(looks, native.calls.count { it.startsWith("upgradeLook") })
        assertEquals(listOf(converted.toList()), plainCalls)
    }

    // Rejection, seeks and the switch.

    @Test
    fun `a rejection gives every later RPU the plain upgrade and drops the file's manifest`() {
        native.verdicts += listOf(inject(0), Outcome.Ok(AuVerdict.Rejected(RejectReason.SIZE, 1)))
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)

        assertArrayEquals(sample(idr, looked(rpu, 0)), t.au(sample(idr, rpu), 0, p81))
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 40, p81))
        native.verdicts += inject(1)
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 80, p81))
        t.onReset()
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 0, p81))

        assertEquals("the matcher is not asked after the rejection, and not reset", 2, nexts().size)
        assertFalse(native.calls.any { it.startsWith("reset") })
        assertTrue(pending.dropped)
        assertTrue(lines.toString(), lines.any { it.contains("dropped: rejected (SIZE) at decode index 1; plain CM v4.0") })
    }

    @Test
    fun `a pending AU gets the plain upgrade and keeps the manifest`() {
        native.verdicts += listOf(Outcome.Ok(AuVerdict.Pending), inject(2))
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)

        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 0, p81))
        assertArrayEquals(sample(idr, looked(rpu, 2)), t.au(sample(idr, rpu), 42, p81))

        assertEquals(1, native.calls.count { it == "skip 2" })
        assertFalse(pending.dropped)
    }

    @Test
    fun `a seek resets the matcher, and the AU after it gets its own verdict`() {
        native.verdicts += listOf(inject(2), Outcome.Ok(AuVerdict.Fallback))
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        assertArrayEquals(sample(idr, looked(rpu, 2)), t.au(sample(idr, rpu), 0, p81))

        t.onReset()

        assertTrue(native.calls.contains("reset 2"))
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 4000, p81))
        assertFalse(pending.dropped)
    }

    @Test
    fun `an AU that comes without its ticks is not matched`() {
        native.verdicts += inject(2)
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        t.onDolbyVisionTrack(1)
        val au = sample(idr, rpu)
        val out = t.transformHevcSample(au, au.size, 4, null, p81)!!.copyOf(t.lastTransformedSampleLength())
        assertArrayEquals(sample(idr, plain(rpu)), out)
        assertTrue(nexts().isEmpty())
    }

    @Test
    fun `with the look switched off the RPUs get the plain upgrade`() {
        native.verdicts += listOf(inject(1, start = true), inject(1))
        val t = transformer(applyLook = false)
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        assertTrue(lines.single(), lines.single().endsWith("look auto not written (debug.nuvio.dv_manifest_look off), plain CM v4.0"))

        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 0, p81))
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 40, p81))
        assertFalse(native.calls.any { it.startsWith("upgradeLook") })
        assertEquals(2, native.calls.count { it.startsWith("upgrade ") })
        assertTrue("no flag is read without a look", refreshReads.isEmpty())

        t.onRelease()
        assertTrue(closedLine(), closedLine().contains("; 0 with the manifest's look"))
    }

    @Test
    fun `a look the library refuses on an RPU the plain upgrade takes drops the manifest`() {
        native.verdicts += listOf(inject(9), inject(9))
        native.upgradeResult = Code.BAD_ARGUMENT
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)

        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 0, p81))
        assertArrayEquals(sample(idr, plain(rpu)), t.au(sample(idr, rpu), 40, p81))

        assertEquals(1, nexts().size)
        assertTrue(pending.dropped)
        assertTrue(lines.toString(), lines.any { it.contains("dropped: the look could not be written (BAD_ARGUMENT)") })
    }

    // What the closed line counts.

    @Test
    fun `the closed line counts the RPUs with the look, the overshoots and the shot starts without a scene refresh`() {
        native.verdicts += listOf(inject(0, start = true), inject(0), Outcome.Ok(AuVerdict.Fallback), inject(1, start = true))
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)

        native.overshoot = true
        streamRefresh = false
        t.au(sample(idr, rpu), 0, p81)
        native.overshoot = false
        t.au(sample(idr, rpu), 40, p81)
        t.au(sample(idr, rpu), 80, p81)
        streamRefresh = true
        t.au(sample(idr, rpu), 120, p81)
        t.onRelease()

        assertEquals(
            "DV_CM40: closed: 4 RPUs upgraded, 0 kept (CM v4.0 already, or no display management data), " +
                "0 refused by the RPU check, 0 failed in the library; 3 with the manifest's look, 1 of them with an " +
                "L1 average plus lift above the L1 maximum, 1 shot starts without a stream scene refresh",
            closedLine()
        )
        assertEquals("the flag is read at shot starts only", listOf(rpu.toList(), rpu.toList()), refreshReads)
        assertTrue(lines.toString(), lines.any { it.endsWith("3 AUs with a shot, 1 without") })
        assertTrue(lines.toString(), lines.any { it.startsWith("DV_CM40: CM v2.9 RPUs of the manifest's shots get CM v4.0 metadata with the look (L1 as read") })
        assertTrue("every handle is released", native.live.isEmpty())
    }

    @Test
    fun `the player's CM badge hears once of the look and once of the plain upgrade`() {
        native.verdicts += listOf(inject(0, start = true), inject(0), Outcome.Ok(AuVerdict.Fallback), Outcome.Ok(AuVerdict.Fallback))
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)

        for (ticks in listOf(0L, 40L, 80L, 120L)) t.au(sample(idr, rpu), ticks, p81)

        assertEquals(listOf(true, false), reports)
    }

    @Test
    fun `a shot start whose scene refresh cannot be read is counted apart`() {
        native.verdicts += inject(0, start = true)
        streamRefresh = null
        val t = transformer()
        t.onDolbyVisionTrackIdentity(1, p81, identity)
        t.au(sample(idr, rpu), 0, p81)
        t.onRelease()
        assertTrue(
            closedLine(),
            closedLine().endsWith("0 shot starts without a stream scene refresh, 1 shot starts whose scene refresh could not be read")
        )
    }

    // The factory.

    /** What the factory gives a Matroska file: whether it started the manifest fetch, and whether the look is wired. */
    private fun factoryWiring(convertNonDolbyVision: Boolean, cmV40Upgrade: DvCmV40Upgrade.Options?): Pair<Int, Boolean> {
        var fetches = 0
        val executor = mockk<ExecutorService>()
        every { executor.submit(any<Callable<FetchedManifest?>>()) } answers {
            fetches++
            CompletableFuture.completedFuture(null)
        }
        val manifests = ShotListManifests("http://host/dv", mockk(relaxed = true), mockk(relaxed = true), executor = executor)
        val factory = DolbyVisionExtractorsFactory(
            ExtractorsFactory { arrayOf(androidx.media3.extractor.mkv.MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED)) },
            DolbyVisionConversionConfig(active = false, convertNonDolbyVision = convertNonDolbyVision, stats = DolbyVisionStatsSession()),
            shotLists = manifests,
            cmV40Upgrade = cmV40Upgrade,
        )
        val mkv = factory.createExtractors(mockk<Uri>(relaxed = true), emptyMap()).single() as com.nuvio.tv.core.player.dvmkv.MatroskaExtractor
        val transformer = mkv.dolbyVisionSampleTransformer as DolbyVisionMatroskaTransformer
        val look = DolbyVisionMatroskaTransformer::class.java.getDeclaredField("cmV40Look").apply { isAccessible = true }.get(transformer)
        return fetches to (look != null)
    }

    @Test
    fun `with the upgrade on the factory fetches the manifest and wires the look, without HDR10 or HLG conversion`() {
        assertEquals(1 to true, factoryWiring(convertNonDolbyVision = false, cmV40Upgrade = DvCmV40Upgrade.Options()))
        assertEquals(1 to true, factoryWiring(convertNonDolbyVision = true, cmV40Upgrade = DvCmV40Upgrade.Options()))
    }

    @Test
    fun `without the upgrade the factory wires no look, and fetches only for HDR10 and HLG conversion`() {
        assertEquals(1 to false, factoryWiring(convertNonDolbyVision = true, cmV40Upgrade = null))
        assertEquals(0 to false, factoryWiring(convertNonDolbyVision = false, cmV40Upgrade = null))
    }

    @Test
    fun `without a session the closed line is as before`() {
        val t = transformer()
        t.au(sample(idr, rpu), 0, p81)
        t.onRelease()
        assertEquals(
            "DV_CM40: closed: 1 RPUs upgraded, 0 kept (CM v4.0 already, or no display management data), " +
                "0 refused by the RPU check, 0 failed in the library",
            closedLine()
        )
    }
}
