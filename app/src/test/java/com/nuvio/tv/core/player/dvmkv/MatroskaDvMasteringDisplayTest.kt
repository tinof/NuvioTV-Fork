package com.nuvio.tv.core.player.dvmkv

import android.text.TextUtils
import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import com.nuvio.tv.core.player.DolbyVisionBaseLayerColorTest
import com.nuvio.tv.core.player.DvSeiStatic
import com.nuvio.tv.core.player.HevcColourFixtures
import com.nuvio.tv.core.player.fakeMasteringPayload
import com.nuvio.tv.core.player.fakeSeiNal
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The mastering display a Dolby Vision HEVC track states before its first sample reaches the sample
 * transformer at track init (DV8.3): L9 of the CM v4.0 upgrade is decided from it, so it must not
 * depend on which Cluster playback starts in.
 */
class MatroskaDvMasteringDisplayTest {

    // Media3's Log needs TextUtils, a stub on the JVM.
    @Before
    fun setUp() {
        DolbyVisionCompatibility.setHdr10BaseLayerModeActive(false)
        mockkStatic(TextUtils::class)
        every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
    }

    @After
    fun releaseTextUtils() {
        unmockkStatic(TextUtils::class)
    }

    private class Recording(private val transforms: Boolean = true) : MatroskaExtractor.DolbyVisionSampleTransformer {
        val calls = mutableListOf<Pair<FloatArray?, DvSeiStatic?>>()

        /** Every call in order: `display <track>`, `track <track>`, `sample`. */
        val events = mutableListOf<String>()

        override fun shouldTransform(codecs: String?, dolbyVisionConfigBytes: ByteArray?) = transforms

        override fun onHevcMasteringDisplay(trackId: Int, containerPrimaries: FloatArray?, hvcCSeiStatic: DvSeiStatic?) {
            calls += containerPrimaries to hvcCSeiStatic
            events += "display $trackId"
        }

        override fun onDolbyVisionTrack(trackId: Int) {
            events += "track $trackId"
        }

        override fun transformHevcSample(
            sampleLengthDelimitedData: ByteArray?,
            sampleLength: Int,
            nalUnitLengthFieldLength: Int,
            blockAdditionalData: ByteArray?,
            dolbyVisionConfigBytes: ByteArray?
        ): ByteArray? {
            events += "sample"
            return null
        }
    }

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

    private class LiveExtractor(transformer: DolbyVisionSampleTransformer) :
        MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, 0, transformer) {
        init {
            MatroskaExtractor::class.java.getDeclaredField("tracks")
                .apply { isAccessible = true }
                .set(this, MapSparseArray<Any>())
        }
    }

    private class ConsumingTrackOutput : TrackOutput {
        override fun format(format: Format) = Unit

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            input.read(ByteArray(length), 0, length)

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.skipBytes(length)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
    }

    // R, G, B and the white point, as MasteringMetadata orders its chromaticities.
    private val bt2020 = floatArrayOf(0.708f, 0.292f, 0.170f, 0.797f, 0.131f, 0.046f, 0.3127f, 0.3290f)

    private fun masteringMetadata(primaries: FloatArray) = element(
        0x55D0,
        *primaries.mapIndexed { i, value -> float(0x55D1 + i, value) }.toTypedArray()
    )

    private fun hvcC(vararg seis: ByteArray) = HevcColourFixtures.hvcC(
        32 to listOf(HevcColourFixtures.vps("pq")),
        33 to listOf(HevcColourFixtures.sps("pq")),
        34 to listOf(HevcColourFixtures.pps("pq")),
        39 to seis.toList(),
    )

    @Test
    fun `the container's mastering display reaches the transformer at track init`() {
        val recording = Recording()
        readTracks(track(hvcC(), colour = element(0x55B0, masteringMetadata(bt2020))), recording)
        val (container, sei) = recording.calls.single()
        assertArrayEquals(bt2020, container, 0f)
        assertNull(sei?.masteringPrimaries)
    }

    @Test
    fun `the hvcC's mastering display SEI reaches the transformer at track init`() {
        val recording = Recording()
        readTracks(track(hvcC(fakeSeiNal(137 to fakeMasteringPayload())), colour = null), recording)
        val (container, sei) = recording.calls.single()
        assertNull(container)
        // The SEI's P3 pairs, sorted into R, G, B.
        assertArrayEquals(floatArrayOf(0.680f, 0.320f, 0.265f, 0.690f, 0.150f, 0.060f), sei!!.masteringPrimaries!!.copyOf(6), 0.0001f)
    }

    @Test
    fun `a track that states no mastering display says so`() {
        val recording = Recording()
        readTracks(track(hvcC(), colour = null), recording)
        val (container, sei) = recording.calls.single()
        assertNull(container)
        assertNull(sei?.masteringPrimaries)
    }

    @Test
    fun `each track reports its own mastering display and is named before its samples`() {
        val recording = Recording()
        val p3Track = track(hvcC(fakeSeiNal(137 to fakeMasteringPayload())), colour = null, number = 2)
        val bt2020Track = track(hvcC(), colour = element(0x55B0, masteringMetadata(bt2020)), number = 1)
        // An IDR slice per block: track 2 delivers the first sample, then track 1.
        val slice = byteArrayOf(0, 0, 0, 5, 0x26, 0x01, 0xAF.toByte(), 0x00, 0x10)
        val cluster = element(
            0x1F43B675,
            uint(0xE7, 0),
            element(0xA3, byteArrayOf(0x82.toByte(), 0, 0, 0x80.toByte()), slice),
            element(0xA3, byteArrayOf(0x81.toByte(), 0, 0, 0x80.toByte()), slice),
        )
        read(bt2020Track + p3Track, recording, cluster)

        assertEquals(
            listOf("display 1", "display 2", "track 2", "sample", "track 1", "sample"),
            recording.events
        )
        assertArrayEquals(bt2020, recording.calls[0].first, 0f)
        assertNull(recording.calls[1].first)
        assertTrue(recording.calls[1].second!!.masteringPrimaries != null)
    }

    @Test
    fun `a track off the transform path is not reported`() {
        val recording = Recording(transforms = false)
        readTracks(track(hvcC(), colour = element(0x55B0, masteringMetadata(bt2020))), recording)
        assertTrue(recording.calls.isEmpty())
    }

    /** A Profile 8 HEVC track entry with [hvcC] as its CodecPrivate and [colour] in its Video element. */
    private fun track(hvcC: ByteArray, colour: ByteArray?, number: Int = 1): ByteArray {
        val video = listOfNotNull(uint(0xB0, 3840), uint(0xBA, 2160), colour)
        return element(
            0xAE,
            uint(0xD7, number),
            uint(0x83, 1),
            element(0x86, "V_MPEGH/ISO/HEVC".toByteArray()),
            element(0x63A2, hvcC),
            element(0xE0, *video.toTypedArray()),
            element(
                0x41E4,
                uint(0x41E7, 0x64766343L),
                element(0x41ED, DolbyVisionBaseLayerColorTest.dvcc(profile = 8, compatibility = 1))
            ),
        )
    }

    private fun readTracks(trackEntry: ByteArray, transformer: MatroskaExtractor.DolbyVisionSampleTransformer) =
        read(trackEntry, transformer, cluster = ByteArray(0))

    private fun read(trackEntries: ByteArray, transformer: MatroskaExtractor.DolbyVisionSampleTransformer, cluster: ByteArray) {
        val header = element(0x1A45DFA3, element(0x4282, "matroska".toByteArray()), uint(0x4287, 4), uint(0x4285, 2))
        val info = element(0x1549A966, uint(0x2AD7B1, 1_000_000))
        val file = header + element(0x18538067, info, element(0x1654AE6B, trackEntries), cluster)
        val extractor = LiveExtractor(transformer)
        val output = mockk<ExtractorOutput>(relaxed = true)
        every { output.track(any(), any()) } answers { ConsumingTrackOutput() }
        extractor.init(output)
        var position = 0
        val reader = object : DataReader {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= file.size) return C.RESULT_END_OF_INPUT
                val count = minOf(length, file.size - position)
                System.arraycopy(file, position, buffer, offset, count)
                position += count
                return count
            }
        }
        val input = DefaultExtractorInput(reader, 0, file.size.toLong())
        val holder = PositionHolder()
        try {
            repeat(200) {
                if (extractor.read(input, holder) == Extractor.RESULT_END_OF_INPUT) return
            }
        } catch (e: ParserException) {
            // A file of tracks only ends without Clusters; the track entry was read before that.
            assertEquals(file.size, position)
        }
    }

    private fun float(id: Int, value: Float): ByteArray {
        val bits = java.lang.Float.floatToIntBits(value)
        return element(id, ByteArray(4) { i -> (bits ushr (8 * (3 - i))).toByte() })
    }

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
}
