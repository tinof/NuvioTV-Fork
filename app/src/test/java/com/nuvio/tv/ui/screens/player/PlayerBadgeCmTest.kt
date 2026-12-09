package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.R
import com.nuvio.tv.core.player.DvCmStatus
import com.nuvio.tv.domain.model.StreamBadge
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerBadgeCmTest {

    private fun pack(name: String) = PlayerBadge.Pack(StreamBadge(name = name, imageURL = "https://example.invalid/$name.png"))

    @Test
    fun `the CM badge follows the built-in Dolby Vision badge`() {
        val row = listOf(R.drawable.badge_res_2160, R.drawable.badge_remux, R.drawable.badge_dv, R.drawable.badge_truehd)
            .map { PlayerBadge.BuiltIn(it) }
        val out = withCmBadge(row, DvCmStatus.UPGRADED_LOOK)
        assertEquals(PlayerBadge.Cm(DvCmStatus.UPGRADED_LOOK), out[3])
        assertEquals(row, out - out[3])
    }

    @Test
    fun `the CM badge follows the pack's Dolby Vision badge`() {
        val row = listOf(pack("4K"), pack("DV · HDR10"), pack("TrueHD Atmos"))
        assertEquals(PlayerBadge.Cm(DvCmStatus.UPGRADED), withCmBadge(row, DvCmStatus.UPGRADED)[2])
        val dolby = listOf(pack("Dolby Vision"), pack("DD+"))
        assertEquals(PlayerBadge.Cm(DvCmStatus.SOURCE_V40), withCmBadge(dolby, DvCmStatus.SOURCE_V40)[1])
    }

    @Test
    fun `without a Dolby Vision badge it goes last, and without a status there is none`() {
        val row = listOf(pack("4K"), pack("DVDRip"), pack("DD+"))
        assertEquals(PlayerBadge.Cm(DvCmStatus.SOURCE_V29), withCmBadge(row, DvCmStatus.SOURCE_V29).last())
        assertEquals(row, withCmBadge(row, null))
    }

    @Test
    fun `badge and HUD words`() {
        assertEquals("CM 2.9 → 4.0 LOOK", cmBadgeText(DvCmStatus.UPGRADED_LOOK))
        assertEquals("CM 4.0", cmBadgeText(DvCmStatus.SOURCE_V40))
        assertEquals(
            "Profile 8 · native · CM v2.9 → v4.0 + look",
            PlaybackStatsDv.dvRowText("Profile 8 · native", DvCmStatus.UPGRADED_LOOK, dolbyVisionPicture = true)
        )
        assertEquals(
            "a strip to HDR10 says nothing of CM",
            "Profile 7 → HDR10 (RPU stripped)",
            PlaybackStatsDv.dvRowText("Profile 7 → HDR10 (RPU stripped)", DvCmStatus.SOURCE_V29, dolbyVisionPicture = false)
        )
        assertEquals("Profile 8 · native", PlaybackStatsDv.dvRowText("Profile 8 · native", null, dolbyVisionPicture = true))
    }
}
