package com.nuvio.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import io.mockk.mockk
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the live client (ROADMAP DV4.21) on their own: the answer, the pace, the poller's loop and the buffer level. */
class LiveManifestFeedTest {

    // The answer.

    private fun parse(json: String) = LiveManifestAnswer.parse(json.toByteArray())

    @Test
    fun `the header and the chunks are the bytes the server sent`() {
        // Numbers a double would change, an escape, spaces and a key order that must survive.
        val header = """{"b": 9007199254740993, "a": [1.10, 1E2], "name": "é\u00e9 \"}\" ]", "n": {"x": null}}"""
        val chunk = """{ "shots": {"min": [ 0,12345678901234567890 ]}, "nested": {"index": 9}, "index": 7 , "last": false }"""
        val answer = parse(
            """{"new_key": {"any": [1, {"header": 2}]}, "run": "r1", "state": "running", "chunks_total": 9, "covered_to": 80, """ +
                """"covered_seconds": 3.336, "header": $header, "chunks": [$chunk, {"index":8}], "later": null}"""
        )
        assertEquals("r1", answer.run)
        assertEquals(LiveManifestAnswer.State.RUNNING, answer.state)
        assertEquals(9, answer.chunksTotal)
        assertEquals(3.336, answer.coveredSeconds, 0.0)
        assertArrayEquals(header.toByteArray(), answer.header)
        assertEquals("its own index, not a nested one", listOf(7, 8), answer.chunks.map { it.index })
        assertArrayEquals(chunk.toByteArray(), answer.chunks[0].json)
        assertArrayEquals("""{"index":8}""".toByteArray(), answer.chunks[1].json)
    }

    @Test
    fun `an answer without a header or chunks is one, and an unknown state goes on`() {
        val answer = parse("""{"run": "r", "state": "paused", "chunks_total": 0, "chunks": []}""")
        assertNull(answer.header)
        assertTrue(answer.chunks.isEmpty())
        assertEquals(LiveManifestAnswer.State.RUNNING, answer.state)
        assertEquals(LiveManifestAnswer.State.STOPPED, parse("""{"run": "r", "state": "stopped", "chunks_total": 0}""").state)
        assertEquals(LiveManifestAnswer.State.COMPLETE, parse("""{"run": "r", "state": "complete", "chunks_total": 0}""").state)
    }

    @Test
    fun `anything else is a failed question, never a crash`() {
        val broken = listOf(
            "", "nothing", "[]", "{}", """{"run": "r"}""", """{"run": "r", "state": "running"}""",
            """{"run": {}, "state": "running", "chunks_total": 1}""",
            """{"run": "r", "state": "running", "chunks_total": "many"}""",
            """{"run": "r", "state": "running", "chunks_total": 1, "header": 3}""",
            """{"run": "r", "state": "running", "chunks_total": 1, "chunks": [3]}""",
            """{"run": "r", "state": "running", "chunks_total": 1, "chunks": [{"last": true}]}""",
            """{"run": "r", "state": "running", "chunks_total": 1, "chunks": [{"index": 0}""",
        )
        for (json in broken) assertThrows(json, IOException::class.java) { parse(json) }
    }

    @Test
    fun `a cancelled answer ends between two reads, however long it is`() {
        var reads = 0
        val endless = object : DataSource.Factory {
            override fun createDataSource(): DataSource = object : BaseDataSource(true) {
                override fun open(dataSpec: DataSpec) = C.LENGTH_UNSET.toLong()
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 1.also { reads++ }
                override fun getUri(): Uri? = null
                override fun close() {}
            }
        }
        assertThrows(InterruptedIOException::class.java) { ShotListManifests.download(endless, mockk()) { reads == 3 } }
        assertEquals(3, reads)
    }

    // The pace.

    @Test
    fun `a question every 2 s near the edge, else every 15 s`() {
        assertEquals(2_000L, LivePace.untilNextPollMs(nowMs = 10_000, polledAtMs = 10_000, near = true))
        assertEquals(-500L, LivePace.untilNextPollMs(nowMs = 12_500, polledAtMs = 10_000, near = true))
        assertEquals(12_500L, LivePace.untilNextPollMs(nowMs = 12_500, polledAtMs = 10_000, near = false))
        assertTrue("waits now", LivePace.isNear(nowMs = 90_000, waiting = true, edgeAtMs = 0))
        assertTrue("was there lately", LivePace.isNear(nowMs = 29_999, waiting = false, edgeAtMs = 0))
        assertFalse(LivePace.isNear(nowMs = 30_000, waiting = false, edgeAtMs = 0))
        assertFalse("never there", LivePace.isNear(nowMs = 0, waiting = false, edgeAtMs = null))
    }

    // The poller's loop.

    private val timing = FakeLiveTiming()
    private val polls = mutableListOf<Long>()
    private val lines = mutableListOf<String>()

    private fun answer(total: Int, state: LiveManifestAnswer.State = LiveManifestAnswer.State.RUNNING, chunks: List<Int> = emptyList()) =
        LiveManifestAnswer("run", state, total, 0.0, null, chunks.map { LiveManifestAnswer.Chunk(it, ByteArray(1)) })

    private fun feed(ask: () -> LiveManifestAnswer = { answer(1) }) =
        LiveManifestFeed("key", ByteArray(0), answer(1, chunks = listOf(0)), { _, _ -> polls += timing.now; check(polls.size < 1_000); ask() }, LiveEdgeBuffer(timing::nowMs), timing, lines::add)

    @Test
    fun `far from the edge the poller asks every 15 s until the last reader leaves`() {
        val feed = feed()
        assertTrue("no reader, no poller", timing.pollers.isEmpty())
        feed.attach()
        feed.attach()
        assertEquals("one poller for both", 1, timing.pollers.size)
        timing.onWait = {
            if (timing.now == 45_000L) feed.detach()
            if (timing.now == 60_000L) feed.detach()
        }
        timing.pollers.removeFirst()()
        assertEquals(listOf(15_000L, 30_000L, 45_000L), polls)
        // A reader that comes back starts it again, and what was due is asked at once.
        timing.now = 70_000
        feed.attach()
        timing.onWait = { feed.detach() }
        timing.pollers.single()()
        assertEquals(70_000L, polls.last())
    }

    @Test
    fun `a reader at the edge brings the next question forward, and for 30 s after it`() {
        val feed = feed()
        feed.attach()
        var reached = false
        timing.onWait = {
            // The poller sleeps towards second 15 when the reader reaches the edge with a low buffer.
            if (!reached) {
                reached = true
                timing.now = 5_000
                assertFalse(feed.awaitChunk(1) { false })
            }
            if (timing.now >= 60_000) feed.detach()
        }
        timing.pollers.single()()
        assertEquals("due since second 2, then every 2 s", (5_000L..33_000L step 2_000).toList(), polls.takeWhile { it <= 34_000 })
        assertEquals("the slow pace again", listOf(48_000L), polls.dropWhile { it <= 34_000 })
    }

    @Test
    fun `an answer that brings nothing is not asked again at once`() {
        val feed = feed { answer(5) }
        feed.attach()
        timing.onWait = { if (timing.now >= 40_000) feed.detach() }
        timing.pollers.single()()
        assertEquals(listOf(15_000L, 30_000L), polls)
    }

    @Test
    fun `an unexpected exception ends the poller, not the app`() {
        val feed = feed { error("broken") }
        feed.attach()
        timing.pollers.single()()
        assertEquals(listOf(15_000L), polls)
        assertEquals("live manifest key given up (the poll failed: java.lang.IllegalStateException: broken), its finished shots stay in use: 1 chunks, 0.0 s covered", lines.last())
        assertEquals("the shots stay", 1, feed.chunksFrom(0).size)
        // It has ended for good.
        feed.detach()
        timing.pollers.clear()
        feed.attach()
        assertTrue(timing.pollers.isEmpty())
    }

    @Test
    fun `an interrupted poller ends`() {
        val feed = feed()
        feed.attach()
        Thread.currentThread().interrupt()
        timing.pollers.single()()
        assertFalse(Thread.interrupted())
        assertTrue(polls.isEmpty())
        assertNull(feed.untilNextPollMs())
    }

    @Test
    fun `a manifest that is complete with the first answer is never polled`() {
        val feed = LiveManifestFeed(
            "key", ByteArray(0), answer(1, LiveManifestAnswer.State.COMPLETE, listOf(0)), { _, _ -> error("asked") },
            LiveEdgeBuffer(timing::nowMs), timing, lines::add,
        )
        feed.attach()
        assertTrue(timing.pollers.isEmpty())
        assertEquals(
            listOf(
                "live manifest for lookup key opened: 1 chunks, 0.0 s covered, run run, complete",
                "live manifest key complete: 1 chunks, 0.0 s covered",
            ),
            lines,
        )
    }

    // The buffer level.

    @Test
    fun `the loading thread may wait with 15 s ahead, less what has been played since`() {
        val buffer = LiveEdgeBuffer(timing::nowMs)
        assertFalse("unknown", buffer.hasTimeToWait())
        buffer.publish(ready = true, playing = true, positionMs = 100_000, bufferedMs = 116_000)
        assertTrue(buffer.hasTimeToWait())
        timing.now = 1_000
        assertTrue("15 s now", buffer.hasTimeToWait())
        timing.now = 1_001
        assertFalse(buffer.hasTimeToWait())
        buffer.publish(ready = true, playing = true, positionMs = 0, bufferedMs = 60_000)
        timing.now += 2_000
        assertTrue(buffer.hasTimeToWait())
        timing.now += 1
        assertFalse("too old, whatever it was", buffer.hasTimeToWait())
    }

    @Test
    fun `a paused buffer keeps, and a player that is not ready gives no level`() {
        val buffer = LiveEdgeBuffer(timing::nowMs)
        buffer.publish(ready = true, playing = false, positionMs = 0, bufferedMs = 15_000)
        timing.now = 3_600_000
        assertTrue(buffer.hasTimeToWait())
        buffer.publish(ready = true, playing = false, positionMs = 0, bufferedMs = 14_999)
        assertFalse(buffer.hasTimeToWait())
        // Buffering with 40 s ahead: a start threshold above that would never be reached while the loader waits.
        buffer.publish(ready = false, playing = false, positionMs = 0, bufferedMs = 40_000)
        assertFalse(buffer.hasTimeToWait())
    }
}
