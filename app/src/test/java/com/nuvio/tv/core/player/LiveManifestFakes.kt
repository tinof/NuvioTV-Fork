package com.nuvio.tv.core.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.nuvio.tv.core.player.DoviRpuBuilder.AuVerdict
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.L1
import com.nuvio.tv.core.player.DoviRpuBuilder.LiveManifestHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.LiveProgress
import com.nuvio.tv.core.player.DoviRpuBuilder.ManifestHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.MatcherHandle
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import com.nuvio.tv.core.player.DoviRpuBuilder.QualityClass
import com.nuvio.tv.core.player.DoviRpuBuilder.RejectReason
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition

// Stand-ins for the live manifest tests (ROADMAP DV4.21): a clock, a server and a library, none of which waits.

/**
 * A clock that moves only when a wait asks for it, so a test runs on one thread. [onWait] is what the rest of the
 * world does meanwhile: the poller, the server, the player.
 */
internal class FakeLiveTiming : LiveTiming {
    var now = 0L
    var onWait: () -> Unit = {}
    var awaits = 0
    val pollers = ArrayDeque<() -> Unit>()

    override fun nowMs() = now

    override fun await(changed: Condition, ms: Long) {
        if (Thread.interrupted()) throw InterruptedException()
        check(++awaits < 100_000) { "a wait that nothing ends" }
        now += ms
        onWait()
    }

    override fun start(poller: () -> Unit) {
        pollers += poller
    }
}

/** Runs each task at once, on the caller's thread. */
internal class DirectExecutor : AbstractExecutorService() {
    override fun execute(command: Runnable) = command.run()
    override fun shutdown() {}
    override fun shutdownNow(): List<Runnable> = emptyList()
    override fun isShutdown() = false
    override fun isTerminated() = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
}

/**
 * The manifest folder as the subtitles add-on serves it (`dovi/live_routes.py`): the finished manifest once there is
 * one, and the live part with its header, [stored] chunks and the state. [asked] is every question, with the time.
 */
internal class FakeLiveFolder(private val timing: LiveTiming) : DataSource.Factory {
    var finished: String? = null
    /** The chunks there are now, or null for no live manifest at all. */
    var stored: () -> Int? = { null }
    var state: () -> String = { "running" }
    var run = "0123456789abcdef"
    /** At most this many chunks in one answer. */
    var perAnswer = 1_000
    /** The first chunk of an answer to a question for the ones from this index. */
    var firstOf: (Int) -> Int = { it }
    /** What a live question gets instead of an answer: an HTTP status, or 0 for no connection. */
    var trouble: () -> Int? = { null }
    var finishedStatus = 404
    var onAsked: (String) -> Unit = {}
    val asked = mutableListOf<String>()

    fun liveAsked() = asked.filter { "live" in it }

    override fun createDataSource(): DataSource = object : BaseDataSource(true) {
        private var body = ByteArray(0)
        private var position = 0

        override fun open(dataSpec: DataSpec): Long {
            // The key itself is of no interest; the tests have one file.
            val question = dataSpec.uri.toString().removePrefix("$BASE/").replace(Regex("^[0-9a-f]{64}"), "<key>")
            synchronized(asked) { asked += "${timing.nowMs()} $question" }
            onAsked(question)
            body = answer(question, dataSpec).toByteArray()
            position = 0
            return body.size.toLong()
        }

        private fun answer(question: String, dataSpec: DataSpec): String {
            fun refuse(status: Int): Nothing =
                throw HttpDataSource.InvalidResponseCodeException(status, null, null, emptyMap(), dataSpec, ByteArray(0))
            if (question == "<key>.dvmanifest.json") return finished ?: refuse(finishedStatus)
            when (val status = trouble()) {
                null -> Unit
                0 -> throw IOException("no connection")
                else -> refuse(status)
            }
            val total = stored() ?: refuse(404)
            val after = question.substringAfter("?after=", "").toIntOrNull()
            val first = firstOf(if (after == null) 0 else after + 1)
            val indexes = (first until total).take(perAnswer)
            val header = if (after == null) """, "header": $HEADER""" else ""
            return """{"run": "$run", "state": "${state()}", "chunks_total": $total, "covered_to": ${total * 10}, """ +
                """"covered_seconds": ${total * 0.4}$header, "chunks": [${indexes.joinToString(", ", transform = ::chunk)}]}"""
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= body.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, body.size - position)
            System.arraycopy(body, position, buffer, offset, count)
            position += count
            return count
        }

        override fun getUri(): Uri? = null
        override fun close() {}
    }

    companion object {
        const val BASE = "http://folder/dv"
        const val HEADER = """{"format": "hdr-analyze.live-manifest", "version": 1}"""

        fun chunk(index: Int): String = """{"format": "hdr-analyze.live-chunk", "version": 1, "index": $index, "last": false}"""
    }
}

/** A file of [bytes] for the identity reads. */
internal class OneFile(private val bytes: ByteArray) : DataSource.Factory {
    override fun createDataSource(): DataSource = object : BaseDataSource(false) {
        private var position = 0

        override fun open(dataSpec: DataSpec): Long {
            position = dataSpec.position.toInt()
            return (bytes.size - position).toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, bytes.size - position)
            System.arraycopy(bytes, position, buffer, offset, count)
            position += count
            return count
        }

        override fun getUri(): Uri? = null
        override fun close() {}
    }
}

/**
 * A title of [pictures] pictures, whose pts is their number, in shots of five that each start with a keyframe, two
 * shots to a chunk. Its matcher follows hdr-analyze's `docs/LIVE_MANIFEST.md`: it waits for a keyframe after a start,
 * a seek and a skip, answers `Pending` past the chunks it has, and rejects an AU that does not follow the last one, which
 * is what a caller gets that goes on after `Pending` without a skip.
 */
internal class LiveTitleNative(private val pictures: Int = 60) : FakePlaybackManifestNative() {
    private class Matcher(var chunks: Int, var expected: Int? = null, var rejected: Boolean = false)

    private val matchers = HashMap<Long, Matcher>()
    /** What the library says to a chunk with this index instead of taking it. */
    val refusals = HashMap<Int, Code>()
    /** Runs after the matcher answered `Pending`, before the caller sees it. */
    var onPending: () -> Unit = {}

    private val lastChunk get() = (pictures - 1) / PER_CHUNK

    override fun createMatcher(manifest: ManifestHandle): Outcome<MatcherHandle> = super.createMatcher(manifest).also {
        if (it is Outcome.Ok) matchers[it.value.value] = Matcher(lastChunk + 1)
    }

    override fun openLive(header: ByteArray): Outcome<LiveManifestHandle> = super.openLive(header).also {
        if (it is Outcome.Ok) matchers[it.value.value] = Matcher(0)
    }

    override fun append(live: LiveManifestHandle, chunk: ByteArray): Outcome<LiveProgress> {
        val index = INDEX.find(String(chunk))!!.groupValues[1].toInt()
        calls += "append ${live.value} $index"
        val matcher = matchers.getValue(live.value)
        refusals[index]?.let { return Outcome.Failed(it) }
        if (index < matcher.chunks) return Outcome.Failed(Code.LIVE_CHUNK_HELD)
        if (index > matcher.chunks) return Outcome.Failed(Code.LIVE_CHUNK_GAP)
        matcher.chunks++
        return Outcome.Ok(LiveProgress(matcher.chunks * PER_CHUNK.toLong(), matcher.chunks.toLong(), index == lastChunk))
    }

    override fun next(matcher: MatcherHandle, pts: Long, data: ByteArray, offset: Int, length: Int, laced: Boolean): Outcome<AuVerdict> {
        calls += "next ${matcher.value} $pts"
        val state = matchers.getValue(matcher.value)
        val picture = pts.toInt()
        if (state.expected != null && state.expected != picture) state.rejected = true
        if (state.rejected) return Outcome.Ok(AuVerdict.Rejected(RejectReason.ORDER, pts))
        if (picture >= state.chunks * PER_CHUNK) return Outcome.Ok(AuVerdict.Pending).also { onPending() }
        if (state.expected == null && picture % PER_SHOT != 0) return Outcome.Ok(AuVerdict.Fallback)
        state.expected = picture + 1
        val shot = picture / PER_SHOT
        return Outcome.Ok(AuVerdict.Inject(L1(shot, shot + 1, shot + 2), picture % PER_SHOT == 0, shot, QualityClass.FULL))
    }

    override fun skipPending(matcher: MatcherHandle): Code = super.skipPending(matcher).also { matchers.getValue(matcher.value).expected = null }

    override fun reset(matcher: MatcherHandle): Code = super.reset(matcher).also { matchers.getValue(matcher.value).expected = null }

    companion object {
        const val PER_SHOT = 5
        const val PER_CHUNK = 10
        private val INDEX = Regex(""""index": (\d+)""")
    }
}
