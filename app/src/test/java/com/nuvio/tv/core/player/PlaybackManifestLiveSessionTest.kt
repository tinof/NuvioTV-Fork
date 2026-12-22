package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Handle
import com.nuvio.tv.core.player.DoviRpuBuilder.HlgComposer
import com.nuvio.tv.core.player.DoviRpuBuilder.L1
import com.nuvio.tv.core.player.DoviRpuBuilder.LiveManifestHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.LiveProgress
import com.nuvio.tv.core.player.DoviRpuBuilder.ManifestHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.MatcherHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.QualityClass
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlaybackManifestSession.openLive] (ROADMAP DV4.20) on a stand-in for libnuvio_rpu.so. That the joined chunks
 * give the finished manifest's verdicts and RPUs is `cargo test`'s to show (`native/rpu_builder/src/live_tests.rs`).
 */
class PlaybackManifestLiveSessionTest {

    private val digest = ByteArray(DoviRpuBuilder.DIGEST_BYTES)
    private val au = ByteArray(4)
    private val pending = Outcome.Ok(AuVerdict.Pending)
    private val released = Outcome.Failed(Code.UNKNOWN_HANDLE)

    private fun inject(shot: Int) = Outcome.Ok(AuVerdict.Inject(L1(0, 1000, 3000), sceneRefresh = false, shot = shot, quality = QualityClass.FULL))

    private fun openLive(native: PlaybackManifestNative, applyLook: Boolean = true): PlaybackManifestSession =
        (PlaybackManifestSession.openLive("{}".toByteArray(), native, applyLook) as Outcome.Ok).value

    private fun PlaybackManifestSession.next(pts: Long) = next(pts, au, 0, au.size, laced = false)

    private fun chunk(index: Int) = "$index".toByteArray()

    @Test
    fun `a live session is one handle, released once, after its builder`() {
        val native = FakePlaybackManifestNative()
        val session = openLive(native)
        assertEquals("no matcher of its own", listOf("openLive"), native.calls)
        assertEquals(Outcome.Ok(Handle(2)), session.builder())
        session.close()
        assertEquals(listOf(2L, 1L), native.released)
        assertTrue(native.live.isEmpty())
        session.close()
        assertEquals("a second close releases nothing", listOf(2L, 1L), native.released)
    }

    @Test
    fun `a header the library refuses opens nothing`() {
        val native = FakePlaybackManifestNative().apply { openLiveResult = Code.MANIFEST }
        assertEquals(Outcome.Failed(Code.MANIFEST), PlaybackManifestSession.openLive("{}".toByteArray(), native))
        assertTrue(native.live.isEmpty())
        // On the JVM the library is missing.
        assertEquals(Outcome.Failed(Code.UNAVAILABLE), PlaybackManifestSession.openLive("{}".toByteArray()))
    }

    @Test
    fun `the checks, the look and the shots take the live handle, before any chunk`() {
        val native = FakePlaybackManifestNative().apply { look = "auto" }
        val session = openLive(native)
        assertEquals(Code.OK, session.checkSource(1000, digest, digest, digest))
        assertEquals(Code.OK, session.checkTrack(digest, 3840, 2160, 1, 1000))
        assertEquals(Code.OK, session.checkComposer(HlgComposer.BT2100))
        assertEquals(Code.OK, session.checkProfile81())
        assertEquals("look auto selected", session.lookDescription())
        assertEquals(PlaybackManifestSession.ShotOutput.GRADED, session.shotOutput())
        assertTrue(session.renderShot(3, L1(7, 900, 2900)) is Outcome.Ok)
        assertTrue(session.upgradeCmV40(3, au, 0, au.size, DoviRpuBuilder.PRIMARIES_SAFE_DEFAULT, 1) is Outcome.Ok)
        assertEquals(
            listOf(
                "openLive", "checkSource 1 1000", "checkTrack 1 3840x2160 1/1000", "checkComposer 1 BT2100", "checkProfile81 1",
                "lookName 1", "createBuilder 1", "renderManifest 2 3 7/900/2900", "upgradeLook 1 3 0+4 -1 1",
            ),
            native.calls,
        )
        session.close()

        // The look switch works as for a finished manifest.
        val off = FakePlaybackManifestNative().apply { look = "auto" }
        val measured = openLive(off, applyLook = false)
        assertEquals(PlaybackManifestSession.ShotOutput.MEASURED_L1, measured.shotOutput())
        measured.renderShot(3, L1(7, 900, 2900))
        assertEquals("render 2 7/900/2900", off.calls.last())
        measured.close()
    }

    @Test
    fun `the digest of a live session is its header's`() {
        val header = """{"format":"hdr-analyze.live-manifest"}""".toByteArray()
        val native = FakePlaybackManifestNative().apply { appends += Outcome.Ok(LiveProgress(240, 1, complete = false)) }
        val session = (PlaybackManifestSession.openLive(header, native) as Outcome.Ok).value
        assertEquals(PlaybackManifestSession.digestOf(header), session.digest)
        session.append(chunk(0))
        assertEquals("a chunk does not change it", PlaybackManifestSession.digestOf(header), session.digest)
        session.close()
    }

    @Test
    fun `a pending AU is no failure and gets its verdict after a chunk`() {
        val native = FakePlaybackManifestNative()
        val session = openLive(native)
        native.verdicts += listOf(pending, pending, inject(0), pending)
        native.appends += Outcome.Ok(LiveProgress(240, 1, complete = false))
        assertEquals(pending, session.next(0))
        assertEquals("asked again", pending, session.next(0))
        assertEquals(Outcome.Ok(LiveProgress(240, 1, complete = false)), session.append(chunk(0)))
        assertEquals(inject(0), session.next(0))
        assertEquals(pending, session.next(42))
        assertEquals(
            listOf("next 1 0 0+4 false", "next 1 0 0+4 false", "append 1 0", "next 1 0 0+4 false", "next 1 42 0+4 false"),
            native.calls.drop(1),
        )
        session.close()
    }

    @Test
    fun `a skip reaches the matcher, and the next AU is asked`() {
        val native = FakePlaybackManifestNative()
        val session = openLive(native)
        native.verdicts += listOf(pending, Outcome.Ok(AuVerdict.Fallback))
        assertEquals(pending, session.next(0))
        assertEquals(Code.OK, session.skipPending())
        assertEquals(Outcome.Ok(AuVerdict.Fallback), session.next(42))
        assertEquals(listOf("next 1 0 0+4 false", "skip 1", "next 1 42 0+4 false"), native.calls.drop(1))
        native.skipResult = Code.PANIC
        assertEquals(Code.PANIC, session.skipPending())
        session.close()
    }

    @Test
    fun `the edge moves with each chunk until the last one`() {
        val native = FakePlaybackManifestNative()
        val session = openLive(native)
        assertEquals(0L, session.coveredTo)
        assertFalse(session.isComplete)
        native.appends += listOf(
            Outcome.Ok(LiveProgress(240, 1, complete = false)),
            Outcome.Ok(LiveProgress(251, 2, complete = true)),
        )
        session.append(chunk(0))
        assertEquals(240L, session.coveredTo)
        assertFalse(session.isComplete)
        session.append(chunk(1))
        assertEquals(251L, session.coveredTo)
        assertTrue(session.isComplete)
        session.close()
        assertEquals("kept for the log", 251L, session.coveredTo)
        assertTrue(session.isComplete)
    }

    @Test
    fun `a refused chunk changes nothing and is not sticky`() {
        for (refusal in listOf(Code.LIVE_CHUNK_HELD, Code.LIVE_CHUNK_GAP, Code.MANIFEST, Code.BAD_ARGUMENT)) {
            val native = FakePlaybackManifestNative()
            val session = openLive(native)
            native.appends += listOf(
                Outcome.Ok(LiveProgress(240, 1, complete = false)),
                Outcome.Failed(refusal),
                Outcome.Ok(LiveProgress(480, 2, complete = false)),
            )
            native.verdicts += listOf(inject(0), inject(1))
            session.append(chunk(0))
            assertEquals(Outcome.Failed(refusal), session.append(chunk(9)))
            assertEquals("$refusal", 240L, session.coveredTo)
            assertEquals("$refusal", inject(0), session.next(0))
            assertEquals("$refusal", Outcome.Ok(LiveProgress(480, 2, complete = false)), session.append(chunk(1)))
            assertEquals("$refusal", inject(1), session.next(42))
            session.close()
        }
    }

    @Test
    fun `any other failure of a chunk or an AU is sticky for both`() {
        for (code in listOf(Code.PANIC, Code.JNI_FAILURE, Code.UNKNOWN_HANDLE, Code.UNAVAILABLE, Code.UNKNOWN)) {
            val native = FakePlaybackManifestNative()
            val failure = Outcome.Failed(code)
            val byChunk = openLive(native)
            native.appends += failure
            assertEquals(failure, byChunk.append(chunk(0)))
            val byAu = openLive(native)
            native.verdicts += failure
            assertEquals(failure, byAu.next(0))
            // From here a session answers the failure without asking the library.
            val asked = native.calls.size
            for (session in listOf(byChunk, byAu)) {
                assertEquals(failure, session.append(chunk(1)))
                assertEquals(failure, session.next(42))
                assertEquals(code, session.skipPending())
                assertEquals(code, session.reset())
            }
            assertEquals("$code", asked, native.calls.size)
            byChunk.close()
            byAu.close()
            assertTrue(native.live.isEmpty())
        }
    }

    @Test
    fun `a finished manifest takes no chunk and is complete`() {
        val native = FakePlaybackManifestNative()
        val session = (PlaybackManifestSession.open("{}".toByteArray(), native) as Outcome.Ok).value
        val asked = native.calls.size
        assertEquals(released, session.append(chunk(0)))
        assertEquals("the library is not asked", asked, native.calls.size)
        assertTrue(session.isComplete)
        assertNull(session.coveredTo)
        native.verdicts += inject(0)
        assertEquals("not sticky", inject(0), session.next(0))
        session.close()
        assertEquals(listOf(2L, 1L), native.released)
    }

    @Test
    fun `after close a live session reaches no native`() {
        val native = FakePlaybackManifestNative()
        val session = openLive(native)
        session.close()
        val asked = native.calls.size
        assertEquals(released, session.append(chunk(0)))
        assertEquals(released, session.next(0))
        assertEquals(Code.UNKNOWN_HANDLE, session.skipPending())
        assertEquals(Code.UNKNOWN_HANDLE, session.reset())
        assertEquals(Code.UNKNOWN_HANDLE, session.checkSource(1000, digest, digest, digest))
        assertEquals(released, session.builder())
        assertEquals(asked, native.calls.size)
    }

    /**
     * One AU is inside the library when a chunk and a close come from two other threads: both must stand at the
     * session's lock, which a thread's state shows without a clock.
     */
    @Test(timeout = 30_000)
    fun `a chunk and a close wait for the AU that is in the library`() {
        val inLibrary = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val native = object : FakePlaybackManifestNative() {
            override fun next(matcher: MatcherHandle, pts: Long, data: ByteArray, offset: Int, length: Int, laced: Boolean): Outcome<AuVerdict> {
                inLibrary.countDown()
                answer.await()
                return super.next(matcher, pts, data, offset, length, laced)
            }
        }
        val progress = Outcome.Ok(LiveProgress(240, 1, complete = false))
        native.verdicts += pending
        native.appends += progress
        val session = openLive(native)
        var verdict: Outcome<AuVerdict>? = null
        var appended: Outcome<LiveProgress>? = null
        val reader = thread { verdict = session.next(0) }
        inLibrary.await()
        val appender = thread { appended = session.append(chunk(0)) }
        val closer = thread { session.close() }
        for (waiting in listOf(appender, closer)) {
            while (waiting.state != Thread.State.BLOCKED) {
                check(waiting.isAlive) { "a call went past an AU that is in the library" }
                Thread.yield()
            }
        }
        answer.countDown()
        listOf(reader, appender, closer).forEach { it.join() }

        assertEquals(pending, verdict)
        // The lock lets either of the two in first.
        val afterTheAu = if (appended == progress) listOf("append 1 0") else emptyList()
        assertEquals(if (appended == progress) progress else released, appended)
        assertEquals(listOf("openLive", "next 1 0 0+4 false") + afterTheAu, native.calls)
        assertEquals(listOf(1L), native.released)
    }

    /**
     * A live manifest of ten pictures per chunk, which goes on for as long as chunks come. It counts the calls that
     * overlap another one, or come after the release.
     */
    private class TenPerChunk : FakePlaybackManifestNative() {
        private val busy = AtomicBoolean()
        val misuses = AtomicInteger()
        var chunks = 0

        private fun <T> alone(handle: Long, call: () -> T): T {
            if (!busy.compareAndSet(false, true) || handle !in live) misuses.incrementAndGet()
            return call().also { busy.set(false) }
        }

        override fun append(live: LiveManifestHandle, chunk: ByteArray): Outcome<LiveProgress> = alone(live.value) {
            val index = String(chunk).toInt()
            when {
                index < chunks -> Outcome.Failed(Code.LIVE_CHUNK_HELD)
                index > chunks -> Outcome.Failed(Code.LIVE_CHUNK_GAP)
                else -> {
                    chunks++
                    Outcome.Ok(LiveProgress(chunks * 10L, chunks.toLong(), complete = false))
                }
            }
        }

        override fun next(matcher: MatcherHandle, pts: Long, data: ByteArray, offset: Int, length: Int, laced: Boolean): Outcome<AuVerdict> =
            alone(matcher.value) {
                val shot = (pts / 10).toInt()
                Outcome.Ok(
                    if (shot >= chunks) AuVerdict.Pending
                    else AuVerdict.Inject(L1(0, 1000, 3000), sceneRefresh = pts % 10 == 0L, shot = shot, quality = QualityClass.FULL)
                )
            }

        override fun release(manifest: ManifestHandle): Code = alone(manifest.value) { super.release(manifest) }
    }

    /**
     * One thread reads AUs and asks again while an answer is pending, a second appends a chunk each time the first
     * stands at the edge, and a third closes the session in the middle of a chunk. Every wait ends by one of the
     * other two, never by time.
     */
    @Test(timeout = 30_000)
    fun `chunks arrive while AUs are read, and a close from a third thread ends both`() {
        val native = TenPerChunk()
        val session = openLive(native)
        val atTheEdge = Semaphore(0)
        val readEnough = CountDownLatch(1)
        val answers = mutableListOf<AuVerdict>()
        var readerEnd: Outcome<AuVerdict>? = null
        var appenderEnd: Outcome<LiveProgress>? = null

        val reader = thread {
            var askedFor = -1L
            while (true) {
                val pts = answers.size.toLong()
                val outcome = session.next(pts)
                if (outcome !is Outcome.Ok) {
                    readerEnd = outcome
                    break
                }
                if (outcome.value == AuVerdict.Pending) {
                    if (askedFor != pts) atTheEdge.release()
                    askedFor = pts
                    Thread.yield()
                } else {
                    answers += outcome.value
                    if (answers.size == 55) readEnough.countDown()
                }
            }
            // The appender may stand at an edge that the reader never reached.
            atTheEdge.release()
        }
        val appender = thread {
            var index = 0
            while (true) {
                atTheEdge.acquire()
                val outcome = session.append(chunk(index++))
                if (outcome !is Outcome.Ok) {
                    appenderEnd = outcome
                    break
                }
            }
        }
        val closer = thread {
            readEnough.await()
            session.close()
        }
        listOf(reader, appender, closer).forEach { it.join() }

        assertEquals(released, readerEnd)
        assertEquals(released, appenderEnd)
        assertTrue("${answers.size}", answers.size >= 55)
        for ((pts, answer) in answers.withIndex()) {
            assertEquals("pts $pts", pts / 10, (answer as AuVerdict.Inject).shot)
        }
        assertEquals("overlapping calls, or calls after the release", 0, native.misuses.get())
        assertEquals(listOf(1L), native.released)
        assertEquals(native.chunks * 10L, session.coveredTo)
    }
}
