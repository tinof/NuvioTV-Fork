package com.nuvio.tv.core.player

import android.net.Uri
import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.HlgComposer
import com.nuvio.tv.core.player.DoviRpuBuilder.L1
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.QualityClass
import com.nuvio.tv.core.player.DoviRpuBuilder.ShotRpu
import com.nuvio.tv.core.util.DebugSwitches
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.locks.Condition
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A title played while its manifest is still made (ROADMAP DV4.21), from the lookup to the RPU of each AU, on
 * stand-ins for the add-on, the library and the clock ([FakeLiveFolder], [LiveTitleNative], [FakeLiveTiming]). Most of
 * it runs on one thread: a wait moves the clock and runs the poller's next question itself. The tests at the end
 * use threads, which end their waits by a signal or an interrupt, never by time.
 */
class LiveManifestPlaybackTest {

    private val timing = FakeLiveTiming()
    private val folder = FakeLiveFolder(timing)
    private val native = LiveTitleNative()
    private val lines = mutableListOf<String>()
    private val staticRpu = ShotRpu(byteArrayOf(0x7C, 0x01, 0x51), byteArrayOf(0x7C, 0x01, 0x50))
    private val facts = DvTrackFacts(identity = DvTrackIdentity(byteArrayOf(1, 2, 3), 3840, 2160, 1_000_000))
    private val file = "hello".toByteArray()

    private var resets = 0
    private val fallback = DvRpuSource { target, _ ->
        if (target == DvSignallingDecision.Target.PROFILE_8_1) return@DvRpuSource DvRpuSource.Prepared.Unavailable("no HDR10+")
        val rpus = object : TrackRpus {
            override val first = staticRpu
            override fun next(sample: ByteArray, length: Int, nalUnitLengthFieldLength: Int, au: AuInput) = AuRpu(staticRpu, false)
            override fun onReset() { resets++ }
        }
        DvRpuSource.Prepared.Ready(rpus, "static 8.4")
    }

    @Before
    fun uris() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val text = firstArg<String>()
            mockk<Uri> { every { this@mockk.toString() } returns text }
        }
    }

    @After
    fun unmock() = unmockkStatic(Uri::class)

    /** One playback: a player's manifests, as `initializePlayer` makes them. */
    private inner class Playback(liveSwitch: Boolean = true, timing: LiveTiming = this@LiveManifestPlaybackTest.timing) {
        val buffer = LiveEdgeBuffer(timing::nowMs)
        private val client =
            if (liveSwitch) LiveManifestClient(FakeLiveFolder.BASE, folder, buffer, timing) { lines += it } else null
        val manifests = ShotListManifests(FakeLiveFolder.BASE, OneFile(file), folder, 0, DirectExecutor(), live = client)
        val pending get() = manifests.forUri(Uri.parse("http://stream/f.mkv"))
        val feed get() = pending.awaitWithLive()!!.live!!

        /** A new extractor's converted HLG track. */
        fun track(): TrackRpus = (prepare() as DvRpuSource.Prepared.Ready).rpus

        fun prepare(): DvRpuSource.Prepared =
            ShotListDvRpuSource(fallback, HlgComposer.BT2100, pending, native, log = { lines += it.removePrefix("DV_MANIFEST: ") })
                .prepare(DvSignallingDecision.Target.PROFILE_8_4, facts)

        /** What the player tells while it plays from [aheadMs] at time [from], or stands paused. */
        fun buffered(aheadMs: Long, playing: Boolean, from: Long = timing.nowMs()) {
            val left = if (playing) aheadMs - (timing.nowMs() - from) else aheadMs
            buffer.publish(ready = true, playing = playing, positionMs = 0, bufferedMs = left)
        }
    }

    /** The world while a wait lasts: the player's tick, then the poller's question when it is due. */
    private fun whileWaiting(playback: Playback, aheadMs: Long, playing: Boolean = true, also: () -> Unit = {}) {
        val from = timing.now
        val feed = playback.feed
        playback.buffered(aheadMs, playing, from)
        timing.onWait = {
            playback.buffered(aheadMs, playing, from)
            also()
            feed.untilNextPollMs()?.let { if (it <= 0) feed.pollOnce() }
        }
    }

    /** Each AU's RPU as hex, or `static` for the fallback's. */
    private fun TrackRpus.read(pictures: IntRange): List<String> = pictures.map { picture ->
        val rpu = next(byteArrayOf(9, 9, 9), 3, 4, AuInput(picture * 40_000L, picture.toLong(), 1, picture.toLong()))
        if (rpu.shot === staticRpu) "static" else rpu.shot.bytes(rpu.sceneRefresh).toHex()
    }

    private fun static(count: Int) = List(count) { "static" }

    /** What the finished manifest gives the title, for comparison. */
    private fun version1(): List<String> {
        val folder = FakeLiveFolder(timing).apply { finished = "{}" }
        val manifests = ShotListManifests(FakeLiveFolder.BASE, OneFile(file), folder, 0, DirectExecutor())
        val source = ShotListDvRpuSource(fallback, HlgComposer.BT2100, manifests.forUri(Uri.parse("v1")), LiveTitleNative(), log = {})
        return (source.prepare(DvSignallingDecision.Target.PROFILE_8_4, facts) as DvRpuSource.Prepared.Ready).rpus.read(0..59)
    }

    private fun summary() = lines.last { "AUs from the manifest" in it }

    // The edge.

    @Test
    fun `a chunk that comes during the wait gives every AU version 1's RPU`() {
        folder.stored = { if (timing.now < 9_000) 1 else 6 }
        val playback = Playback()
        val rpus = playback.track()
        whileWaiting(playback, aheadMs = 40_000)

        assertEquals(version1(), rpus.read(0..59))
        assertTrue("the wait is over", !playback.buffer.loaderWaits)
        rpus.release()
        // Asked every 2 s from the edge on, so the chunks of second 9 come with the question of second 10.
        assertEquals(listOf(2_000L, 4_000L, 6_000L, 8_000L, 10_000L), folder.liveAsked().drop(1).map { it.substringBefore(' ').toLong() })
        assertTrue(summary(), "60 AUs from the manifest, 0 from the fallback" in summary())
        assertTrue(summary(), "live: 1 waits at the edge, 10000 ms in total, longest 10000 ms" in summary())
    }

    @Test
    fun `with less than 15 s buffered the edge gets the fallback at once, and the matcher joins at the next keyframe`() {
        folder.stored = { 1 }
        val playback = Playback()
        val rpus = playback.track()
        playback.buffered(14_999, playing = false)
        assertEquals(version1().take(10) + static(3), rpus.read(0..12))
        assertEquals("nothing waited", 0, timing.awaits)

        // The next chunk is here now: the rest of the shot that was cut stays static, the next one is graded.
        folder.stored = { 6 }
        playback.feed.pollOnce()
        assertEquals(static(2) + version1().drop(15), rpus.read(13..59))
        rpus.release()
        assertTrue(summary(), "55 AUs from the manifest, 5 from the fallback" in summary())
        assertTrue(summary(), "fallback: 5 at the live edge; live: 0 waits at the edge, 0 ms in total, longest 0 ms;" in summary())
    }

    @Test
    fun `a buffer that drains to 15 s during the wait ends it`() {
        folder.stored = { 1 }
        val playback = Playback()
        val rpus = playback.track()
        rpus.read(0..9)
        whileWaiting(playback, aheadMs = 20_000)
        assertEquals(static(1), rpus.read(10..10))
        assertEquals("5 s above the limit, looked at every 250 ms", 5_250L, timing.now)
        assertFalse(playback.buffer.loaderWaits)
        // The level stays low, so the next AU does not wait again.
        assertEquals(static(1), rpus.read(11..11))
        assertEquals(5_250L, timing.now)
        rpus.release()
        assertTrue(summary(), "2 at the live edge; live: 1 waits at the edge, 5250 ms in total, longest 5250 ms" in summary())
    }

    @Test
    fun `a player that says nothing for 2 s ends the wait, and a paused one does not`() {
        folder.stored = { if (timing.now < 600_000) 1 else 6 }
        val playback = Playback()
        val rpus = playback.track()
        rpus.read(0..9)
        playback.buffered(60_000, playing = true)
        assertEquals(static(1), rpus.read(10..10))
        assertEquals(2_250L, timing.now)

        // Ten minutes on pause, from a new keyframe on.
        whileWaiting(playback, aheadMs = 20_000, playing = false)
        assertEquals(static(4) + version1().drop(15), rpus.read(11..59))
        assertTrue("${timing.now}", timing.now in 600_000L..602_250L)
        rpus.release()
    }

    @Test
    fun `a seek past the edge gets the fallback, and one back gets the shots again`() {
        folder.stored = { 2 }
        val playback = Playback()
        val rpus = playback.track()
        assertEquals(version1().take(5), rpus.read(0..4))
        // A seek empties the buffer.
        playback.buffer.publish(ready = false, playing = false, positionMs = 0, bufferedMs = 0)
        rpus.onReset()
        assertEquals(static(8), rpus.read(42..49))
        rpus.onReset()
        assertEquals(version1().subList(10, 20), rpus.read(10..19))
        rpus.onReset()
        // Forward again, and this time the analysis is there.
        folder.stored = { 6 }
        playback.feed.pollOnce()
        assertEquals(version1().drop(40), rpus.read(40..59))
        assertFalse(playback.pending.dropped)
        assertEquals(3, resets)
        rpus.release()
    }

    @Test
    fun `the release line tells the edge from the matcher's other fallbacks`() {
        folder.stored = { 0 }
        val playback = Playback()
        val native = FakePlaybackManifestNative()
        val session = (PlaybackManifestSession.openLive("{}".toByteArray(), native) as Outcome.Ok).value
        val rpus = ShotListTrackRpus(
            session, StaticTrackRpus(staticRpu), "live", live = LiveManifestReader(playback.feed, session), log = { lines += it },
        )
        val pending = Outcome.Ok(AuVerdict.Pending)
        val none = Outcome.Ok(AuVerdict.Fallback)
        val shot = Outcome.Ok(AuVerdict.Inject(L1(1, 2, 3), false, 1, QualityClass.FULL))
        // The edge, and what follows it up to the keyframe; then an AU without a picture among the shots.
        native.verdicts += listOf(pending, none, shot, none, pending)
        rpus.read(0..4)
        // After a seek the matcher waits for a keyframe as always.
        rpus.onReset()
        native.verdicts += none
        rpus.read(5..5)
        rpus.release()
        assertTrue(summary(), "1 AUs from the manifest, 5 from the fallback" in summary())
        assertTrue(summary(), "fallback: 2 no shot from the matcher, 3 at the live edge; live: 0 waits" in summary())
    }

    @Test
    fun `a chunk stored between the verdict and the wait is not missed`() {
        folder.stored = { 1 }
        val playback = Playback()
        val rpus = playback.track()
        rpus.read(0..9)
        // No level: nothing may wait, so only a chunk that is seen without a wait helps.
        native.onPending = {
            native.onPending = {}
            folder.stored = { 6 }
            playback.feed.pollOnce()
        }
        assertEquals(version1().drop(10), rpus.read(10..59))
        assertEquals(0, timing.awaits)
        rpus.release()
    }

    // The server.

    @Test
    fun `a lost network is asked again at the same pace, and its return brings the chunks`() {
        folder.stored = { if (timing.now < 5_000) 1 else 6 }
        folder.trouble = { if (timing.now in 1_000L..14_999L) 0 else null }
        val playback = Playback()
        val rpus = playback.track()
        whileWaiting(playback, aheadMs = 60_000)
        assertEquals(version1(), rpus.read(0..59))
        assertEquals(16_000L, timing.now)
        assertEquals((2..16 step 2).map { "${it * 1000} <key>/live?after=0" }, folder.liveAsked().drop(1))
        assertEquals("one line for the whole outage", 1, lines.count { "a poll failed (no connection) and is tried again" in it })
        rpus.release()
    }

    @Test
    fun `a busy or restarted server is asked again too`() {
        for (status in listOf(404, 503)) {
            timing.now = 0
            folder.stored = { if (timing.now == 0L) 1 else 6 }
            folder.trouble = { status.takeIf { timing.now == 2_000L } }
            val playback = Playback()
            val rpus = playback.track()
            whileWaiting(playback, aheadMs = 60_000)
            assertEquals("$status", version1(), rpus.read(0..59))
            assertEquals("$status", 4_000L, timing.now)
            assertTrue("$status", lines.any { "a poll failed (HTTP $status)" in it })
            rpus.release()
        }
    }

    @Test
    fun `a stopped analysis ends the wait and keeps its finished shots`() {
        folder.stored = { if (timing.now < 3_000) 1 else 2 }
        folder.state = { if (timing.now < 5_000) "running" else "stopped" }
        val playback = Playback()
        val rpus = playback.track()
        whileWaiting(playback, aheadMs = 60_000)
        assertEquals(version1().take(20) + static(5), rpus.read(0..24))
        assertEquals(6_000L, timing.now)
        val asked = folder.asked.size
        assertEquals("nothing is asked any more", null, playback.feed.untilNextPollMs())
        rpus.onReset()
        assertEquals("the finished shots stay", version1().take(20), rpus.read(0..19))
        assertEquals(asked, folder.asked.size)
        assertFalse(playback.pending.dropped)
        assertEquals(1, lines.count { it.startsWith("live manifest ") && "stopped before its end, its finished shots stay in use: 2 chunks, 0.8 s covered" in it })
        rpus.release()
    }

    @Test
    fun `another run's chunks are not taken`() {
        folder.stored = { if (timing.now < 1_000) 1 else 6 }
        val playback = Playback()
        val rpus = playback.track()
        folder.run = "fedcba9876543210"
        whileWaiting(playback, aheadMs = 60_000)
        assertEquals(version1().take(10) + static(50), rpus.read(0..59))
        assertEquals("one question told", 2_000L, timing.now)
        assertNull(playback.feed.untilNextPollMs())
        assertFalse(playback.pending.dropped)
        assertEquals(1, lines.count { "given up (the server has another run (fedcba98)), its finished shots stay in use: 1 chunks" in it })
        rpus.release()
    }

    @Test
    fun `a question the server calls wrong is not repeated`() {
        folder.stored = { 1 }
        val playback = Playback()
        val rpus = playback.track()
        folder.trouble = { 400 }
        whileWaiting(playback, aheadMs = 60_000)
        assertEquals(version1().take(10) + static(2), rpus.read(0..11))
        assertEquals(2, folder.liveAsked().size)
        assertTrue(lines.any { "given up (HTTP 400)" in it })
        rpus.release()
    }

    @Test
    fun `a chunk that is held already is passed over`() {
        folder.stored = { if (timing.now < 1_000) 2 else 6 }
        val playback = Playback()
        val rpus = playback.track()
        // Every later answer starts again at the first chunk.
        folder.firstOf = { 0 }
        whileWaiting(playback, aheadMs = 60_000)
        assertEquals(version1(), rpus.read(0..59))
        assertEquals("each chunk once", (0..5).map { "append 1 $it" }, native.calls.filter { it.startsWith("append") })

        // The library's own word for it is no failure either.
        native.refusals[5] = Code.LIVE_CHUNK_HELD
        val again = playback.track()
        assertEquals(version1().take(50), again.read(0..49))
        assertFalse(lines.any { "given up" in it })
        assertEquals(6, playback.feed.chunksFrom(0).size)
        listOf(rpus, again).forEach { it.release() }
    }

    @Test
    fun `a missing chunk is asked for once more, and then the finished shots stay`() {
        folder.stored = { if (timing.now < 1_000) 1 else 6 }
        val once = Playback()
        val rpus = once.track()
        var skipped = 0
        folder.firstOf = { if (it > 0 && skipped++ == 0) it + 1 else it }
        whileWaiting(once, aheadMs = 60_000)
        assertEquals(version1(), rpus.read(0..59))
        assertEquals("again at once, after the last chunk it has", listOf("2000 <key>/live?after=0", "2250 <key>/live?after=0"), folder.liveAsked().drop(1))
        rpus.release()

        timing.now = 0
        folder.asked.clear()
        val always = Playback()
        val gap = always.track()
        folder.firstOf = { if (it > 0) it + 1 else it }
        whileWaiting(always, aheadMs = 60_000)
        assertEquals(version1().take(10) + static(5), gap.read(0..14))
        assertEquals(3, folder.liveAsked().size)
        assertFalse(always.pending.dropped)
        assertTrue(lines.any { "given up (chunk 1 is missing), its finished shots stay in use: 1 chunks" in it })
        gap.release()
    }

    @Test
    fun `a chunk the library refuses ends the live part, not the manifest`() {
        for (code in listOf(Code.MANIFEST, Code.LIVE_CHUNK_GAP, Code.BAD_ARGUMENT)) {
            timing.now = 0
            folder.stored = { 6 }
            native.refusals.clear()
            native.refusals[2] = code
            val playback = Playback()
            val rpus = playback.track()
            whileWaiting(playback, aheadMs = 60_000)
            assertEquals("$code", version1().take(20) + static(5), rpus.read(0..24))
            assertFalse("$code", playback.pending.dropped)
            assertNull("$code", playback.feed.untilNextPollMs())
            assertTrue("$code", lines.any { "given up (chunk 2 refused: $code), its finished shots stay in use: 2 chunks" in it })
            // A later extractor does not try it again.
            val next = playback.track()
            assertEquals("$code", version1().take(20) + static(1), next.read(0..20))
            assertEquals("$code", 1, lines.count { "chunk 2 refused: $code" in it })
            listOf(rpus, next).forEach { it.release() }
        }
    }

    @Test
    fun `any other failure of a chunk drops the manifest, as one of an AU does`() {
        folder.stored = { 6 }
        native.refusals[1] = Code.PANIC
        val playback = Playback()
        val rpus = playback.track()
        // The session no longer trusts itself, the chunk before this one included.
        assertEquals(static(12), rpus.read(0..11))
        assertTrue(playback.pending.dropped)
        assertTrue(lines.toString(), lines.any { "dropped: the matcher failed: PANIC" in it })
        rpus.release()
        assertTrue(native.live.isEmpty())
    }

    @Test
    fun `more chunks than one answer holds are asked for at once`() {
        folder.stored = { 6 }
        folder.perAnswer = 2
        folder.state = { "complete" }
        val playback = Playback()
        val rpus = playback.track()
        val feed = playback.feed
        // The poller itself, as its thread runs it: the last answer ends it.
        timing.pollers.single()()
        assertEquals(listOf("0 <key>/live", "0 <key>/live?after=1", "0 <key>/live?after=3"), folder.liveAsked())
        assertEquals(6, feed.chunksFrom(0).size)
        assertTrue(lines.any { it.matches(Regex("live manifest [0-9a-f]{12} complete: 6 chunks, 2.4 s covered")) })
        assertEquals(version1(), rpus.read(0..59))
        assertEquals(0, timing.awaits)
        rpus.release()
    }

    // One playback and the next.

    @Test
    fun `a new extractor in the same playback gets every chunk so far and the same poller`() {
        folder.stored = { if (timing.now < 1_000) 1 else 3 }
        val playback = Playback()
        val first = playback.track()
        whileWaiting(playback, aheadMs = 60_000)
        assertEquals(version1().take(30), first.read(0..29))
        val asked = folder.asked.toList()

        // The new one may come before the old one is gone, or after it.
        val second = playback.track()
        first.release()
        assertEquals("one poller", 1, timing.pollers.size)
        assertEquals(version1().take(30), second.read(0..29))
        assertEquals("no question of its own", asked, folder.asked)

        second.release()
        assertNull("nobody reads", playback.feed.untilNextPollMs())
        timing.pollers.removeFirst()()
        val third = playback.track()
        assertEquals("it goes on from where the last one ended", 1, timing.pollers.size)
        folder.stored = { 6 }
        assertEquals(version1(), third.read(0..59))
        assertEquals("only the chunks after the last one", "<key>/live?after=2", folder.asked.last().substringAfter(' '))
        assertEquals(1, folder.asked.count { it.endsWith(".dvmanifest.json") })
        third.release()
        assertTrue(native.live.isEmpty())
    }

    @Test
    fun `the same playback is one ShotListManifests, and a replay asks for version 1 again`() {
        folder.stored = { 1 }
        val first = Playback()
        assertSame("the same player opens the file again", first.pending, first.pending)
        val rpus = first.track()
        assertNotNull(first.feed)
        rpus.release()

        // The next initializePlayer: the analysis has ended meanwhile.
        folder.finished = "{}"
        val replay = Playback()
        assertNotSame(first.pending, replay.pending)
        assertNull("a finished manifest", replay.pending.awaitWithLive()!!.live)
        val whole = replay.track()
        assertEquals(version1(), whole.read(0..59))
        whole.release()
        assertEquals(listOf("<key>.dvmanifest.json", "<key>/live", "<key>.dvmanifest.json"), folder.asked.map { it.substringAfter(' ') })
        assertEquals("no poller for a finished one", 1, timing.pollers.size)

        // Nothing found is kept for the one playback only, too.
        folder.finished = null
        folder.stored = { null }
        val nothing = Playback()
        assertNull(nothing.pending.awaitWithLive())
        assertNull(nothing.pending.awaitWithLive())
        assertEquals(5, folder.asked.size)
        folder.stored = { 1 }
        assertNotNull(Playback().pending.awaitWithLive()!!.live)
    }

    @Test
    fun `a drop stops the poller and holds for a new extractor`() {
        folder.stored = { 1 }
        val playback = Playback()
        val rpus = playback.track()
        rpus.read(0..3)
        // An AU of another cut.
        assertEquals(static(1), rpus.read(7..7))
        assertTrue(playback.pending.dropped)
        timing.pollers.single()()
        assertEquals("the poller asked nothing", 1, folder.liveAsked().size)
        assertEquals(static(1), playback.track().read(0..0))
        rpus.release()
        assertTrue(native.live.isEmpty())
    }

    // The lookup.

    @Test
    fun `with the switch off a missing manifest is one question, as before`() {
        folder.stored = { 6 }
        val off = Playback(liveSwitch = false)
        assertNull(off.manifests.liveBuffer)
        assertEquals(static(3), off.track().read(0..2))
        assertEquals(listOf("0 <key>.dvmanifest.json"), folder.asked)
        assertTrue(timing.pollers.isEmpty())
        assertTrue(lines.none { "live" in it })
        assertTrue(lines.none { "edge" in it })
    }

    @Test
    fun `the switch is off by default and read with the manifest folder`() {
        fun manifests(value: String?): ShotListManifests {
            every { DebugSwitches.property(any()) } returns null
            every { DebugSwitches.property(LiveManifestClient.SWITCH) } returns value
            return ShotListManifests.fromSwitches(mockk(relaxed = true), true, "http://folder/dv", true) { OneFile(file) }!!
        }
        mockkObject(DebugSwitches)
        try {
            assertNull(manifests(null).liveBuffer)
            assertNull(manifests("0").liveBuffer)
            val on = manifests("1").liveBuffer
            assertNotNull(on)
            assertNotSame("each player starts with an unknown buffer", on, manifests("1").liveBuffer)
        } finally {
            unmockkObject(DebugSwitches)
        }
        assertEquals("debug.nuvio.dv_manifest_live", LiveManifestClient.SWITCH)
    }

    @Test
    fun `only a 404 for the finished manifest leads to the live question`() {
        folder.stored = { 1 }
        for (status in listOf(403, 500, 503)) {
            folder.finishedStatus = status
            assertNull("$status", Playback().pending.awaitWithLive())
        }
        assertTrue(folder.liveAsked().isEmpty())
        folder.finishedStatus = 404
        folder.finished = "{}"
        assertNull(Playback().pending.awaitWithLive()!!.live)
        assertTrue(folder.liveAsked().isEmpty())
    }

    @Test
    fun `without a header the viewing goes on without a manifest`() {
        val cases = listOf<Pair<String, () -> Unit>>(
            "no live manifest for lookup" to { folder.stored = { null } },
            "(HTTP 503)" to { folder.stored = { 1 }; folder.trouble = { 503 } },
            "could not be fetched: no connection" to { folder.trouble = { 0 } },
        )
        for ((line, setup) in cases) {
            setup()
            val playback = Playback()
            assertEquals(line, static(2), playback.track().read(0..1))
            assertTrue("$line in $lines", line in lines[lines.size - 2])
        }
        assertTrue(timing.pollers.isEmpty())
        assertTrue(native.calls.isEmpty())
    }

    @Test
    fun `an HDR10 track becomes 8_1 with a header alone`() {
        folder.stored = { 0 }
        val playback = Playback()
        val source = ShotListDvRpuSource(fallback, HlgComposer.BT2100, playback.pending, native, Static81DvRpuSource(FakeHdr10PlusNative()), log = { lines += it })
        val prepared = source.prepare(DvSignallingDecision.Target.PROFILE_8_1, facts) as DvRpuSource.Prepared.Ready
        assertTrue(prepared.label, "fallback static 8.1" in prepared.label)
        assertTrue(native.calls.toString(), native.calls.any { it.startsWith("checkProfile81") } && "openLive" in native.calls)
        assertTrue(lines.last(), lines.last().endsWith("look switch on, live"))
        folder.stored = { 6 }
        playback.feed.pollOnce()
        assertEquals("asked from the start: there is no chunk to name", "<key>/live", folder.asked.last().substringAfter(' '))
        assertEquals(version1(), prepared.rpus.read(0..59))
        prepared.rpus.release()

        // A header that is not this track's keeps the track as it was, and nobody polls.
        val other = LiveTitleNative().apply { checkResult = Code.MANIFEST }
        val refused = ShotListDvRpuSource(fallback, HlgComposer.BT2100, Playback().pending, other, Static81DvRpuSource(FakeHdr10PlusNative()), log = {})
        assertTrue(refused.prepare(DvSignallingDecision.Target.PROFILE_8_1, facts) is DvRpuSource.Prepared.Unavailable)
        assertTrue(other.live.isEmpty())
        assertEquals(1, timing.pollers.size)
    }

    @Test
    fun `the log names the live manifest once and never the stream`() {
        folder.stored = { 2 }
        folder.state = { if (timing.now == 0L) "running" else "complete" }
        val playback = Playback()
        val rpus = playback.track()
        playback.track().release()
        timing.now = 15_000
        playback.feed.pollOnce()
        rpus.release()
        assertEquals(
            listOf(
                "live manifest for lookup 9bffb41b7848 opened: 2 chunks, 0.8 s covered, run 01234567, running",
                "live manifest 9bffb41b7848 complete: 2 chunks, 0.8 s covered",
            ),
            lines.filter { it.startsWith("live manifest") },
        )
        assertTrue(lines.toString(), lines.none { "http" in it || Regex("[0-9a-f]{13}").containsMatchIn(it) })
    }

    @Test
    fun `a chunk that comes together with an interrupt is not used`() {
        folder.stored = { 1 }
        val playback = Playback()
        val rpus = playback.track()
        playback.buffered(60_000, playing = false)
        timing.onWait = {
            folder.stored = { 2 }
            playback.feed.pollOnce()
            Thread.currentThread().interrupt()
        }
        val read = rpus.read(0..10)
        assertTrue("the extractor's next read must see it", Thread.interrupted())
        assertEquals(version1().take(10) + static(1), read)
        assertFalse(playback.pending.dropped)
        // The seek that cancelled the load goes on with every chunk.
        rpus.onReset()
        assertEquals(version1().subList(10, 20), rpus.read(10..19))
        rpus.release()
    }

    // Threads.

    /** Threads and no clock: a wait ends by a signal or an interrupt only. [waiting] has each thread that is about to wait. */
    private class ThreadTiming : LiveTiming {
        @Volatile
        var now = 0L
        val pollers = mutableListOf<Thread>()
        val waiting = LinkedBlockingQueue<Thread>()

        /** Runs on a thread whose wait has just ended. */
        @Volatile
        var onAwake: () -> Unit = {}

        override fun nowMs() = now

        override fun await(changed: Condition, ms: Long) {
            waiting += Thread.currentThread()
            changed.await()
            onAwake()
        }

        override fun start(poller: () -> Unit) {
            pollers += thread(isDaemon = true, block = poller)
        }

        fun awaitWaiting(who: Thread) {
            while (waiting.take() !== who) Unit
        }
    }

    @Test(timeout = 30_000)
    fun `an interrupt ends the wait at once, and the seek after it finds the matcher in order`() {
        folder.stored = { 1 }
        val threads = ThreadTiming()
        val playback = Playback(timing = threads)
        val rpus = playback.track()
        playback.buffered(60_000, playing = false)
        var read = emptyList<String>()
        var interrupted = false
        val loader = thread(start = false) {
            rpus.read(0..9)
            // The second AU does not wait again: the load is cancelled.
            read = rpus.read(10..11)
            interrupted = Thread.interrupted()
            rpus.onReset()
            read = read + rpus.read(0..4)
        }
        loader.start()
        threads.awaitWaiting(loader)
        assertTrue(playback.buffer.loaderWaits)
        loader.interrupt()
        loader.join()
        assertEquals(static(2) + version1().take(5), read)
        assertTrue("the extractor's next read must see it", interrupted)
        assertFalse(playback.buffer.loaderWaits)
        assertFalse(playback.pending.dropped)
        rpus.release()
        threads.pollers.single().join()
        assertTrue(summary(), "live: 1 waits at the edge" in summary())
    }

    @Test(timeout = 30_000)
    fun `a chunk from the poller's thread ends the wait`() {
        folder.stored = { 1 }
        val threads = ThreadTiming()
        val playback = Playback(timing = threads)
        val rpus = playback.track()
        playback.buffered(60_000, playing = false)
        var read = emptyList<String>()
        val loader = thread { read = rpus.read(0..59) }
        threads.awaitWaiting(loader)
        folder.stored = { 6 }
        playback.feed.pollOnce()
        loader.join()
        assertEquals(version1(), read)
        rpus.release()
        threads.pollers.single().join()
    }

    @Test(timeout = 30_000)
    fun `a reader that reaches the edge wakes the sleeping poller`() {
        folder.stored = { 1 }
        val asked = CountDownLatch(1)
        folder.onAsked = { if ("after" in it) asked.countDown() }
        val threads = ThreadTiming()
        val playback = Playback(timing = threads)
        val rpus = playback.track()
        threads.awaitWaiting(threads.pollers.single())
        // Its next question was due in second 15; the edge, with a low buffer here, makes it due since second 2.
        threads.now = 5_000
        assertEquals(static(1), rpus.read(0..10).takeLast(1))
        asked.await()
        rpus.release()
        threads.pollers.single().join()
    }

    @Test(timeout = 30_000)
    fun `a release from another thread ends the wait and leaves no thread behind`() {
        folder.stored = { 1 }
        val threads = ThreadTiming()
        val playback = Playback(timing = threads)
        val rpus = playback.track()
        playback.buffered(60_000, playing = false)
        var read = emptyList<String>()
        val loader = thread { read = rpus.read(0..10) }
        threads.awaitWaiting(loader)
        // The reader goes on once its session is closed, so its matcher is gone.
        val released = CountDownLatch(1)
        threads.onAwake = { if (Thread.currentThread() === loader) released.await() }
        rpus.release()
        released.countDown()
        loader.join()
        threads.pollers.single().join()
        assertEquals(static(1), read.takeLast(1))
        assertFalse("a released matcher says nothing about the manifest", playback.pending.dropped)
        assertTrue(native.live.isEmpty())
        // The AU was still under way at the release, and the one summary has it all the same.
        assertEquals(1, lines.count { "AUs from the manifest" in it })
        assertTrue(summary(), "10 AUs from the manifest, 1 from the fallback" in summary())
        assertTrue(summary(), "1 at the live edge" in summary() && "live: 1 waits at the edge" in summary())
    }

    @Test(timeout = 30_000)
    fun `a question under way holds up neither the reader nor its release, and its thread ends with it`() {
        folder.stored = { 2 }
        folder.perAnswer = 1
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        folder.onAsked = {
            if ("after" in it) {
                asked.countDown()
                answer.await()
            }
        }
        val threads = ThreadTiming()
        val playback = Playback(timing = threads)
        val rpus = playback.track()
        // The first answer held one chunk of two, so the poller asks at once.
        asked.await()
        assertEquals(version1().take(10) + static(1), rpus.read(0..10))
        rpus.release()
        assertTrue(threads.pollers.single().isAlive)
        answer.countDown()
        threads.pollers.single().join()
        assertTrue(lines.none { "poll failed" in it })
        assertEquals(2, folder.liveAsked().size)
    }
}
