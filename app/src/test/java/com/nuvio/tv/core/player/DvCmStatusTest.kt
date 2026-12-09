package com.nuvio.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DvCmStatusTest {

    private fun dm(cmVersion: Int) = DoviBridge.RpuDmInfo(cmVersion, 2, 0, 100, 100, 0, 0, 0, 0, 7, 2, 10, 10, null, 0, 0, 0)

    @Test
    fun `what the upgrade did wins over the source's version`() {
        assertEquals(DvCmStatus.UPGRADED_LOOK, DvCmStatus.of(upgraded = true, look = true, sourceCmVersion = 29))
        assertEquals(DvCmStatus.UPGRADED, DvCmStatus.of(upgraded = true, look = false, sourceCmVersion = 29))
        assertEquals(DvCmStatus.SOURCE_V40, DvCmStatus.of(upgraded = false, look = false, sourceCmVersion = 40))
        assertEquals(DvCmStatus.SOURCE_V29, DvCmStatus.of(upgraded = false, look = false, sourceCmVersion = 29))
        assertNull(DvCmStatus.of(upgraded = false, look = false, sourceCmVersion = null))
    }

    @Test
    fun `the playback session reports the upgrade and forgets it on reset`() {
        val session = DolbyVisionStatsSession()
        assertNull(session.getCmStatus())
        session.recordLiveDm(DolbyVisionConversionStats.LIVE_DM_WRITER_EXTRACTOR, 0, dm(29))
        assertEquals(DvCmStatus.SOURCE_V29, session.getCmStatus())
        session.recordCmV40Upgrade(look = false)
        assertEquals(DvCmStatus.UPGRADED, session.getCmStatus())
        session.recordCmV40Upgrade(look = true)
        session.recordCmV40Upgrade(look = false)
        assertEquals("the look stays once seen", DvCmStatus.UPGRADED_LOOK, session.getCmStatus())
        session.reset()
        assertNull(session.getCmStatus())
    }
}
