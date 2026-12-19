package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ROADMAP DV4.14: the setprop that turns a manifest's look off, and the log's words for the look. */
class DvManifestLookTest {

    @Test
    fun `the look is written unless the switch says off`() {
        listOf(null, "", "on", "1", "true", "auto", "anything").forEach { assertTrue(it.toString(), DvManifestLook.applies(it)) }
        listOf("off", " OFF \n", "0", "false", "no").forEach { assertFalse(it, DvManifestLook.applies(it)) }
    }

    @Test
    fun `without the setprop, as in a JVM test, the look is written`() {
        assertTrue(DvManifestLook.fromSwitch())
        assertEquals("debug.nuvio.dv_manifest_look", DvManifestLook.SWITCH)
    }

    @Test
    fun `the log names the look and whether it is written`() {
        assertEquals("look auto selected", DvManifestLook.describe(Outcome.Ok("auto"), applied = true))
        assertEquals(
            "look file:0123456789ab not selected, L1 only (debug.nuvio.dv_manifest_look off)",
            DvManifestLook.describe(Outcome.Ok("file:0123456789ab"), applied = false),
        )
        assertEquals("no look, L1 only", DvManifestLook.describe(Outcome.Ok(null), applied = true))
        assertEquals("no look, L1 only", DvManifestLook.describe(Outcome.Ok(null), applied = false))
        assertEquals(
            "look unknown (UNAVAILABLE), selected if the manifest has one",
            DvManifestLook.describe(Outcome.Failed(Code.UNAVAILABLE), applied = true),
        )
        assertEquals(
            "look unknown (UNKNOWN_HANDLE), L1 only (debug.nuvio.dv_manifest_look off)",
            DvManifestLook.describe(Outcome.Failed(Code.UNKNOWN_HANDLE), applied = false),
        )
    }
}
