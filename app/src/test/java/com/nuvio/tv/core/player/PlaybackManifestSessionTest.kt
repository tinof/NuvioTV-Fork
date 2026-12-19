package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Handle
import com.nuvio.tv.core.player.DoviRpuBuilder.HlgComposer
import com.nuvio.tv.core.player.DoviRpuBuilder.L1
import com.nuvio.tv.core.player.DoviRpuBuilder.ManifestHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.MatcherHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.QualityClass
import com.nuvio.tv.core.player.DoviRpuBuilder.RejectReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackManifestSessionTest {

    private val digest = ByteArray(DoviRpuBuilder.DIGEST_BYTES)
    private val inject = AuVerdict.Inject(L1(0, 1000, 3000), sceneRefresh = true, shot = 0, quality = QualityClass.FULL)

    private fun open(native: FakePlaybackManifestNative, applyLook: Boolean = true): PlaybackManifestSession =
        (PlaybackManifestSession.open("{}".toByteArray(), native, applyLook) as Outcome.Ok).value

    @Test
    fun `open parses and creates the matcher, close releases both once`() {
        val native = FakePlaybackManifestNative()
        val session = open(native)
        assertEquals(listOf("parse", "createMatcher 1"), native.calls)
        assertEquals(setOf(1L, 2L), native.live)

        session.close()
        assertEquals(emptySet<Long>(), native.live)
        assertEquals(listOf(2L, 1L), native.released)
        session.close()
        assertEquals("a second close releases nothing", listOf(2L, 1L), native.released)
    }

    @Test
    fun `a failed open leaves nothing in the table`() {
        val refused = FakePlaybackManifestNative().apply { parseResult = Code.MANIFEST }
        assertEquals(Outcome.Failed(Code.MANIFEST), PlaybackManifestSession.open(ByteArray(0), refused))
        assertEquals(emptySet<Long>(), refused.live)

        val noMatcher = FakePlaybackManifestNative().apply { createMatcherResult = Code.UNAVAILABLE }
        assertEquals(Outcome.Failed(Code.UNAVAILABLE), PlaybackManifestSession.open(ByteArray(0), noMatcher))
        assertEquals(emptySet<Long>(), noMatcher.live)
        assertEquals(listOf(1L), noMatcher.released)
    }

    @Test
    fun `the checks reach the native with the manifest handle`() {
        val native = FakePlaybackManifestNative()
        val session = open(native)
        assertEquals(Code.OK, session.checkSource(1000, digest, digest, digest))
        assertEquals(Code.OK, session.checkTrack(digest, 3840, 2160, 1, 1000))
        assertEquals(Code.OK, session.checkComposer(HlgComposer.BT2100))
        assertEquals(
            listOf("checkSource 1 1000", "checkTrack 1 3840x2160 1/1000", "checkComposer 1 BT2100"),
            native.calls.drop(2)
        )
        native.checkResult = Code.MANIFEST
        assertEquals(Code.MANIFEST, session.checkSource(1000, digest, digest, digest))
        assertEquals(Code.MANIFEST, session.checkComposer(HlgComposer.PRESET))
        session.close()
    }

    @Test
    fun `the profile check reaches the native, and is an unknown handle after close`() {
        val native = FakePlaybackManifestNative()
        val session = open(native)
        assertEquals(Code.OK, session.checkProfile81())
        native.profile81Result = Code.MANIFEST
        assertEquals(Code.MANIFEST, session.checkProfile81())
        assertEquals(listOf("checkProfile81 1", "checkProfile81 1"), native.calls.drop(2))
        session.close()
        assertEquals(Code.UNKNOWN_HANDLE, session.checkProfile81())
        assertEquals("no native call after close", 2, native.calls.count { it.startsWith("checkProfile81") })
    }

    @Test
    fun `the builder is created once and released with the session`() {
        val native = FakePlaybackManifestNative()
        val session = open(native)
        val builder = session.builder()
        assertEquals(Outcome.Ok(Handle(3)), builder)
        assertEquals(builder, session.builder())
        assertEquals(1, native.calls.count { it.startsWith("createBuilder") })
        session.close()
        assertEquals(listOf(2L, 3L, 1L), native.released)
        assertEquals(emptySet<Long>(), native.live)

        val failing = FakePlaybackManifestNative().apply { createBuilderResult = Code.RPU }
        val other = open(failing)
        assertEquals(Outcome.Failed(Code.RPU), other.builder())
        failing.createBuilderResult = null
        assertTrue("a failure is not cached", other.builder() is Outcome.Ok)
        other.close()
        assertEquals(emptySet<Long>(), failing.live)
    }

    @Test
    fun `a shot renders by the verdict's index with the look, by its L1 alone with the look off`() {
        val l1 = L1(7, 900, 2900)
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val session = open(native)
        assertEquals(lookRpuOf(5, l1).bytes(true).toList(), (session.renderShot(5, l1) as Outcome.Ok).value.bytes(true).toList())
        assertEquals(listOf("createBuilder 1", "renderManifest 3 5 7/900/2900"), native.calls.drop(2))
        session.close()

        val off = FakePlaybackManifestNative().apply { look = "auto" }
        val l1Only = open(off, applyLook = false)
        assertEquals(rpuOf(l1).bytes(true).toList(), (l1Only.renderShot(5, l1) as Outcome.Ok).value.bytes(true).toList())
        assertEquals(listOf("createBuilder 1", "render 3 7/900/2900"), off.calls.drop(2))
        l1Only.close()
        assertEquals(Outcome.Failed(Code.UNKNOWN_HANDLE), l1Only.renderShot(5, l1))
    }

    @Test
    fun `an RPU upgrades with the verdict's shot look, plainly with the look off`() {
        val nal = byteArrayOf(9, 0x7C, 0x01, 7, 9)
        val native = FakePlaybackManifestNative().apply { look = "auto"; overshoot = true }
        val session = open(native)
        val upgraded = (session.upgradeCmV40(5, nal, 1, 3, DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT, 1) as Outcome.Ok).value!!
        assertEquals((upgradedOf(nal, 1, 3) + byteArrayOf(0x4C, 5)).toList(), upgraded.nal.toList())
        assertTrue(upgraded.overshoot)
        assertEquals(listOf("upgradeLook 1 5 1+3 -1 1"), native.calls.drop(2))
        session.close()
        val asked = native.calls.size
        assertEquals(Outcome.Failed(Code.UNKNOWN_HANDLE), session.upgradeCmV40(5, nal, 1, 3, -1, 1))
        assertEquals("no native call after close", asked, native.calls.size)

        // The look off: the plain upgrade, without the manifest and never an overshoot.
        val off = FakePlaybackManifestNative().apply { look = "auto"; overshoot = true }
        val plain = open(off, applyLook = false)
        val bare = (plain.upgradeCmV40(5, nal, 1, 3, DoviRpuBuilder.PRIMARIES_P3_D65, 3) as Outcome.Ok).value!!
        assertEquals(upgradedOf(nal, 1, 3).toList(), bare.nal.toList())
        assertFalse(bare.overshoot)
        assertEquals(listOf("upgrade 1+3 0 3"), off.calls.drop(2))
        plain.close()
        assertEquals(Outcome.Failed(Code.UNKNOWN_HANDLE), plain.upgradeCmV40(5, nal, 1, 3, 0, 3))
    }

    @Test
    fun `a kept RPU and a failed upgrade pass through either way`() {
        for (applyLook in listOf(true, false)) {
            val native = FakePlaybackManifestNative().apply { look = "auto"; keep = true }
            val session = open(native, applyLook)
            assertEquals("$applyLook", Outcome.Ok(null), session.upgradeCmV40(0, ByteArray(4), 0, 4, -1, 0))
            native.keep = false
            native.upgradeResult = Code.RPU_REWRITE
            assertEquals("$applyLook", Outcome.Failed(Code.RPU_REWRITE), session.upgradeCmV40(0, ByteArray(4), 0, 4, -1, 0))
            session.close()
        }
        // A manifest without a look: the library writes the plain bytes and no overshoot.
        val native = FakePlaybackManifestNative().apply { overshoot = true }
        val session = open(native)
        val upgraded = (session.upgradeCmV40(1, ByteArray(4), 0, 4, -1, 0) as Outcome.Ok).value!!
        assertEquals(upgradedOf(ByteArray(4), 0, 4).toList(), upgraded.nal.toList())
        assertFalse(upgraded.overshoot)
        session.close()
    }

    @Test
    fun `the look description names the manifest's look and caches the native read once per session`() {
        val noneNative = FakePlaybackManifestNative()
        val none = open(noneNative)
        assertEquals("no look, L1 only", none.lookDescription())
        noneNative.look = "auto"
        assertEquals("no look, L1 only", none.lookDescription())
        assertEquals(Outcome.Ok(null), none.lookName())
        assertEquals(1, noneNative.calls.count { it.startsWith("lookName") })
        none.close()

        val selectedNative = FakePlaybackManifestNative().apply { look = "auto" }
        val selected = open(selectedNative)
        assertEquals("look auto selected", selected.lookDescription())
        assertEquals(PlaybackManifestSession.ShotOutput.GRADED, selected.shotOutput())
        assertEquals(1, selectedNative.calls.count { it.startsWith("lookName") })
        selected.close()

        val disabledNative = FakePlaybackManifestNative().apply { look = "auto" }
        val disabled = open(disabledNative, applyLook = false)
        assertEquals(
            "look auto not selected, L1 only (debug.nuvio.dv_manifest_look off)",
            disabled.lookDescription(),
        )
        assertEquals(PlaybackManifestSession.ShotOutput.MEASURED_L1, disabled.shotOutput())
        assertEquals(1, disabledNative.calls.count { it.startsWith("lookName") })
        disabled.close()

        val failedNative = FakePlaybackManifestNative().apply { lookResult = Code.UNAVAILABLE }
        val failed = open(failedNative)
        assertEquals("look unknown (UNAVAILABLE), selected if the manifest has one", failed.lookDescription())
        assertEquals(PlaybackManifestSession.ShotOutput.LOOK_UNKNOWN, failed.shotOutput())
        assertEquals(1, failedNative.calls.count { it.startsWith("lookName") })
        failed.close()
        val asked = failedNative.calls.size
        assertEquals(Outcome.Failed(Code.UNKNOWN_HANDLE), failed.lookName())
        assertEquals("look unknown (UNKNOWN_HANDLE), selected if the manifest has one", failed.lookDescription())
        assertEquals("no native call after close", asked, failedNative.calls.size)
    }

    @Test
    fun `digest exposes the first 12 lower-case hex characters of the manifest json sha256`() {
        val native = FakePlaybackManifestNative()
        val emptyJson = "{}".toByteArray()
        assertEquals("44136fa355b3", PlaybackManifestSession.digestOf(emptyJson))
        val session = (PlaybackManifestSession.open(emptyJson, native) as Outcome.Ok).value
        assertEquals("44136fa355b3", session.digest)
        session.close()

        val otherJson = """{"look":"auto"}""".toByteArray()
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest(otherJson)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            .take(12)
        assertEquals(expected, PlaybackManifestSession.digestOf(otherJson))
        assertTrue(expected.matches(Regex("^[0-9a-f]{12}$")))
        val other = (PlaybackManifestSession.open(otherJson, native) as Outcome.Ok).value
        assertEquals(expected, other.digest)
        other.close()
    }

    @Test
    fun `shotOutput reflects applyLook and the manifest look name`() {
        val cases = listOf(
            Triple(true, "auto" as String?, null as Code?) to PlaybackManifestSession.ShotOutput.GRADED,
            Triple(true, null, null) to PlaybackManifestSession.ShotOutput.MEASURED_L1,
            Triple(true, "auto", Code.UNAVAILABLE) to PlaybackManifestSession.ShotOutput.LOOK_UNKNOWN,
            Triple(false, "auto", null) to PlaybackManifestSession.ShotOutput.MEASURED_L1,
            Triple(false, null, null) to PlaybackManifestSession.ShotOutput.MEASURED_L1,
            Triple(false, null, Code.UNAVAILABLE) to PlaybackManifestSession.ShotOutput.MEASURED_L1,
        )
        for ((setup, expected) in cases) {
            val (applyLook, look, error) = setup
            val native = FakePlaybackManifestNative().apply {
                this.look = look
                this.lookResult = error
            }
            val session = open(native, applyLook = applyLook)
            assertEquals("applyLook=$applyLook look=$look error=$error", expected, session.shotOutput())
            session.close()
        }
    }

    @Test
    fun `verdicts pass through and a rejection is the native's to keep`() {
        val native = FakePlaybackManifestNative()
        val session = open(native)
        val rejected = AuVerdict.Rejected(RejectReason.SIZE, 3)
        native.verdicts += listOf(Outcome.Ok(inject), Outcome.Ok(AuVerdict.Fallback), Outcome.Ok(rejected))
        val data = ByteArray(16)
        assertEquals(Outcome.Ok(inject), session.next(0, data, 2, 10, laced = false))
        assertEquals(Outcome.Ok(AuVerdict.Fallback), session.next(3, data, 0, 16, laced = false))
        assertEquals(Outcome.Ok(rejected), session.next(1, data, 0, 4, laced = true))
        assertEquals(Code.OK, session.reset())
        assertEquals(
            listOf("next 2 0 2+10 false", "next 2 3 0+16 false", "next 2 1 0+4 true", "reset 2"),
            native.calls.drop(2)
        )
        session.close()
    }

    @Test
    fun `a failed next is sticky, a refused argument is not`() {
        val native = FakePlaybackManifestNative()
        val session = open(native)
        native.verdicts += listOf(
            Outcome.Failed(Code.BAD_ARGUMENT),
            Outcome.Ok(inject),
            Outcome.Failed(Code.JNI_FAILURE),
            Outcome.Ok(inject)
        )
        val data = ByteArray(4)
        assertEquals(Outcome.Failed(Code.BAD_ARGUMENT), session.next(0, data, 0, 4, laced = false))
        assertEquals(Outcome.Ok(inject), session.next(0, data, 0, 4, laced = false))
        assertEquals(Outcome.Failed(Code.JNI_FAILURE), session.next(3, data, 0, 4, laced = false))
        // From here the session answers the failure without asking the matcher.
        val asked = native.calls.size
        assertEquals(Outcome.Failed(Code.JNI_FAILURE), session.next(1, data, 0, 4, laced = false))
        assertEquals(Code.JNI_FAILURE, session.reset())
        assertEquals(asked, native.calls.size)
        session.close()
    }

    @Test
    fun `after close every call is an unknown handle and reaches no native`() {
        val native = FakePlaybackManifestNative()
        val session = open(native)
        native.verdicts += Outcome.Failed(Code.PANIC)
        session.next(0, ByteArray(1), 0, 1, laced = false)
        session.close()
        val asked = native.calls.size
        assertEquals(Code.UNKNOWN_HANDLE, session.checkSource(1000, digest, digest, digest))
        assertEquals(Code.UNKNOWN_HANDLE, session.checkTrack(digest, 3840, 2160, 1, 1000))
        assertEquals(Code.UNKNOWN_HANDLE, session.checkComposer(HlgComposer.BT2100))
        assertEquals(Outcome.Failed(Code.UNKNOWN_HANDLE), session.builder())
        assertEquals(Outcome.Failed(Code.UNKNOWN_HANDLE), session.next(0, ByteArray(1), 0, 1, laced = false))
        assertEquals(Code.UNKNOWN_HANDLE, session.reset())
        assertEquals(asked, native.calls.size)
        assertArrayEquals(longArrayOf(2, 1), native.released.toLongArray())
    }

    @Test
    fun `without the library a session does not open`() {
        assertEquals(Outcome.Failed(Code.UNAVAILABLE), PlaybackManifestSession.open("{}".toByteArray()))
    }
}
