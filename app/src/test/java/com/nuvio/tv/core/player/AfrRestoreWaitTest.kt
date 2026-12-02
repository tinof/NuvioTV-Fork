package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.AfrRestoreWait.Outcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AfrRestoreWaitTest {

    private val ui = 1
    private val content = 8

    @Test
    fun `a switch-back the display has not reached is pending`() {
        assertEquals(ui, AfrRestoreWait.pendingModeId(ui, windowModeId = ui, displayModeId = content, 0L, 100L))
    }

    @Test
    fun `nothing is pending once the display shows the switch-back mode`() {
        assertNull(AfrRestoreWait.pendingModeId(ui, windowModeId = ui, displayModeId = ui, 0L, 100L))
    }

    @Test
    fun `nothing is pending when the window asks for another mode or none`() {
        assertNull(AfrRestoreWait.pendingModeId(ui, windowModeId = content, displayModeId = content, 0L, 100L))
        assertNull(AfrRestoreWait.pendingModeId(ui, windowModeId = 0, displayModeId = content, 0L, 100L))
    }

    @Test
    fun `nothing is pending without a switch-back`() {
        assertNull(AfrRestoreWait.pendingModeId(null, windowModeId = ui, displayModeId = content, 0L, 100L))
    }

    @Test
    fun `a switch-back older than the timeout is not waited for`() {
        assertEquals(ui, AfrRestoreWait.pendingModeId(ui, ui, content, issuedAtElapsed = 1_000L, nowElapsed = 4_999L))
        assertNull(AfrRestoreWait.pendingModeId(ui, ui, content, issuedAtElapsed = 1_000L, nowElapsed = 5_000L))
    }

    @Test
    fun `the remaining wait counts from the issue and never goes negative`() {
        assertEquals(4_000L, AfrRestoreWait.remainingMs(1_000L, 1_000L))
        assertEquals(1_000L, AfrRestoreWait.remainingMs(1_000L, 4_000L))
        assertEquals(0L, AfrRestoreWait.remainingMs(1_000L, 5_000L))
        assertEquals(0L, AfrRestoreWait.remainingMs(1_000L, 9_000L))
    }

    @Test
    fun `the wait ends after two reads of the switch-back mode`() = runTest {
        val reads = ArrayDeque(listOf(content, content, ui, ui, ui))
        var count = 0
        val outcome = AfrRestoreWait.await(
            modeId = ui,
            deadlineElapsed = 4_000L,
            readModeId = { count++; reads.removeFirst() },
            stoodDown = { false },
            nowElapsed = { testScheduler.currentTime }
        )
        assertEquals(Outcome.REACHED, outcome)
        assertEquals(4, count)
        assertEquals(3 * AfrRestoreWait.POLL_MS, testScheduler.currentTime)
    }

    @Test
    fun `a flicker back to the content mode restarts the stable count`() = runTest {
        val reads = ArrayDeque(listOf(ui, content, ui, ui))
        var count = 0
        val outcome = AfrRestoreWait.await(ui, 4_000L, { count++; reads.removeFirst() }, { false }, { testScheduler.currentTime })
        assertEquals(Outcome.REACHED, outcome)
        assertEquals(4, count)
    }

    @Test
    fun `a display that never gets there times out at the deadline`() = runTest {
        val outcome = AfrRestoreWait.await(ui, 4_000L, { content }, { false }, { testScheduler.currentTime })
        assertEquals(Outcome.TIMED_OUT, outcome)
        assertTrue(testScheduler.currentTime >= 4_000L)
        assertTrue(testScheduler.currentTime < 4_000L + AfrRestoreWait.POLL_MS)
    }

    @Test
    fun `a deadline already past times out without reading`() = runTest {
        var count = 0
        val outcome = AfrRestoreWait.await(ui, 0L, { count++; ui }, { false }, { testScheduler.currentTime })
        assertEquals(Outcome.TIMED_OUT, outcome)
        assertEquals(0, count)
    }

    @Test
    fun `an unreadable display keeps polling`() = runTest {
        val reads = ArrayDeque(listOf(null, null, ui, ui))
        val outcome = AfrRestoreWait.await(ui, 4_000L, { reads.removeFirst() }, { false }, { testScheduler.currentTime })
        assertEquals(Outcome.REACHED, outcome)
    }

    @Test
    fun `a newer playback or a close stands the wait down before the deadline`() = runTest {
        var count = 0
        val outcome = AfrRestoreWait.await(ui, 4_000L, { count++; content }, { count >= 2 }, { testScheduler.currentTime })
        assertEquals(Outcome.STOOD_DOWN, outcome)
        assertEquals(2, count)
        assertTrue(testScheduler.currentTime < 4_000L)
    }

    @Test
    fun `cancelling the caller ends the wait`() = runTest {
        var outcome: Outcome? = null
        val job = launch {
            outcome = AfrRestoreWait.await(ui, 4_000L, { content }, { false }, { testScheduler.currentTime })
        }
        advanceTimeBy(500L)
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(job.isCancelled)
        assertNull(outcome)
    }

    @Test
    fun `only an owner whose switch-back landed counts it as a mode change`() {
        assertEquals(true, AfrRestoreWait.conclude(Outcome.REACHED, stillOwner = true))
        assertEquals(false, AfrRestoreWait.conclude(Outcome.TIMED_OUT, stillOwner = true))
        assertNull(AfrRestoreWait.conclude(Outcome.STOOD_DOWN, stillOwner = true))
        assertNull(AfrRestoreWait.conclude(Outcome.REACHED, stillOwner = false))
        assertNull(AfrRestoreWait.conclude(Outcome.TIMED_OUT, stillOwner = false))
        assertFalse(AfrRestoreWait.conclude(Outcome.TIMED_OUT, stillOwner = true)!!)
    }
}
