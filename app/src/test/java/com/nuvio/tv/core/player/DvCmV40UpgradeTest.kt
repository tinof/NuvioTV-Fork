package com.nuvio.tv.core.player

import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuGuard.Verdict
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Dolby Vision CM v2.9 to CM v4.0: what [DvCmV40Upgrade] asks of the library, and where
 * [DolbyVisionMatroskaTransformer] puts the answer. The library itself has no JVM build; its own
 * tests are in `native/rpu_builder/src/cm_upgrade.rs`.
 */
@UnstableApi
class DvCmV40UpgradeTest {

    /** One call of the library, as [DvCmV40Upgrade.Native] receives it. */
    private data class Call(val nal: List<Byte>, val sourcePrimaries: Int, val l8FromL2: Int)

    /** A library that records its calls and answers with [answer]. */
    private class FakeNative(var answer: (ByteArray) -> Outcome<ByteArray?>) : DvCmV40Upgrade.Native {
        val calls = mutableListOf<Call>()

        override fun upgrade(
            nal: ByteArray,
            offset: Int,
            length: Int,
            sourcePrimaries: Int,
            l8FromL2: Int
        ): Outcome<ByteArray?> {
            val bytes = nal.copyOfRange(offset, offset + length)
            calls += Call(bytes.toList(), sourcePrimaries, l8FromL2)
            return answer(bytes)
        }
    }

    /** Marks an RPU as upgraded by appending one byte, so the result differs in length too. */
    private fun ByteArray.marked(): ByteArray = this + 0x40.toByte()

    private fun appending() = FakeNative { Outcome.Ok(it.marked()) }

    private val idr = byteArrayOf(0x26, 0x01, 0x11, 0x22, 0x33)
    private val el = byteArrayOf(0x7E, 0x01, 0x44, 0x55)
    private val rpu = byteArrayOf(0x7C, 0x01, 0x19, 0x08, 0x09, 0x0A, 0x0B)
    private val p3Sei = fakeSeiNal(137 to fakeMasteringPayload())

    // G, B, R as the SEI orders them, in units of 0.00002.
    private val bt2020Sei = fakeSeiNal(
        137 to fakeMasteringPayload(listOf(8500 to 39850, 6550 to 2300, 35400 to 14600))
    )

    // R, G, B and the white point, as the container and the parsed SEI give them.
    private val bt2020 = floatArrayOf(0.708f, 0.292f, 0.170f, 0.797f, 0.131f, 0.046f, 0.3127f, 0.3290f)
    private val p3 = floatArrayOf(0.680f, 0.320f, 0.265f, 0.690f, 0.150f, 0.060f, 0.3127f, 0.3290f)

    private fun sample(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            for (shift in 24 downTo 0 step 8) out.write((nal.size ushr shift) and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    // The RPUs here are a few marker bytes, which the real check refuses.
    private val anyRpu = DvCmV40Upgrade.Check { _, _, _ -> Verdict.OK }

    private fun upgrade(
        native: DvCmV40Upgrade.Native,
        options: DvCmV40Upgrade.Options = DvCmV40Upgrade.Options(),
        check: DvCmV40Upgrade.Check = anyRpu,
    ) = DvCmV40Upgrade(options, native, log = {}, check = check)

    /** A case of `dovi/rpu-guard-cases.txt`, the RPUs both guards are tested against. */
    private fun guardCase(name: String): ByteArray {
        val hex = javaClass.classLoader!!.getResourceAsStream("dovi/rpu-guard-cases.txt")!!.bufferedReader().readLines()
            .map { it.trim().split(Regex("\\s+")) }
            .single { it.first() == name }
            .last()
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun transformer(
        upgrade: DvCmV40Upgrade?,
        zeroDoviLevel5: Boolean = false,
        zeroLevel5Rpu: (ByteArray, Int, Int) -> Int = { _, _, _ -> 0 },
        rpuOutputBuffer: () -> ByteArray = { ByteArray(0) },
    ) = DolbyVisionMatroskaTransformer(
        config = DolbyVisionConversionConfig(active = false),
        zeroDoviLevel5 = zeroDoviLevel5,
        zeroLevel5Rpu = zeroLevel5Rpu,
        rpuOutputBuffer = rpuOutputBuffer,
        cmV40Upgrade = upgrade,
    )

    private fun DolbyVisionMatroskaTransformer.transform(sample: ByteArray): ByteArray? =
        transformHevcSample(
            sampleLengthDelimitedData = sample,
            sampleLength = sample.size,
            nalUnitLengthFieldLength = 4,
            blockAdditionalData = null,
            dolbyVisionConfigBytes = null
        )

    private fun DolbyVisionMatroskaTransformer.transformed(sample: ByteArray): ByteArray =
        transform(sample)!!.copyOf(lastTransformedSampleLength())

    // The options and the settings' defaults.

    @Test
    fun `the L8 choices are the library's two bits`() {
        fun bits(saturation: Boolean, luminance: Boolean) =
            DvCmV40Upgrade.Options(saturationTrims = saturation, luminanceTrims = luminance).l8FromL2
        assertEquals(0, bits(saturation = false, luminance = false))
        assertEquals(DoviRpuBuilder.L8_FROM_L2_SATURATION, bits(saturation = true, luminance = false))
        assertEquals(DoviRpuBuilder.L8_FROM_L2_LUMINANCE, bits(saturation = false, luminance = true))
        assertEquals(3, bits(saturation = true, luminance = true))
    }

    @Test
    fun `by default L9 follows the stream and only the saturation trims are copied`() {
        val options = DvCmV40Upgrade.Options()
        assertTrue(options.sourcePrimaries)
        assertEquals(DoviRpuBuilder.L8_FROM_L2_SATURATION, options.l8FromL2)
    }

    // L9: the track decides at init, else the first access unit.

    @Test
    fun `the track's mastering display names L9, the container's before the hvcC's`() {
        for ((container, hvcC, index) in listOf(
            Triple(bt2020, p3, DoviRpuBuilder.PRIMARIES_BT2020),
            Triple(null, bt2020, DoviRpuBuilder.PRIMARIES_BT2020),
            Triple(p3, null, DoviRpuBuilder.PRIMARIES_P3_D65),
            // Chromaticities that name no gamut leave it to the next source.
            Triple(floatArrayOf(0.5f, 0.5f, 0.3f, 0.6f, 0.2f, 0.1f), bt2020, DoviRpuBuilder.PRIMARIES_BT2020),
        )) {
            val native = appending()
            val upgrade = upgrade(native)
            upgrade.onTrack(container, hvcC)
            upgrade.upgrade(rpu, 0, rpu.size)
            assertEquals(index, native.calls.single().sourcePrimaries)
        }
    }

    @Test
    fun `a resumed playback gets the L9 of a playback from the start`() {
        // From the start the first access unit carries the SEI; after a resume it may not.
        val fromStart = sample(p3Sei, idr, rpu)
        val resumed = sample(idr, rpu)
        for (firstDelivered in listOf(fromStart, resumed)) {
            val native = appending()
            val upgrade = upgrade(native)
            upgrade.onTrack(bt2020, null)
            upgrade.onAccessUnit(firstDelivered, firstDelivered.size, 4)
            upgrade.upgrade(rpu, 0, rpu.size)
            assertEquals(DoviRpuBuilder.PRIMARIES_BT2020, native.calls.single().sourcePrimaries)
        }
    }

    @Test
    fun `a track that states no mastering display leaves L9 to the first access unit`() {
        val native = appending()
        val upgrade = upgrade(native)
        upgrade.onTrack(null, null)
        val au = sample(bt2020Sei, idr, rpu)
        upgrade.onAccessUnit(au, au.size, 4)
        upgrade.upgrade(rpu, 0, rpu.size)
        assertEquals(DoviRpuBuilder.PRIMARIES_BT2020, native.calls.single().sourcePrimaries)
    }

    @Test
    fun `with the choice off, the track's mastering display is not read`() {
        val native = appending()
        val upgrade = upgrade(native, DvCmV40Upgrade.Options(sourcePrimaries = false))
        upgrade.onTrack(bt2020, bt2020)
        upgrade.upgrade(rpu, 0, rpu.size)
        assertEquals(DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT, native.calls.single().sourcePrimaries)
    }

    @Test
    fun `the log line names where L9 came from`() {
        fun line(decide: (DvCmV40Upgrade) -> Unit): String {
            val lines = mutableListOf<String>()
            val upgrade = DvCmV40Upgrade(DvCmV40Upgrade.Options(), appending(), log = { lines += it }, check = anyRpu)
            decide(upgrade)
            upgrade.upgrade(rpu, 0, rpu.size)
            return lines.single()
        }
        val container = line { it.onTrack(bt2020, p3) }
        assertTrue(container, container.contains("L9 BT.2020 from the container's mastering display"))
        val hvcC = line { it.onTrack(null, bt2020) }
        assertTrue(hvcC, hvcC.contains("L9 BT.2020 from the stream's mastering display"))
        val none = line { it.onTrack(null, null) }
        assertTrue(none, none.contains("L9 P3-D65 from the safe default"))
    }

    @Test
    fun `the first access unit's mastering display names L9`() {
        for ((sei, index) in listOf(p3Sei to DoviRpuBuilder.PRIMARIES_P3_D65, bt2020Sei to DoviRpuBuilder.PRIMARIES_BT2020)) {
            val native = appending()
            val upgrade = upgrade(native)
            val au = sample(sei, idr, rpu)
            upgrade.onAccessUnit(au, au.size, 4)
            upgrade.upgrade(rpu, 0, rpu.size)
            assertEquals(index, native.calls.single().sourcePrimaries)
        }
    }

    @Test
    fun `without a mastering display, or with the choice off, L9 is the safe default`() {
        val noSei = sample(idr, rpu)
        val withSei = sample(bt2020Sei, idr, rpu)
        for ((au, options) in listOf(
            noSei to DvCmV40Upgrade.Options(),
            withSei to DvCmV40Upgrade.Options(sourcePrimaries = false),
        )) {
            val native = appending()
            val upgrade = upgrade(native, options)
            upgrade.onAccessUnit(au, au.size, 4)
            upgrade.upgrade(rpu, 0, rpu.size)
            assertEquals(DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT, native.calls.single().sourcePrimaries)
        }
    }

    @Test
    fun `L9 holds for the stream once decided`() {
        val native = appending()
        val upgrade = upgrade(native)
        val first = sample(idr, rpu)
        val later = sample(bt2020Sei, idr, rpu)
        upgrade.onAccessUnit(first, first.size, 4)
        upgrade.onAccessUnit(later, later.size, 4)
        upgrade.upgrade(rpu, 0, rpu.size)
        assertEquals(DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT, native.calls.single().sourcePrimaries)
    }

    @Test
    fun `an RPU that comes before any access unit fixes the safe default`() {
        val native = appending()
        val upgrade = upgrade(native)
        upgrade.upgrade(rpu, 0, rpu.size)
        val au = sample(bt2020Sei, idr, rpu)
        upgrade.onAccessUnit(au, au.size, 4)
        upgrade.upgrade(rpu, 0, rpu.size)
        assertEquals(
            listOf(DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT, DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT),
            native.calls.map { it.sourcePrimaries }
        )
    }

    // What the library answers.

    @Test
    fun `the library gets the NAL's own bytes and the L8 choices`() {
        val native = appending()
        val upgrade = upgrade(native, DvCmV40Upgrade.Options(saturationTrims = true, luminanceTrims = true))
        val padded = byteArrayOf(0x55, 0x55) + rpu + byteArrayOf(0x66)
        assertArrayEquals(rpu.marked(), upgrade.upgrade(padded, 2, rpu.size))
        assertEquals(Call(rpu.toList(), DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT, 3), native.calls.single())
    }

    @Test
    fun `an RPU the library keeps or refuses stays as it is`() {
        val native = FakeNative { Outcome.Ok(null) }
        val upgrade = upgrade(native)
        assertNull(upgrade.upgrade(rpu, 0, rpu.size))
        native.answer = { Outcome.Failed(Code.RPU_REWRITE) }
        assertNull(upgrade.upgrade(rpu, 0, rpu.size))
        native.answer = { Outcome.Failed(Code.UNAVAILABLE) }
        assertNull(upgrade.upgrade(rpu, 0, rpu.size))
    }

    @Test
    fun `the player's CM badge hears of an upgrade once, and not of kept or failed RPUs`() {
        val reports = mutableListOf<Boolean>()
        val native = FakeNative { Outcome.Ok(null) }
        val upgrade = DvCmV40Upgrade(DvCmV40Upgrade.Options(), native, log = {}, check = anyRpu, onUpgraded = { reports += it })
        upgrade.upgrade(rpu, 0, rpu.size)
        native.answer = { Outcome.Failed(Code.RPU_REWRITE) }
        upgrade.upgrade(rpu, 0, rpu.size)
        assertEquals(emptyList<Boolean>(), reports)
        native.answer = { Outcome.Ok(it.marked()) }
        repeat(3) { upgrade.upgrade(rpu, 0, rpu.size) }
        assertEquals(listOf(false), reports)
    }

    @Test
    fun `each kind of answer is logged once`() {
        val lines = mutableListOf<String>()
        val native = appending()
        val upgrade = DvCmV40Upgrade(DvCmV40Upgrade.Options(), native, log = { lines += it }, check = anyRpu)
        val au = sample(p3Sei, idr, rpu)
        upgrade.onAccessUnit(au, au.size, 4)
        repeat(3) { upgrade.upgrade(rpu, 0, rpu.size) }
        native.answer = { Outcome.Ok(null) }
        repeat(3) { upgrade.upgrade(rpu, 0, rpu.size) }
        native.answer = { Outcome.Failed(Code.RPU_REWRITE) }
        repeat(3) { upgrade.upgrade(rpu, 0, rpu.size) }
        assertEquals(3, lines.size)
        assertTrue(lines[0], lines[0].contains("L9 P3-D65 from the stream's mastering display"))
        assertTrue(lines[0], lines[0].contains("L8 saturation trims of the 100-nit L2"))
        assertTrue(lines[2], lines[2].contains("RPU_REWRITE"))
    }

    @Test
    fun `closing logs how many RPUs were upgraded, kept, refused and failed`() {
        val lines = mutableListOf<String>()
        val native = appending()
        var verdict = Verdict.OK
        val upgrade = DvCmV40Upgrade(DvCmV40Upgrade.Options(), native, log = { lines += it }, check = { _, _, _ -> verdict })
        repeat(4) { upgrade.upgrade(rpu, 0, rpu.size) }
        native.answer = { Outcome.Ok(null) }
        repeat(3) { upgrade.upgrade(rpu, 0, rpu.size) }
        native.answer = { Outcome.Failed(Code.RPU_REWRITE) }
        repeat(2) { upgrade.upgrade(rpu, 0, rpu.size) }
        verdict = Verdict.BAD_CRC
        upgrade.upgrade(rpu, 0, rpu.size)
        // Not an RPU NAL: refused before the check.
        upgrade.upgrade(idr, 0, idr.size)

        upgrade.onRelease()

        assertEquals(
            "DV_CM40: closed: 4 RPUs upgraded, 3 kept (CM v4.0 already, or no display management data), " +
                "2 refused by the RPU check, 2 failed in the library",
            lines.last()
        )
        // A second release has nothing new to say.
        val logged = lines.size
        upgrade.onRelease()
        assertEquals(logged, lines.size)
    }

    @Test
    fun `closing a title that had no RPU logs nothing`() {
        val lines = mutableListOf<String>()
        val upgrade = DvCmV40Upgrade(DvCmV40Upgrade.Options(), appending(), log = { lines += it }, check = anyRpu)
        val au = sample(p3Sei, idr)
        upgrade.onAccessUnit(au, au.size, 4)
        upgrade.onRelease()
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `the transformer's release closes the upgrade`() {
        val lines = mutableListOf<String>()
        val transformer = transformer(
            DvCmV40Upgrade(DvCmV40Upgrade.Options(), appending(), log = { lines += it }, check = anyRpu)
        )
        repeat(2) { transformer.transform(sample(idr, rpu)) }
        transformer.onRelease()
        assertTrue(lines.last(), lines.last().startsWith("DV_CM40: closed: 2 RPUs upgraded, 0 kept"))
    }

    // The check before the library, and the NAL header.

    @Test
    fun `an RPU the check refuses never reaches the library`() {
        val lines = mutableListOf<String>()
        val native = appending()
        val upgrade = DvCmV40Upgrade(
            DvCmV40Upgrade.Options(), native, log = { lines += it }, check = { _, _, _ -> Verdict.BAD_CRC }
        )
        repeat(3) { assertNull(upgrade.upgrade(rpu, 0, rpu.size)) }
        assertTrue(native.calls.isEmpty())
        assertEquals(1, lines.size)
        assertTrue(lines[0], lines[0].contains("the RPU check answered BAD_CRC"))
    }

    @Test
    fun `without another check, the RPU guard decides what the library reads`() {
        val native = appending()
        val upgrade = DvCmV40Upgrade(DvCmV40Upgrade.Options(), native, log = {})
        val valid = guardCase("p8-no-cmv40")
        assertArrayEquals(valid.marked(), upgrade.upgrade(valid, 0, valid.size))

        // A count that sizes an allocation in the library, and one changed bit.
        val damaged = valid.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        for (refused in listOf(guardCase("block-count-huge"), guardCase("pivots-1000"), damaged, rpu)) {
            assertNull(upgrade.upgrade(refused, 0, refused.size))
        }
        assertEquals(listOf(valid.toList()), native.calls.map { it.nal })
    }

    @Test
    fun `an RPU NAL with a layer or temporal id is read with the plain header and keeps its own`() {
        val headers = listOf(byteArrayOf(0x7C, 0x09), byteArrayOf(0x7C, 0x02), byteArrayOf(0x7D, 0x01))
        for (header in headers) {
            val checked = mutableListOf<List<Byte>>()
            val native = appending()
            val upgrade = upgrade(native, check = { nal, offset, length ->
                checked += nal.copyOfRange(offset, offset + length).toList()
                Verdict.OK
            })
            val own = header + rpu.copyOfRange(2, rpu.size)
            val padded = byteArrayOf(0x55) + own + byteArrayOf(0x66)

            assertArrayEquals(own.marked(), upgrade.upgrade(padded, 1, own.size))
            assertEquals(listOf(rpu.toList()), checked)
            assertEquals(rpu.toList(), native.calls.single().nal)
            // The caller's sample is not written to.
            assertArrayEquals(byteArrayOf(0x55) + own + byteArrayOf(0x66), padded)
        }
    }

    @Test
    fun `a real RPU with a layer id passes the guard and keeps its header`() {
        val native = appending()
        val upgrade = DvCmV40Upgrade(DvCmV40Upgrade.Options(), native, log = {})
        val valid = guardCase("p8-no-cmv40")
        val layered = valid.copyOf().also { it[1] = 0x09 }
        assertArrayEquals(layered.marked(), upgrade.upgrade(layered, 0, layered.size))
        assertEquals(valid.toList(), native.calls.single().nal)
    }

    @Test
    fun `bytes that are not an RPU NAL are refused before the check`() {
        val native = appending()
        val upgrade = upgrade(native, check = { _, _, _ -> throw AssertionError("checked") })
        assertNull(upgrade.upgrade(idr, 0, idr.size))
        assertNull(upgrade.upgrade(rpu, 0, 1))
        assertNull(upgrade.upgrade(rpu, 4, rpu.size))
        assertNull(upgrade.upgrade(rpu, -1, 2))
        val oversized = byteArrayOf(0x7C, 0x09) + ByteArray(DoviRpuGuard.MAX_RPU_BYTES)
        assertNull(upgrade.upgrade(oversized, 0, oversized.size))
        assertTrue(native.calls.isEmpty())
    }

    // The Matroska transformer.

    @Test
    fun `with the upgrade on, Dolby Vision HEVC tracks take the transform path`() {
        val on = transformer(upgrade(appending()))
        assertTrue(on.shouldTransform("dvhe.08.06", null))
        assertTrue(on.shouldTransform("dvh1.05.06", null))
        assertTrue(on.shouldTransform(null, byteArrayOf(1, 0, 0x10, 0x10)))
        // Unconverted Profile 7 keeps its RPUs, as with the L5 rewrite.
        assertFalse(on.shouldTransform("dvhe.07.06", null))
        assertFalse(on.shouldTransform("hvc1.2.4.L153.B0", null))
        assertFalse(on.shouldTransform("dav1.10.09", byteArrayOf(1, 0, 0x14, 0x10)))

        val off = transformer(null)
        assertFalse(off.shouldTransform("dvhe.08.06", null))
        assertFalse(off.shouldTransform("dvh1.05.06", null))
    }

    @Test
    fun `an in-band RPU is replaced and every other NAL stays where it is`() {
        val native = appending()
        val transformer = transformer(upgrade(native))
        val au = sample(p3Sei, idr, el, rpu)

        val result = transformer.transform(au)

        assertNotSame(au, result)
        assertArrayEquals(sample(p3Sei, idr, el, rpu.marked()), transformer.transformed(au))
        // The access unit was seen before its RPU: L9 comes from its SEI.
        assertEquals(DoviRpuBuilder.PRIMARIES_P3_D65, native.calls.first().sourcePrimaries)
        assertEquals(rpu.toList(), native.calls.first().nal)
    }

    @Test
    fun `the transformer hands the track's mastering display to the upgrade`() {
        val native = appending()
        val transformer = transformer(upgrade(native))
        transformer.onHevcMasteringDisplay(1, null, DvSeiStatic(masteringPrimaries = bt2020))
        // The first access unit delivered has no SEI, as after a resume.
        transformer.onDolbyVisionTrack(1)
        transformer.transform(sample(idr, rpu))
        assertEquals(DoviRpuBuilder.PRIMARIES_BT2020, native.calls.single().sourcePrimaries)
    }

    @Test
    fun `each track of a file gets the L9 of its own mastering display`() {
        val native = appending()
        val transformer = transformer(upgrade(native))
        // Track 1 states BT.2020 and track 2 P3-D65, both at track init, before any sample.
        transformer.onHevcMasteringDisplay(1, null, DvSeiStatic(masteringPrimaries = bt2020))
        transformer.onHevcMasteringDisplay(2, null, DvSeiStatic(masteringPrimaries = p3))
        // Track 2 delivers the first sample.
        transformer.onDolbyVisionTrack(2)
        transformer.transform(sample(p3Sei, idr, rpu))
        transformer.onDolbyVisionTrack(1)
        transformer.transform(sample(idr, rpu))
        transformer.onDolbyVisionTrack(2)
        transformer.transform(sample(idr, rpu))
        assertEquals(
            listOf(DoviRpuBuilder.PRIMARIES_P3_D65, DoviRpuBuilder.PRIMARIES_BT2020, DoviRpuBuilder.PRIMARIES_P3_D65),
            native.calls.map { it.sourcePrimaries }
        )
    }

    @Test
    fun `a track that states nothing at init takes its own first access unit, not another track's display`() {
        val native = appending()
        val upgrade = upgrade(native)
        upgrade.onTrack(bt2020, null, trackId = 1)
        upgrade.onTrack(null, null, trackId = 2)
        upgrade.selectTrack(2)
        val au = sample(p3Sei, idr, rpu)
        upgrade.onAccessUnit(au, au.size, 4)
        upgrade.upgrade(rpu, 0, rpu.size)
        upgrade.selectTrack(1)
        upgrade.upgrade(rpu, 0, rpu.size)
        assertEquals(
            listOf(DoviRpuBuilder.PRIMARIES_P3_D65, DoviRpuBuilder.PRIMARIES_BT2020),
            native.calls.map { it.sourcePrimaries }
        )
    }

    @Test
    fun `a sample whose RPU stays as it is is passed on untouched`() {
        val transformer = transformer(upgrade(FakeNative { Outcome.Ok(null) }))
        val au = sample(idr, rpu)
        assertSame(au, transformer.transform(au))
        assertEquals(au.size, transformer.lastTransformedSampleLength())
    }

    @Test
    fun `a sample without an RPU is passed on untouched`() {
        val native = appending()
        val transformer = transformer(upgrade(native))
        val au = sample(idr, el)
        assertSame(au, transformer.transform(au))
        assertTrue(native.calls.isEmpty())
    }

    @Test
    fun `a BlockAdditional RPU kept as read is not sent to the library`() {
        // No path appends it to its sample, so an upgrade would be lost work.
        val native = appending()
        val transformer = transformer(upgrade(native))
        assertNull(transformer.onDolbyVisionBlockAdditionalData(rpu, 0x64766343, null))
        assertTrue(native.calls.isEmpty())

        val au = sample(idr)
        val result = transformer.transformHevcSample(au, au.size, 4, rpu, null)
        assertSame(au, result)
        assertTrue(native.calls.isEmpty())
    }

    @Test
    fun `the L5 rewrite of a BlockAdditional RPU is as before the upgrade`() {
        val zeroed = byteArrayOf(0x7C, 0x01, 0x19, 0x08, 0x09, 0x70)
        val native = appending()
        val transformer = transformer(
            upgrade(native),
            zeroDoviLevel5 = true,
            zeroLevel5Rpu = { _, _, _ -> zeroed.size },
            rpuOutputBuffer = { zeroed + ByteArray(8) },
        )
        assertArrayEquals(zeroed, transformer.onDolbyVisionBlockAdditionalData(rpu, 0x64766343, null))
        assertTrue(native.calls.isEmpty())
    }

    @Test
    fun `with the L5 rewrite on too, the upgrade takes the rewritten RPU`() {
        val zeroed = byteArrayOf(0x7C, 0x01, 0x19, 0x08, 0x09, 0x70, 0x71, 0x72)
        val buffer = ByteArray(64)
        val native = appending()
        val transformer = transformer(
            upgrade(native),
            zeroDoviLevel5 = true,
            zeroLevel5Rpu = { _, _, _ ->
                System.arraycopy(zeroed, 0, buffer, 0, zeroed.size)
                zeroed.size
            },
            rpuOutputBuffer = { buffer },
        )
        val au = sample(idr, rpu, el)

        assertArrayEquals(sample(idr, zeroed.marked(), el), transformer.transformed(au))
        assertEquals(zeroed.toList(), native.calls.single().nal)
    }

    @Test
    fun `with the L5 rewrite on too, either rewrite alone still reaches the sample`() {
        val zeroed = byteArrayOf(0x7C, 0x01, 0x19, 0x08, 0x09, 0x70)
        val buffer = ByteArray(64)
        var zero = true
        val native = FakeNative { Outcome.Ok(null) }
        val transformer = transformer(
            upgrade(native),
            zeroDoviLevel5 = true,
            zeroLevel5Rpu = { _, _, _ ->
                if (!zero) 0 else {
                    System.arraycopy(zeroed, 0, buffer, 0, zeroed.size)
                    zeroed.size
                }
            },
            rpuOutputBuffer = { buffer },
        )
        val au = sample(idr, rpu)
        // Only the L5 rewrite changes the RPU.
        assertArrayEquals(sample(idr, zeroed), transformer.transformed(au))
        // Only the upgrade changes it: the library gets the RPU as read.
        zero = false
        native.answer = { Outcome.Ok(it.marked()) }
        assertArrayEquals(sample(idr, rpu.marked()), transformer.transformed(au))
        assertEquals(rpu.toList(), native.calls.last().nal)
        // Neither changes it.
        native.answer = { Outcome.Ok(null) }
        assertSame(au, transformer.transform(au))
    }
}
