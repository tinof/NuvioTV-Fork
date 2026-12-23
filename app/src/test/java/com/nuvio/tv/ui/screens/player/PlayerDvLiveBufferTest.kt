package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Player
import com.nuvio.tv.core.player.LiveEdgeBuffer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the player tells a live manifest's edge wait, and what it hears from it (ROADMAP DV4.21). */
class PlayerDvLiveBufferTest {

    private var now = 0L
    private val buffer = LiveEdgeBuffer { now }

    private fun controller(buffer: LiveEdgeBuffer? = this.buffer, firstFrame: Boolean = true) =
        mockk<PlayerRuntimeController>(relaxed = true) {
            every { dvLiveBuffer } returns buffer
            every { hasRenderedFirstFrame } returns firstFrame
        }

    private fun player(state: Int = Player.STATE_READY, playing: Boolean = true, aheadMs: Long = 40_000, loading: Boolean = true) =
        mockk<Player> {
            every { playbackState } returns state
            every { isPlaying } returns playing
            every { currentPosition } returns 100_000
            every { bufferedPosition } returns 100_000 + aheadMs
            every { isLoading } returns loading
        }

    @Test
    fun `a playing or paused player gives its level, any other none`() {
        controller().publishDvLiveBuffer(player())
        assertTrue(buffer.hasTimeToWait())
        now = 30_000
        assertFalse("it played on since", buffer.hasTimeToWait())
        controller().publishDvLiveBuffer(player(playing = false))
        now = 90_000
        assertTrue("paused", buffer.hasTimeToWait())

        for (state in listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_ENDED)) {
            controller().publishDvLiveBuffer(player())
            controller().publishDvLiveBuffer(player(state = state, playing = false))
            assertFalse("$state", buffer.hasTimeToWait())
        }
        controller().publishDvLiveBuffer(player())
        controller(firstFrame = false).publishDvLiveBuffer(player(playing = false))
        assertFalse("before the first picture", buffer.hasTimeToWait())
        controller().publishDvLiveBuffer(player(aheadMs = 14_000))
        assertFalse(buffer.hasTimeToWait())
    }

    @Test
    fun `without live manifests the player is not asked and its loader is what it says`() {
        val player = player()
        controller(buffer = null).publishDvLiveBuffer(player)
        verify(exactly = 0) { player.playbackState }
        assertTrue(controller(buffer = null).loadsAtLineSpeed(player))
        assertFalse(controller(buffer = null).loadsAtLineSpeed(player(loading = false)))
    }

    @Test
    fun `automatic speed-up does not take the wait for a slow line`() {
        /** A film's buffer at the edge: 30 s drain to 15 s while the loader waits, then stay there. */
        fun downloads(loading: () -> Boolean): Int {
            val policy = AutoSpeedupPolicy(3)
            var ahead = 30_000L
            for (ms in 0L..34_000L step 500L) {
                if (ahead > 15_000) {
                    if (ms == 0L) buffer.waitStarts()
                    ahead -= 500
                    if (ahead == 15_000L) buffer.waitEnds()
                } else {
                    ahead = 14_900
                }
                policy.onSample(AutoSpeedupPolicy.Sample(ms, ahead, loading(), rebuffers = 0, bytes = 0))
                if (ahead < 15_000) break
            }
            return policy.downloads
        }
        val player = player()
        assertEquals("the loader alone looks stuck", 2, downloads { player.isLoading })
        assertEquals(1, downloads { controller().loadsAtLineSpeed(player) })
        assertFalse(buffer.loaderWaits)
    }
}
