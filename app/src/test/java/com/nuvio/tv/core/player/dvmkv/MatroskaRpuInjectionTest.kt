package com.nuvio.tv.core.player.dvmkv

import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import com.nuvio.tv.core.player.DolbyVisionConversionConfig
import com.nuvio.tv.core.player.DolbyVisionMatroskaTransformer
import com.nuvio.tv.core.player.AuInput
import com.nuvio.tv.core.player.AuRpu
import com.nuvio.tv.core.player.DolbyVisionStatsSession
import com.nuvio.tv.core.player.DoviRpuBuilder
import com.nuvio.tv.core.player.DvRpuSource
import com.nuvio.tv.core.player.DvTrackFacts
import com.nuvio.tv.core.player.StaticTrackRpus
import com.nuvio.tv.core.player.TrackRpus
import com.nuvio.tv.core.player.DvSignallingDecision
import com.nuvio.tv.core.player.HevcColourFixtures
import com.nuvio.tv.core.player.FakeHdr10PlusNative
import com.nuvio.tv.core.player.FakePlaybackManifestNative
import com.nuvio.tv.core.player.FetchedManifest
import com.nuvio.tv.core.player.Hdr10PlusDvRpuSource
import com.nuvio.tv.core.player.ManifestSourceIdentity
import com.nuvio.tv.core.player.ShotListDvRpuSource
import com.nuvio.tv.core.player.ShotListManifests
import com.nuvio.tv.core.player.Static81DvRpuSource
import com.nuvio.tv.core.player.bytes
import com.nuvio.tv.core.player.fakeHdr10PlusPayload
import com.nuvio.tv.core.player.fakeHdr10PlusSei
import com.nuvio.tv.core.player.fakeShotOf
import com.nuvio.tv.core.player.rpuOf
import com.nuvio.tv.core.player.DvRpuSources
import com.nuvio.tv.core.player.DoviRpuGuard
import com.nuvio.tv.core.player.DvCmV40Look
import com.nuvio.tv.core.player.DvCmV40Upgrade
import com.nuvio.tv.core.player.upgradedOf
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The RPU injection of ROADMAP DV2.7 through the vendored Matroska extractor: a converted track's AUs
 * come out as the native track's AUs with one RPU NAL appended, and `scene_refresh_flag` follows
 * `docs/dv-conversion/DESIGN.md` 2.2 across starts, seeks and laced blocks.
 */
class MatroskaRpuInjectionTest {

    /** The JVM stub SparseArray keeps nothing; the extractor needs one that does to reach a Cluster. */
    private class MapSparseArray<E> : SparseArray<E>() {
        private val map = sortedMapOf<Int, E>()
        override fun get(key: Int): E? = map[key]
        override fun put(key: Int, value: E) {
            map[key] = value
        }
        override fun size(): Int = map.size
        override fun valueAt(index: Int): E = map.values.elementAt(index)
    }

    private class LiveExtractor(transformer: MatroskaExtractor.DolbyVisionSampleTransformer?) :
        MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, FLAG_EMIT_RAW_SUBTITLE_DATA, transformer) {
        var track: Track? = null
        /** Tracks behind the Clusters are read again at the file's end, which builds a new Track. */
        var firstTrack: Track? = null

        init {
            MatroskaExtractor::class.java.getDeclaredField("tracks")
                .apply { isAccessible = true }
                .set(this, MapSparseArray<Any>())
        }

        override fun endMasterElement(id: Int) {
            val current = if (id == TRACK_ENTRY) getCurrentTrack(id) else null
            super.endMasterElement(id)
            if (firstTrack == null) firstTrack = current
            if (current != null) track = current
        }
    }

    /** Collects each sample's bytes as the extractor commits it. */
    private class SampleCollector : TrackOutput {
        private val pending = ByteArrayOutputStream()
        val samples = mutableListOf<ByteArray>()
        val timesUs = mutableListOf<Long>()
        var format: Format? = null

        override fun format(format: Format) {
            this.format = format
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val buffer = ByteArray(length)
            val read = input.read(buffer, 0, length)
            if (read == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
            pending.write(buffer, 0, read)
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buffer = ByteArray(length)
            data.readBytes(buffer, 0, length)
            pending.write(buffer)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val bytes = pending.toByteArray()
            samples += bytes.copyOfRange(0, size)
            pending.reset()
            pending.write(bytes, size, bytes.size - size)
            timesUs += timeUs
        }
    }

    private val refreshRpu = byteArrayOf(0x7C, 0x01, 0x11, 0x22, 0x33, 0x44)
    private val plainRpu = byteArrayOf(0x7C, 0x01, 0x55, 0x66, 0x77)
    private val readySource = DvRpuSource { _, _ -> DvRpuSource.Prepared.Ready(StaticTrackRpus(DoviRpuBuilder.ShotRpu(refreshRpu, plainRpu)), "test") }

    private val idr = byteArrayOf(0x26, 0x01, 0xAF.toByte(), 0x10)
    private val trail = byteArrayOf(0x02, 0x01, 0xD0.toByte(), 0x21)
    private val sei = byteArrayOf(0x4E, 0x01, 0x89.toByte(), 0x08, 0x7C, 0x01)

    private val hlgColour = colour(uint(0x55BB, 9), uint(0x55BA, 18), uint(0x55B1, 9), uint(0x55B9, 1))
    private val pqColour = colour(uint(0x55BB, 9), uint(0x55BA, 16), uint(0x55B1, 9), uint(0x55B9, 1))

    /** Two Clusters of three AUs each, B-frame free: AU i is at 40 ms * i. */
    private val clusters = listOf(
        cluster(0, block(0, keyframe = true, sei, idr), block(40, keyframe = false, trail), block(80, keyframe = false, trail)),
        cluster(120, block(0, keyframe = true, idr), block(40, keyframe = false, trail), block(80, keyframe = false, sei, trail)),
    )

    @Test
    fun `a converted HLG track is the native track with one RPU per AU and scene refresh on frame 0 only`() {
        val native = readFile(file(hlgColour), transformer = null)
        val converted = readFile(file(hlgColour), transformer())
        assertEquals(MimeTypes.VIDEO_H265, native.format!!.sampleMimeType)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, converted.format!!.sampleMimeType)
        assertEquals(6, native.samples.size)
        assertEquals(native.timesUs, converted.timesUs)
        for (i in native.samples.indices) {
            val rpu = if (i == 0) refreshRpu else plainRpu
            assertArrayEquals("AU $i", native.samples[i] + annexB(rpu), converted.samples[i])
        }
    }

    @Test
    fun `with the switch the first AU of every start carries scene refresh too`() {
        val converted = readFile(file(hlgColour), transformer(refreshEveryStart = true))
        // From the start the first AU of the generation is frame 0; nothing else changes.
        assertEquals(listOf(true, false, false, false, false, false), refreshFlags(converted.samples))
    }

    @Test
    fun `a seek to a later Cluster carries 0 by default and 1 with the switch`() {
        for ((switch, expected) in listOf(false to listOf(false, false, false), true to listOf(true, false, false))) {
            val file = file(hlgColour)
            val extractor = LiveExtractor(transformer(refreshEveryStart = switch))
            val collector = SampleCollector()
            init(extractor, collector)
            readFrom(extractor, file, 0)
            assertEquals(6, collector.samples.size)
            collector.samples.clear()
            extractor.seek(clusterPosition(file, 1).toLong(), 120_000)
            readFrom(extractor, file, clusterPosition(file, 1))
            assertEquals("switch $switch", expected, refreshFlags(collector.samples))
        }
    }

    @Test
    fun `a seek back to the first Cluster reads frame 0 with scene refresh again`() {
        val file = file(hlgColour)
        val extractor = LiveExtractor(transformer())
        val collector = SampleCollector()
        init(extractor, collector)
        readFrom(extractor, file, 0)
        collector.samples.clear()
        extractor.seek(clusterPosition(file, 1).toLong(), 120_000)
        readFrom(extractor, file, clusterPosition(file, 1))
        collector.samples.clear()
        extractor.seek(clusterPosition(file, 0).toLong(), 0)
        readFrom(extractor, file, clusterPosition(file, 0))
        assertEquals(listOf(true, false, false, false, false, false), refreshFlags(collector.samples))
    }

    @Test
    fun `a start at a later Cluster carries no scene refresh, and frame 0 is unknown after it`() {
        val file = file(hlgColour)
        val extractor = LiveExtractor(transformer())
        val collector = SampleCollector()
        init(extractor, collector)
        // The header up to the first Cluster, then a resume position, as Media3 seeks after the SeekMap.
        readFrom(extractor, file, 0, end = clusterPosition(file, 0))
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, collector.format!!.sampleMimeType)
        assertTrue(collector.samples.isEmpty())
        extractor.seek(clusterPosition(file, 1).toLong(), 120_000)
        readFrom(extractor, file, clusterPosition(file, 1))
        assertEquals(listOf(false, false, false), refreshFlags(collector.samples))
        // The extractor never read from the start up to a Cluster, so it cannot tell the first one: the
        // flag is not guessed. The DV2.8 dump shows this; DESIGN.md 2.2 records it.
        collector.samples.clear()
        extractor.seek(clusterPosition(file, 0).toLong(), 0)
        readFrom(extractor, file, clusterPosition(file, 0))
        assertEquals(List(6) { false }, refreshFlags(collector.samples))
    }

    @Test
    fun `Media3's opening seek to 0 still finds frame 0`() {
        val file = file(hlgColour)
        val extractor = LiveExtractor(transformer())
        val collector = SampleCollector()
        init(extractor, collector)
        extractor.seek(0, 0)
        readFrom(extractor, file, 0)
        assertEquals(listOf(true, false, false, false, false, false), refreshFlags(collector.samples))
    }

    @Test
    fun `Tracks behind the Clusters are read first and the same samples come out`() {
        val inFront = readFile(file(hlgColour), transformer = null)
        val file = mkvTracksLast(trackEntry("hlg_tagged", hlgColour), *clusters.toTypedArray())
        val extractor = LiveExtractor(null)
        val collector = SampleCollector()
        init(extractor, collector)
        val seeks = readFollowingSeeks(extractor, file)
        assertEquals(listOf(tracksPosition(file), clusterPosition(file, 0) + CLUSTER_HEADER_BYTES), seeks)
        assertEquals(MimeTypes.VIDEO_H265, collector.format!!.sampleMimeType)
        assertSamplesEqual(inFront.samples, collector.samples)
        assertEquals(inFront.timesUs, collector.timesUs)
    }

    @Test
    fun `behind the Clusters Tracks leave frame 0 on the first Cluster`() {
        val file = mkvTracksLast(trackEntry("hlg_tagged", hlgColour), *clusters.toTypedArray())
        val extractor = LiveExtractor(transformer())
        val collector = SampleCollector()
        init(extractor, collector)
        readFollowingSeeks(extractor, file)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, collector.format!!.sampleMimeType)
        assertEquals(listOf(true, false, false, false, false, false), refreshFlags(collector.samples))
        val position = MatroskaExtractor.Track::class.java.getDeclaredField("dvFirstAuClusterPosition")
            .apply { isAccessible = true }
        assertEquals(clusterPosition(file, 0) + CLUSTER_HEADER_BYTES, position.getLong(extractor.firstTrack))
    }

    @Test
    fun `behind the Clusters Tracks read again at the end keep frame 0 for a seek back`() {
        val file = mkvTracksLast(trackEntry("hlg_tagged", hlgColour), *clusters.toTypedArray())
        val extractor = LiveExtractor(transformer())
        val collector = SampleCollector()
        init(extractor, collector)
        readFollowingSeeks(extractor, file)
        assertTrue(extractor.track !== extractor.firstTrack)
        collector.samples.clear()
        extractor.seek(clusterPosition(file, 1).toLong(), 120_000)
        readFrom(extractor, file, clusterPosition(file, 1))
        collector.samples.clear()
        extractor.seek(clusterPosition(file, 0).toLong(), 0)
        readFrom(extractor, file, clusterPosition(file, 0))
        assertEquals(listOf(true, false, false, false, false, false), refreshFlags(collector.samples))
    }

    @Test
    fun `in a laced first block only the first frame carries scene refresh`() {
        // Fixed-size lacing (flags bit 0x04): two frames of equal size in one SimpleBlock.
        val laced = element(
            0xA3,
            byteArrayOf(0x81.toByte(), 0, 0, (0x80 or 0x04).toByte(), 1),
            lengthPrefixed(idr),
            lengthPrefixed(trail)
        )
        val file = mkv(trackEntry("hlg_tagged", hlgColour), cluster(0, laced, block(80, keyframe = false, trail)))
        val native = readFile(file, transformer = null)
        val converted = readFile(file, transformer())
        assertEquals(3, converted.samples.size)
        assertEquals(listOf(true, false, false), refreshFlags(converted.samples))
        for (i in native.samples.indices) {
            assertArrayEquals("AU $i", native.samples[i] + annexB(if (i == 0) refreshRpu else plainRpu), converted.samples[i])
        }
    }

    @Test
    fun `each AU reaches the source with its raw ticks, its block's lace count and its decode index`() {
        // TimestampScale 11 111 ns (about 1/90 000 s): microseconds round, ticks must not.
        // Decode order I0 P3 B1 B2, then a laced block of two frames, then a B-picture with a negative
        // offset from the next Cluster.
        val laced = element(
            0xA3,
            byteArrayOf(0x81.toByte(), (14_400 ushr 8).toByte(), 14_400.toByte(), 0x04, 1),
            lengthPrefixed(trail),
            lengthPrefixed(trail)
        )
        val file = mkv(
            trackEntry("hlg_tagged", hlgColour),
            cluster(1_000, block(0, keyframe = true, idr), block(10_800, keyframe = false, trail), block(3_600, keyframe = false, trail), block(7_200, keyframe = false, trail), laced),
            cluster(20_000, block(-3, keyframe = false, trail)),
            timecodeScaleNs = 11_111,
        )
        val rpus = RecordingRpus()
        val read = readFile(file, transformer(source = rpus.source()))
        assertEquals(listOf(1_000L, 11_800L, 4_600L, 8_200L, 15_400L, 15_400L, 19_997L), rpus.inputs.map { it.ticks })
        assertEquals(listOf(1, 1, 1, 1, 2, 2, 1), rpus.inputs.map { it.laceCount })
        assertEquals((0L..6L).toList(), rpus.inputs.map { it.decodeIndex })
        assertEquals(read.timesUs, rpus.inputs.map { it.timeUs })
    }

    @Test
    fun `the decode index starts again at every seek`() {
        val file = file(hlgColour)
        val rpus = RecordingRpus()
        val extractor = LiveExtractor(transformer(source = rpus.source()))
        init(extractor, SampleCollector())
        readFrom(extractor, file, 0)
        extractor.seek(clusterPosition(file, 1).toLong(), 120_000)
        readFrom(extractor, file, clusterPosition(file, 1))
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L, 5L, 0L, 1L, 2L), rpus.inputs.map { it.decodeIndex })
        assertEquals(listOf(0L, 40L, 80L, 120L, 160L, 200L, 120L, 160L, 200L), rpus.inputs.map { it.ticks })
    }

    @Test
    fun `a rejection on a future reference refreshes the first fallback picture presented, not only the rejected AU`() {
        // Decode order I0 P4 B2 B1 B3 | P8 B6 B5 B7 P12 at 40 ms a frame; the manifest is rejected on P8,
        // which is decoded before B6, B5 and B7 but presented after them. B5 is the first fallback
        // picture on screen, so it must carry the scene refresh.
        val file = mkv(
            trackEntry("hlg_tagged", hlgColour),
            cluster(
                0,
                block(0, keyframe = true, idr), block(160, keyframe = false, trail), block(80, keyframe = false, trail),
                block(40, keyframe = false, trail), block(120, keyframe = false, trail), block(320, keyframe = false, trail),
                block(240, keyframe = false, trail), block(200, keyframe = false, trail), block(280, keyframe = false, trail),
                block(480, keyframe = false, trail),
            ),
        )
        val rpus = RecordingRpus(switchAt = 5)
        val read = readFile(file, transformer(source = rpus.source()))
        val flags = refreshFlags(read.samples)
        val firstFallbackOnScreen = (5 until read.timesUs.size).minBy { read.timesUs[it] }
        assertEquals(200_000L, read.timesUs[firstFallbackOnScreen])
        assertTrue("B5 carries the refresh", flags[firstFallbackOnScreen])
        // Frame 0; the rejected AU; each later AU presented before every fallback AU so far; nothing else.
        assertEquals(listOf(true, false, false, false, false, true, true, true, false, false), flags)
    }

        @Test
    fun `frame 0 carries scene refresh when the first Cluster holds no AU of the track`() {
        // A TS capture remuxed to MKV: the first Cluster holds only audio, the first IDR opens the second.
        val audio = element(
            TRACK_ENTRY,
            uint(0xD7, 2),
            uint(0x83, 2),
            element(0x86, "A_PCM/INT/LIT".toByteArray()),
            element(0xE1, uint(0x9F, 2), float(0xB5, 48_000f), uint(0x6264, 16))
        )
        val audioBlock = element(0xA3, byteArrayOf(0x82.toByte(), 0, 0, 0x80.toByte()), ByteArray(16) { 0x11 })
        val file = mkvTracks(
            listOf(trackEntry("hlg_tagged", hlgColour), audio),
            cluster(0, audioBlock),
            cluster(10, block(0, keyframe = true, sei, idr), block(40, keyframe = false, trail)),
            cluster(90, block(0, keyframe = true, idr)),
        )
        val extractor = LiveExtractor(transformer())
        val collector = SampleCollector()
        init(extractor, collector)
        readFrom(extractor, file, 0)
        assertEquals(listOf(true, false, false), refreshFlags(collector.samples))
        // A seek back to the start: the audio-only Cluster again, then frame 0.
        collector.samples.clear()
        extractor.seek(clusterPosition(file, 0).toLong(), 0)
        readFrom(extractor, file, clusterPosition(file, 0))
        assertEquals(listOf(true, false, false), refreshFlags(collector.samples))
    }

    @Test
    fun `an RPU that does not fit the track's NAL length field keeps the track native`() {
        val long = DvRpuSource { _, _ -> DvRpuSource.Prepared.Ready(StaticTrackRpus(DoviRpuBuilder.ShotRpu(ByteArray(416), ByteArray(417))), "test") }
        val transformer = transformer(source = long)
        val convert = DvSignallingDecision.Convert(
            DvSignallingDecision.Target.PROFILE_8_4,
            9,
            "dvhe.08.09",
            androidx.media3.common.ColorInfo.Builder().build(),
            emptyList(),
        )
        assertEquals(
            DvSignallingDecision.Native("no RPU: 416 bytes do not fit a 1-byte NAL length"),
            transformer.prepareDolbyVisionConversion(1, convert, 1, DvTrackFacts.NONE)
        )
        assertEquals(convert, transformer.prepareDolbyVisionConversion(1, convert, 2, DvTrackFacts.NONE))
        assertEquals(convert, transformer.prepareDolbyVisionConversion(1, convert, 4, DvTrackFacts.NONE))
    }

    @Test
    fun `an AU that already carries an RPU leaves with exactly one`() {
        val stray = byteArrayOf(0x7C, 0x01, 0x99.toByte())
        val file = mkv(trackEntry("hlg_tagged", hlgColour), cluster(0, block(0, keyframe = true, idr, stray)))
        val converted = readFile(file, transformer())
        assertArrayEquals(annexB(idr) + annexB(refreshRpu), converted.samples.single())
    }

    @Test
    fun `a PQ track without HDR10+ plays native with the real sources, its samples untouched`() {
        // DV3.1: 8.1 comes only from HDR10+ (MatroskaHdr10PlusTest); static HDR10 is DV3.3.
        val sources = com.nuvio.tv.core.player.DvRpuSources(
            com.nuvio.tv.core.player.StaticDvRpuSource(),
            com.nuvio.tv.core.player.Hdr10PlusDvRpuSource(),
        )
        val native = readFile(file(pqColour), transformer = null)
        val out = readFile(file(pqColour), transformer(source = sources))
        assertEquals(MimeTypes.VIDEO_H265, out.format!!.sampleMimeType)
        assertEquals(
            DvSignallingDecision.Native("no RPU: no HDR10+ SEI in the hvcC or the first AU (static HDR10 is DV3.3)"),
            out.track!!.dolbyVisionSignalling
        )
        assertFalse(out.track!!.isDolbyVisionConverted)
        assertSamplesEqual(native.samples, out.samples)
    }

    @Test
    fun `without the RPU library an HLG track plays native`() {
        // The JVM has no libnuvio_rpu.so: the real static source cannot write the 8.4 RPU.
        val out = readFile(file(hlgColour), transformer(source = com.nuvio.tv.core.player.StaticDvRpuSource()))
        assertEquals(MimeTypes.VIDEO_H265, out.format!!.sampleMimeType)
        assertEquals(
            DvSignallingDecision.Native("no RPU: static84L1 failed: UNAVAILABLE"),
            out.track!!.dolbyVisionSignalling
        )
        assertNull(out.stats.getConvertedTrackTarget())
        assertSamplesEqual(readFile(file(hlgColour), transformer = null).samples, out.samples)
    }

    @Test
    fun `with conversion off an HLG track is untouched`() {
        val native = readFile(file(hlgColour), transformer = null)
        val off = readFile(file(hlgColour), transformer(convert = false))
        assertEquals(MimeTypes.VIDEO_H265, off.format!!.sampleMimeType)
        assertFalse(off.track!!.requiresDolbyVisionTransform)
        assertSamplesEqual(native.samples, off.samples)
    }

    @Test
    fun `a track that carries Dolby Vision gets no injected RPU`() {
        // dvcC: version 1.0, profile 8, level 6, RPU and BL present, compatibility id 1.
        val dvcC = byteArrayOf(1, 0, 0x10, 0x35, 0x10) + ByteArray(19)
        val mapping = element(0x41E4, uint(0x41E7, 0x64766343L), element(0x41ED, dvcC))
        val file = mkv(trackEntry("pq", pqColour, mapping), *clusters.toTypedArray())
        val native = readFile(file, transformer = null)
        val out = readFile(file, transformer())
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, out.format!!.sampleMimeType)
        assertNull(out.track!!.dolbyVisionSignalling)
        assertSamplesEqual(native.samples, out.samples)
    }

    @Test
    fun `the HDR10+ strip mode keeps the injected RPU`() {
        val transformer = DolbyVisionMatroskaTransformer(
            DolbyVisionConversionConfig(active = false, convertNonDolbyVision = true, stats = DolbyVisionStatsSession()),
            stripHdr10PlusSei = true,
            rpuSource = readySource,
            refreshEveryStart = false,
        )
        val native = readFile(file(hlgColour), transformer = null)
        val out = readFile(file(hlgColour), transformer)
        for (i in native.samples.indices) {
            assertArrayEquals("AU $i", native.samples[i] + annexB(if (i == 0) refreshRpu else plainRpu), out.samples[i])
        }
    }

    @Test
    fun `an HLG track reads no static SEI and is prepared once`() {
        var prepares = 0
        val counting = DvRpuSource { target, facts ->
            prepares++
            readySource.prepare(target, facts)
        }
        val static = com.nuvio.tv.core.player.fakeStaticSei()
        val file = mkv(trackEntry("hlg_tagged", hlgColour), cluster(0, block(0, keyframe = true, static, idr), block(40, keyframe = false, trail)))
        val native = readFile(file, transformer = null)
        val out = readFile(file, transformer(source = counting))
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, out.format!!.sampleMimeType)
        assertEquals(1, prepares)
        for (i in native.samples.indices) {
            assertArrayEquals("AU $i", native.samples[i] + annexB(if (i == 0) refreshRpu else plainRpu), out.samples[i])
        }
    }

    @Test
    fun `the RPU source gets the track's CodecPrivate, dimensions and TimestampScale for a manifest`() {
        var seen: DvTrackFacts? = null
        val capturing = DvRpuSource { target, facts ->
            seen = facts
            readySource.prepare(target, facts)
        }
        readFile(mkv(trackEntry("hlg_tagged", hlgColour), *clusters.toTypedArray(), timecodeScaleNs = 11_111), transformer(source = capturing))
        val identity = seen!!.identity!!
        assertArrayEquals(HevcColourFixtures.hvcCOf("hlg_tagged"), identity.codecPrivate)
        assertEquals(1920, identity.width)
        assertEquals(1080, identity.height)
        assertEquals(11_111L, identity.timestampScaleNs)
    }

    @Test
    fun `with Tracks before Info the RPU source is asked again once Info gives the TimestampScale`() {
        val seen = mutableListOf<DvTrackFacts>()
        val capturing = DvRpuSource { target, facts ->
            seen += facts
            readySource.prepare(target, facts)
        }
        val header = element(0x1A45DFA3, element(0x4282, "matroska".toByteArray()), uint(0x4287, 4), uint(0x4285, 2))
        val tracks = element(0x1654AE6B, trackEntry("hlg_tagged", hlgColour))
        val info = element(0x1549A966, uint(0x2AD7B1, 11_111))
        val file = header + element(0x18538067, tracks, info, *clusters.toTypedArray())
        val out = readFile(file, transformer(source = capturing))
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, out.format!!.sampleMimeType)
        assertEquals(11_111L, seen.last().identity?.timestampScaleNs)
    }

    @Test
    fun `with a shot list the AUs carry the manifest's RPUs until the matcher rejects a different encode`() {
        val native = FakePlaybackManifestNative()
        val l1 = DoviRpuBuilder.L1(10, 11, 12)
        native.verdicts += listOf(
            DoviRpuBuilder.Outcome.Ok(DoviRpuBuilder.AuVerdict.Inject(l1, true, 0, DoviRpuBuilder.QualityClass.FULL)),
            DoviRpuBuilder.Outcome.Ok(DoviRpuBuilder.AuVerdict.Inject(l1, false, 0, DoviRpuBuilder.QualityClass.FULL)),
            DoviRpuBuilder.Outcome.Ok(DoviRpuBuilder.AuVerdict.Rejected(DoviRpuBuilder.RejectReason.SIZE, 2)),
        )
        val identity = ManifestSourceIdentity(1, ByteArray(32), ByteArray(32))
        val pending = ShotListManifests.Pending(CompletableFuture.completedFuture(FetchedManifest(identity, "{}".toByteArray())), 0)
        val source = ShotListDvRpuSource(readySource, DoviRpuBuilder.HlgComposer.BT2100, pending, native)
        val native0 = readFile(file(hlgColour), transformer = null)
        val out = readFile(file(hlgColour), transformer(source = source))
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, out.format!!.sampleMimeType)
        val shot = rpuOf(l1)
        assertArrayEquals("AU 0", native0.samples[0] + annexB(shot.bytes(true)), out.samples[0])
        assertArrayEquals("AU 1", native0.samples[1] + annexB(shot.bytes(false)), out.samples[1])
        assertArrayEquals("AU 2, the rejected one: the fallback with a switch refresh", native0.samples[2] + annexB(refreshRpu), out.samples[2])
        for (i in 3 until native0.samples.size) {
            assertArrayEquals("AU $i", native0.samples[i] + annexB(plainRpu), out.samples[i])
        }
        val nexts = native.calls.filter { it.startsWith("next") }
        assertEquals(listOf(0L, 40L, 80L), nexts.map { it.split(' ')[2].toLong() })
    }

    // DV4.10: the HDR10 → 8.1 manifest fixture (Hdr10ManifestFixture) through the real extractor.

    @Test
    fun `an HDR10 track with a playback manifest carries mkvdovi's 8_1 RPU in every AU`() {
        val native = nativeHdr10()
        val read = Hdr10Read()
        val out = read.collector
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, out.format!!.sampleMimeType)
        assertEquals(48, out.samples.size)
        assertEquals(native.timesUs, out.timesUs)
        for (i in out.samples.indices) {
            assertArrayEquals("AU $i", native.samples[i] + annexB(mkvdoviRpu(out.timesUs[i])), out.samples[i])
        }
        // The trace passes only the manifest's own values: the player computes mkvdovi's identity.
        val text = Hdr10ManifestFixture.manifestText
        assertTrue(read.trace.lookupKeys.isNotEmpty() && read.trace.lookupKeys.all { "\"lookup_key\":\"$it\"" in text })
        assertTrue(read.trace.codecPrivateDigests.isNotEmpty() && read.trace.codecPrivateDigests.all { "\"codec_private_sha256\":\"$it\"" in text })
        // The hvcC has no static SEI and the first AU has: prepared at track init, then again from that AU (DV3.4).
        assertEquals(2, read.trace.calls.count { it == "parse" })
        assertEquals("the first session's handles are released", setOf(4L, 5L, 6L), read.trace.live)
        assertEquals(listOf(DoviRpuBuilder.L1(0, 1229, 3079), DoviRpuBuilder.L1(0, 2672, 3079)), read.static.rendered)
        assertTrue("no HDR10+ builder", read.hdr10Plus.created.isEmpty())
        read.releaseAll()
    }

    @Test
    fun `a rejection hands an HDR10 track over to its static 8_1 RPU`() {
        val native = nativeHdr10()
        val read = Hdr10Read(seiStatic = false, rejectAt = 24)
        val out = read.collector
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, out.format!!.sampleMimeType)
        assertEquals("without the static SEI scan the track is prepared once", 1, read.trace.calls.count { it == "parse" })
        val static = DoviRpuBuilder.L1(0, 1229, 3079)
        assertEquals(listOf(static), read.static.rendered)
        for (i in 0 until 24) {
            assertArrayEquals("AU $i", native.samples[i] + annexB(mkvdoviRpu(out.timesUs[i])), out.samples[i])
        }
        // AU 24 is a CRA without leading pictures, so only it takes the switch's refresh (DESIGN.md 2.2).
        assertArrayEquals("AU 24", native.samples[24] + annexB(fakeShotOf(static).bytes(true)), out.samples[24])
        for (i in 25 until out.samples.size) {
            assertArrayEquals("AU $i", native.samples[i] + annexB(fakeShotOf(static).bytes(false)), out.samples[i])
        }
        assertTrue(read.pending.dropped)
        assertEquals("the matcher is not asked after the rejection", 25, read.trace.calls.count { it.startsWith("next") })
        read.releaseAll()
    }

    @Test
    fun `an HDR10 track without a manifest keeps its native Format and samples`() {
        val native = nativeHdr10()
        val read = Hdr10Read(fetched = null)
        assertEquals(native.format, read.collector.format)
        assertEquals(MimeTypes.VIDEO_H265, read.collector.format!!.sampleMimeType)
        assertEquals(
            DvSignallingDecision.Native("no RPU: no HDR10+ SEI in the hvcC or the first AU (static HDR10 is DV3.3)"),
            read.extractor.track!!.dolbyVisionSignalling
        )
        assertFalse(read.extractor.track!!.isDolbyVisionConverted)
        assertSamplesEqual(native.samples, read.collector.samples)
        assertTrue("no static RPU", read.static.created.isEmpty())
        assertTrue(read.trace.calls.isEmpty())
        read.releaseAll()
    }

    @Test
    fun `an HDR10 track whose Tracks come before Info stays native without waiting for a manifest`() {
        val unasked = object : Future<FetchedManifest?> by CompletableFuture() {
            override fun get(timeout: Long, unit: TimeUnit): FetchedManifest? = error("the manifest was awaited")
        }
        val header = element(0x1A45DFA3, element(0x4282, "matroska".toByteArray()), uint(0x4287, 4), uint(0x4285, 2))
        val tracks = element(0x1654AE6B, trackEntry("pq", pqColour))
        val info = element(0x1549A966, uint(0x2AD7B1, 1_000_000))
        val read = Hdr10Read(file = header + element(0x18538067, tracks, info, *clusters.toTypedArray()), future = unasked)
        assertEquals(MimeTypes.VIDEO_H265, read.collector.format!!.sampleMimeType)
        assertEquals(6, read.collector.samples.size)
        assertTrue(read.trace.calls.isEmpty())
        assertTrue(read.static.created.isEmpty())
        read.releaseAll()
    }

    @Test
    fun `an HDR10+ track with its payload only in the first AU still converts from it`() {
        val file = mkv(
            trackEntry("pq", pqColour),
            cluster(0, block(0, keyframe = true, fakeHdr10PlusSei(fakeHdr10PlusPayload(1)), idr), block(40, keyframe = false, trail)),
        )
        val native = readFile(file, transformer = null)
        val read = Hdr10Read(fetched = null, file = file)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, read.collector.format!!.sampleMimeType)
        val shot = fakeShotOf(DoviRpuBuilder.L1(0, 1001, 3079))
        assertArrayEquals(native.samples[0] + annexB(shot.bytes(true)), read.collector.samples[0])
        assertArrayEquals(native.samples[1] + annexB(shot.bytes(false)), read.collector.samples[1])
        assertEquals(1, read.hdr10Plus.created.size)
        assertTrue("no static RPU", read.static.created.isEmpty())
        assertTrue("no manifest to open", read.trace.calls.isEmpty())
        read.releaseAll()
    }

    // DV8.6: a Dolby Vision track's own RPUs take the look of the file's playback manifest.

    @Test
    fun `a Profile 8_1 track's RPUs take the look of each AU's manifest shot`() {
        val read = LookRead(mkv(trackEntry("pq", pqColour, dvMapping(8, 1)), *dvClusters.toTypedArray()))
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, read.read.format!!.sampleMimeType)
        assertTrue(read.native.calls.toString(), read.native.calls.contains("checkTrack 1 1920x1080 1/1000"))
        assertDvSamplesHaveTheirShots(read.read.samples)
        val nexts = read.native.calls.filter { it.startsWith("next") }
        assertEquals(listOf(0L, 40L, 80L, 120L, 160L, 200L), nexts.map { it.split(' ')[2].toLong() })
        read.release()
    }

    @Test
    fun `a Profile 8_1 track whose Tracks come before Info takes the look once Info gives the TimestampScale`() {
        val header = element(0x1A45DFA3, element(0x4282, "matroska".toByteArray()), uint(0x4287, 4), uint(0x4285, 2))
        val tracks = element(0x1654AE6B, trackEntry("pq", pqColour, dvMapping(8, 1)))
        val info = element(0x1549A966, uint(0x2AD7B1, 11_111))
        val read = LookRead(header + element(0x18538067, tracks, info, *dvClusters.toTypedArray()))
        assertEquals("one session, opened with the TimestampScale", 1, read.native.calls.count { it == "parse" })
        assertTrue(read.native.calls.toString(), read.native.calls.contains("checkTrack 1 1920x1080 11111/1000000000"))
        assertDvSamplesHaveTheirShots(read.read.samples)
        read.release()
    }

    @Test
    fun `Profile 5, 8_2 and 8_4 tracks open no look session and keep the plain upgrade`() {
        for (mapping in listOf(dvMapping(5, 0), dvMapping(8, 2), dvMapping(8, 4))) {
            val read = LookRead(mkv(trackEntry("pq", pqColour, mapping), *dvClusters.toTypedArray()))
            assertTrue(read.native.calls.toString(), read.native.calls.isEmpty())
            assertTrue(read.read.track!!.requiresDolbyVisionTransform)
            for ((i, sample) in read.read.samples.withIndex()) {
                assertTrue("AU $i", sample.endsWith(annexB(upgradedOf(dvRpu, 0, dvRpu.size))))
            }
            read.release()
        }
    }

    @Test
    fun `a plain HEVC track on the transform path of the HDR10+ strip opens no look session`() {
        val native = readFile(file(pqColour), transformer = null)
        val read = LookRead(file(pqColour), stripHdr10PlusSei = true)
        assertTrue(read.read.track!!.requiresDolbyVisionTransform)
        assertTrue(read.native.calls.toString(), read.native.calls.isEmpty())
        assertSamplesEqual(native.samples, read.read.samples)
        read.release()
    }

    @Test
    fun `a converted HLG track takes its manifest through its RPU source and opens no look session`() {
        val sourceNative = FakePlaybackManifestNative()
        val identity = ManifestSourceIdentity(1, ByteArray(32), ByteArray(32))
        val pending = ShotListManifests.Pending(CompletableFuture.completedFuture(FetchedManifest(identity, "{}".toByteArray())), 0)
        val source = ShotListDvRpuSource(readySource, DoviRpuBuilder.HlgComposer.BT2100, pending, sourceNative)
        val read = LookRead(file(hlgColour), convert = true, rpuSource = source)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, read.read.format!!.sampleMimeType)
        assertTrue(read.read.track!!.isDolbyVisionConverted)
        assertEquals(1, sourceNative.calls.count { it == "parse" })
        assertTrue(read.native.calls.toString(), read.native.calls.isEmpty())
        read.release()
    }

    @Test
    fun `a converted HDR10 track takes its manifest through its RPU source and opens no look session`() {
        val lookNative = FakePlaybackManifestNative()
        val lookPending = ShotListManifests.Pending(CompletableFuture.completedFuture(Hdr10ManifestFixture.fetched()), 0)
        val read = Hdr10Read(cmV40Upgrade = lookUpgrade(), cmV40Look = DvCmV40Look(lookPending, lookNative, applyLook = true, log = {}))
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, read.collector.format!!.sampleMimeType)
        assertTrue(read.trace.calls.contains("parse"))
        assertTrue(lookNative.calls.toString(), lookNative.calls.isEmpty())
        read.releaseAll()
    }

    private val dvRpu = byteArrayOf(0x7C, 0x01, 0x19, 0x08, 0x09)

    /** Two Clusters of three AUs each, every AU with its RPU: AU i is at 40 ms * i. */
    private val dvClusters = listOf(
        cluster(0, block(0, keyframe = true, idr, dvRpu), block(40, keyframe = false, trail, dvRpu), block(80, keyframe = false, trail, dvRpu)),
        cluster(120, block(0, keyframe = true, idr, dvRpu), block(40, keyframe = false, trail, dvRpu), block(80, keyframe = false, trail, dvRpu)),
    )

    /** A dvcC BlockAdditionMapping: version 1.0, [profile], level 6, RPU and BL present, [compatibilityId]. */
    private fun dvMapping(profile: Int, compatibilityId: Int): ByteArray {
        val bits = (profile shl 9) or (6 shl 3) or (1 shl 2) or 1
        val dvcC = byteArrayOf(1, 0, (bits ushr 8).toByte(), bits.toByte(), (compatibilityId shl 4).toByte()) + ByteArray(19)
        return element(0x41E4, uint(0x41E7, 0x64766343L), element(0x41ED, dvcC))
    }

    /** AU i of [dvClusters] with its RPU upgraded with the look of shot i / 3, as [LookRead]'s matcher gives it. */
    private fun assertDvSamplesHaveTheirShots(samples: List<ByteArray>) {
        assertEquals(6, samples.size)
        for (i in samples.indices) {
            val picture = if (i % 3 == 0) idr else trail
            val looked = upgradedOf(dvRpu, 0, dvRpu.size) + byteArrayOf(0x4C, (i / 3).toByte())
            assertArrayEquals("AU $i", annexB(picture, looked), samples[i])
        }
    }

    /** The CM v4.0 upgrade on a fake library, which marks an upgraded RPU with 0x40. */
    private fun lookUpgrade() = DvCmV40Upgrade(
        DvCmV40Upgrade.Options(),
        { nal, offset, length, _, _ -> DoviRpuBuilder.Outcome.Ok(upgradedOf(nal, offset, length)) },
        log = {},
        check = { _, _, _ -> DoviRpuGuard.Verdict.OK },
        sceneRefresh = { _, _, _ -> true },
    )

    /**
     * One read of [file] with the CM v4.0 upgrade and the look of a manifest on [native], whose matcher
     * gives every AU shot i / 3, i being the AU's place in decode order.
     */
    private inner class LookRead(
        file: ByteArray,
        convert: Boolean = false,
        rpuSource: DvRpuSource = readySource,
        stripHdr10PlusSei: Boolean = false,
        val native: FakePlaybackManifestNative = FakePlaybackManifestNative().apply { look = "auto" },
    ) {
        private val pending = ShotListManifests.Pending(
            CompletableFuture.completedFuture(FetchedManifest(ManifestSourceIdentity(1, ByteArray(32), ByteArray(32)), "{}".toByteArray())),
            0,
        )
        private val transformer = DolbyVisionMatroskaTransformer(
            DolbyVisionConversionConfig(active = false, convertNonDolbyVision = convert, stats = DolbyVisionStatsSession()),
            stripHdr10PlusSei = stripHdr10PlusSei,
            cmV40Upgrade = lookUpgrade(),
            rpuSource = rpuSource,
            refreshEveryStart = false,
            cmV40Look = DvCmV40Look(pending, native, applyLook = true, log = {}),
        )
        val read: Read

        init {
            for (i in 0 until 6) {
                native.verdicts += DoviRpuBuilder.Outcome.Ok(
                    DoviRpuBuilder.AuVerdict.Inject(DoviRpuBuilder.L1(1, 2, 3), i % 3 == 0, i / 3, DoviRpuBuilder.QualityClass.FULL)
                )
            }
            read = readFile(file, transformer)
        }

        /** Releases the transformer, as the extractor's release does: no manifest handle may stay. */
        fun release() {
            transformer.onRelease()
            assertTrue("manifest handles left: ${native.live}", native.live.isEmpty())
        }
    }

    /** The fixture read without a transformer: the native track. */
    private fun nativeHdr10(): SampleCollector {
        val extractor = LiveExtractor(null)
        val collector = SampleCollector()
        init(extractor, collector)
        readFollowingSeeks(extractor, Hdr10ManifestFixture.mkv)
        return collector
    }

    /** `mkvdovi`'s RPU NAL for the picture at [timeUs]. */
    private fun mkvdoviRpu(timeUs: Long) = Hdr10ManifestFixture.rpus[Hdr10ManifestFixture.rank(timeUs / 1000)]

    /**
     * One read of [file] as Media3 reads it, with the 8.1 shot list of DV4.10 on [TraceManifestNative]: the
     * HDR10+ source and the static 8.1 source each on their own [FakeHdr10PlusNative], the manifest from
     * [future].
     */
    private inner class Hdr10Read(
        fetched: FetchedManifest? = Hdr10ManifestFixture.fetched(),
        seiStatic: Boolean = true,
        rejectAt: Int = -1,
        file: ByteArray = Hdr10ManifestFixture.mkv,
        future: Future<FetchedManifest?> = CompletableFuture.completedFuture(fetched),
        cmV40Upgrade: DvCmV40Upgrade? = null,
        cmV40Look: DvCmV40Look? = null,
    ) {
        val trace = TraceManifestNative(rejectAt)
        val hdr10Plus = FakeHdr10PlusNative()
        val static = FakeHdr10PlusNative()
        val pending = ShotListManifests.Pending(future, 0)
        val extractor = LiveExtractor(
            DolbyVisionMatroskaTransformer(
                DolbyVisionConversionConfig(active = false, convertNonDolbyVision = true, stats = DolbyVisionStatsSession()),
                hdr10PlusEnabled = true,
                seiStaticEnabled = seiStatic,
                rpuSource = DvRpuSources(
                    readySource,
                    ShotListDvRpuSource(
                        Hdr10PlusDvRpuSource(native = hdr10Plus, seiStatic = seiStatic),
                        DoviRpuBuilder.HlgComposer.BT2100,
                        pending,
                        trace,
                        Static81DvRpuSource(static, seiStatic),
                    ),
                ),
                refreshEveryStart = false,
                cmV40Upgrade = cmV40Upgrade,
                cmV40Look = cmV40Look,
            )
        )
        val collector = SampleCollector()

        init {
            this@MatroskaRpuInjectionTest.init(extractor, collector)
            readFollowingSeeks(extractor, file)
        }

        /** Releases the extractor: no manifest handle and no builder may stay. */
        fun releaseAll() {
            extractor.release()
            assertTrue("manifest handles left: ${trace.live}", trace.live.isEmpty())
            assertEquals(static.created.size, static.released.size)
            assertEquals(hdr10Plus.created.size, hdr10Plus.released.size)
        }
    }

    /**
     * A source that records what the extractor passes for each AU, and marks the AU of decode position
     * [switchAt] (counted over the whole read) as a provider switch, as a rejected manifest does.
     */
    private inner class RecordingRpus(private val switchAt: Int = -1) : TrackRpus {
        val inputs = mutableListOf<AuInput>()
        override val first = DoviRpuBuilder.ShotRpu(refreshRpu, plainRpu)

        override fun next(sample: ByteArray, length: Int, nalUnitLengthFieldLength: Int, au: AuInput): AuRpu {
            val switch = inputs.size == switchAt
            inputs += au
            return AuRpu(first, sceneRefresh = false, providerSwitch = switch)
        }

        fun source() = DvRpuSource { _, _ -> DvRpuSource.Prepared.Ready(this, "recording") }
    }

    private class Read(val format: Format?, val samples: List<ByteArray>, val timesUs: List<Long>, val track: MatroskaExtractor.Track?, val stats: DolbyVisionStatsSession)

    private fun transformer(
        convert: Boolean = true,
        refreshEveryStart: Boolean = false,
        source: DvRpuSource = readySource,
    ) = DolbyVisionMatroskaTransformer(
        DolbyVisionConversionConfig(active = false, convertNonDolbyVision = convert, stats = DolbyVisionStatsSession()),
        rpuSource = source,
        refreshEveryStart = refreshEveryStart,
    )

    private fun readFile(file: ByteArray, transformer: DolbyVisionMatroskaTransformer?): Read {
        val extractor = LiveExtractor(transformer)
        val collector = SampleCollector()
        init(extractor, collector)
        readFrom(extractor, file, 0)
        val stats = transformer?.let { statsOf(it) } ?: DolbyVisionStatsSession()
        return Read(collector.format, collector.samples, collector.timesUs, extractor.track, stats)
    }

    private fun statsOf(transformer: DolbyVisionMatroskaTransformer): DolbyVisionStatsSession {
        val field = DolbyVisionMatroskaTransformer::class.java.getDeclaredField("config")
        field.isAccessible = true
        return (field.get(transformer) as DolbyVisionConversionConfig).stats
    }

    /** Track 1 (the video) goes to [collector], any other track to a sink. */
    private fun init(extractor: Extractor, collector: SampleCollector) {
        val output = mockk<ExtractorOutput>(relaxed = true)
        every { output.track(any(), any()) } answers { if (firstArg<Int>() == 1) collector else SampleCollector() }
        extractor.init(output)
    }

    /** Reads [file] from [start] to [end] (the end of the file by default) as one load. */
    private fun readFrom(extractor: Extractor, file: ByteArray, start: Int, end: Int = file.size) {
        var position = start
        val reader = object : DataReader {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= end) return C.RESULT_END_OF_INPUT
                val count = minOf(length, end - position)
                System.arraycopy(file, position, buffer, offset, count)
                position += count
                return count
            }
        }
        val input = DefaultExtractorInput(reader, start.toLong(), file.size.toLong())
        val holder = PositionHolder()
        repeat(500) {
            if (extractor.read(input, holder) == Extractor.RESULT_END_OF_INPUT) return
        }
        error("the extractor did not reach the end")
    }

    /**
     * Reads [file] from its start as Media3 does: each RESULT_SEEK opens a new input at the holder's
     * position, and extractor.seek() is not called. Returns the positions it was sent to.
     */
    private fun readFollowingSeeks(extractor: Extractor, file: ByteArray): List<Long> {
        val seeks = mutableListOf<Long>()
        val holder = PositionHolder()
        var input = inputAt(file, 0)
        repeat(500) {
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> return seeks
                Extractor.RESULT_SEEK -> {
                    seeks += holder.position
                    input = inputAt(file, holder.position.toInt())
                }
            }
        }
        error("the extractor did not reach the end")
    }

    private fun inputAt(file: ByteArray, start: Int): DefaultExtractorInput {
        var position = start
        val reader = object : DataReader {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= file.size) return C.RESULT_END_OF_INPUT
                val count = minOf(length, file.size - position)
                System.arraycopy(file, position, buffer, offset, count)
                position += count
                return count
            }
        }
        return DefaultExtractorInput(reader, start.toLong(), file.size.toLong())
    }

    /** Whether each sample's last NAL is the scene-refresh RPU (the injected NAL is always last). */
    private fun refreshFlags(samples: List<ByteArray>): List<Boolean> = samples.map { sample ->
        when {
            sample.endsWith(annexB(refreshRpu)) -> true
            sample.endsWith(annexB(plainRpu)) -> false
            else -> error("no injected RPU at the end of ${sample.toList()}")
        }
    }

    private fun assertSamplesEqual(expected: List<ByteArray>, actual: List<ByteArray>) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertArrayEquals("AU $i", expected[i], actual[i])
    }

    private fun ByteArray.endsWith(suffix: ByteArray): Boolean =
        size >= suffix.size && copyOfRange(size - suffix.size, size).contentEquals(suffix)

    private fun file(colour: ByteArray) = mkv(trackEntry("hlg_tagged".takeIf { colour === hlgColour } ?: "pq", colour), *clusters.toTypedArray())

    /** The byte offset of Cluster [index] in [file], the position a Media3 seek hands the extractor. */
    private fun clusterPosition(file: ByteArray, index: Int): Int {
        val id = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
        var found = -1
        for (i in 0..file.size - id.size) {
            if (file.copyOfRange(i, i + id.size).contentEquals(id) && ++found == index) return i
        }
        error("no Cluster $index")
    }

    private fun trackEntry(case: String, colour: ByteArray, vararg extra: ByteArray): ByteArray = element(
        TRACK_ENTRY,
        uint(0xD7, 1),
        uint(0x83, 1),
        element(0x86, "V_MPEGH/ISO/HEVC".toByteArray()),
        element(0x63A2, HevcColourFixtures.hvcCOf(case)),
        element(0xE0, uint(0xB0, 1920), uint(0xBA, 1080), colour),
        uint(0x23E383, 40_000_000L),
        *extra
    )

    private fun cluster(timecodeMs: Int, vararg blocks: ByteArray) = element(0x1F43B675, uint(0xE7, timecodeMs), *blocks)

    /** A SimpleBlock of track 1 at [relativeMs] from its Cluster. */
    private fun block(relativeMs: Int, keyframe: Boolean, vararg nals: ByteArray) = element(
        0xA3,
        byteArrayOf(0x81.toByte(), (relativeMs ushr 8).toByte(), relativeMs.toByte(), if (keyframe) 0x80.toByte() else 0),
        lengthPrefixed(*nals)
    )

    private fun lengthPrefixed(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            for (i in 3 downTo 0) out.write((nal.size ushr (8 * i)) and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    private fun annexB(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(nal)
        }
        return out.toByteArray()
    }

    private fun mkv(entry: ByteArray, vararg clusters: ByteArray, timecodeScaleNs: Int = 1_000_000): ByteArray =
        mkvTracks(listOf(entry), *clusters, timecodeScaleNs = timecodeScaleNs)

    private fun mkvTracks(entries: List<ByteArray>, vararg clusters: ByteArray, timecodeScaleNs: Int = 1_000_000): ByteArray {
        val header = element(
            0x1A45DFA3,
            element(0x4282, "matroska".toByteArray()),
            uint(0x4287, 4),
            uint(0x4285, 2)
        )
        val info = element(0x1549A966, uint(0x2AD7B1, timecodeScaleNs))
        val tracks = element(0x1654AE6B, *entries.toTypedArray())
        return header + element(0x18538067, info, tracks, *clusters)
    }

    /** A Segment of SeekHead, Info, the Clusters and then Tracks; only the SeekHead says where Tracks are. */
    private fun mkvTracksLast(entry: ByteArray, vararg clusters: ByteArray): ByteArray {
        val header = element(
            0x1A45DFA3,
            element(0x4282, "matroska".toByteArray()),
            uint(0x4287, 4),
            uint(0x4285, 2)
        )
        val info = element(0x1549A966, uint(0x2AD7B1, 1_000_000))
        val body = info + clusters.fold(ByteArray(0)) { acc, cluster -> acc + cluster }
        val seekHead = { tracksOffset: Long ->
            element(
                0x114D9B74,
                element(0x4DBB, element(0x53AB, TRACKS_ID), uint8(0x53AC, tracksOffset))
            )
        }
        val tracksOffset = seekHead(0L).size + body.size.toLong()
        return header + element(0x18538067, seekHead(tracksOffset), body, element(0x1654AE6B, entry))
    }

    private fun tracksPosition(file: ByteArray): Long {
        for (i in file.size - TRACKS_ID.size downTo 0) {
            if (file.copyOfRange(i, i + TRACKS_ID.size).contentEquals(TRACKS_ID)) return i.toLong()
        }
        error("no Tracks element")
    }

    /** A uint in eight bytes, so its size does not depend on its value. */
    private fun uint8(id: Int, value: Long) = element(id, ByteArray(8) { i -> (value ushr (8 * (7 - i))).toByte() })

    private fun float(id: Int, value: Float): ByteArray {
        val bits = java.lang.Float.floatToIntBits(value)
        return element(id, ByteArray(4) { i -> (bits ushr (8 * (3 - i))).toByte() })
    }

    private fun colour(vararg children: ByteArray) = element(0x55B0, *children)

    private fun uint(id: Int, value: Long): ByteArray {
        val bytes = ByteArray(8) { i -> (value ushr (8 * (7 - i))).toByte() }
        return element(id, bytes.copyOfRange(bytes.indexOfFirst { it != 0.toByte() }.coerceIn(0, 7), 8))
    }

    private fun uint(id: Int, value: Int) = uint(id, value.toLong())

    private fun element(id: Int, vararg payload: ByteArray): ByteArray {
        val body = payload.fold(ByteArray(0)) { acc, part -> acc + part }
        val out = ByteArrayOutputStream()
        val idBytes = when {
            id > 0xFFFFFF -> 4
            id > 0xFFFF -> 3
            id > 0xFF -> 2
            else -> 1
        }
        for (i in idBytes - 1 downTo 0) out.write((id ushr (8 * i)) and 0xFF)
        out.write(0x01)
        val size = body.size.toLong()
        for (i in 6 downTo 0) out.write(((size ushr (8 * i)) and 0xFF).toInt())
        out.write(body)
        return out.toByteArray()
    }

    companion object {
        private const val TRACK_ENTRY = 0xAE
        /** A 4-byte ID and the 8-byte size [element] always writes. */
        private const val CLUSTER_HEADER_BYTES = 12L
        private val TRACKS_ID = byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B)
    }
}
