package com.nuvio.tv.core.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The clock, the waiting and the thread of the live client, so that its tests need no real time. */
internal interface LiveTiming {
    /** A clock that only goes forward. */
    fun nowMs(): Long

    /** Waits until [changed] is signalled, at most [ms]. The caller holds its lock and checks again what it waits for. */
    @Throws(InterruptedException::class)
    fun await(changed: Condition, ms: Long)

    /** Runs [poller] on a thread of its own. */
    fun start(poller: () -> Unit)

    object Real : LiveTiming {
        override fun nowMs(): Long = System.nanoTime() / 1_000_000

        override fun await(changed: Condition, ms: Long) {
            changed.await(ms, TimeUnit.MILLISECONDS)
        }

        override fun start(poller: () -> Unit) {
            Thread(poller, "dv-manifest-live").apply { isDaemon = true }.start()
        }
    }
}

/** How often a live manifest is asked for its next chunks (ROADMAP DV4.21). */
internal object LivePace {
    /** While a reader stands at the edge, or stood there within [LATELY_MS]. */
    const val NEAR_MS = 2_000L
    const val FAR_MS = 15_000L
    const val LATELY_MS = 30_000L

    fun isNear(nowMs: Long, waiting: Boolean, edgeAtMs: Long?): Boolean =
        waiting || (edgeAtMs != null && nowMs - edgeAtMs < LATELY_MS)

    /** The time until the next question, 0 or less when it is due; [polledAtMs] is when the last one was answered or failed. */
    fun untilNextPollMs(nowMs: Long, polledAtMs: Long, near: Boolean): Long =
        polledAtMs + (if (near) NEAR_MS else FAR_MS) - nowMs
}

/**
 * One playback's live manifest (ROADMAP DV4.21): its header, every chunk received so far, and the poller that asks
 * for more. It belongs to the playback's [ShotListManifests.Pending], so an extractor made again for the same file
 * reads the same chunks and keeps the same poller.
 *
 * - **Who runs it.** The poller has a thread of its own while at least one [LiveManifestReader] is attached and the
 *   manifest can still grow. It fetches and stores, and never touches a manifest session: each reader takes the
 *   chunks into its own session on its own loading thread.
 * - **When it stops.** At the last chunk of a complete or stopped analysis, at a chunk that cannot be used, when the
 *   track drops the manifest, and with the last reader (the next one starts it again). A question that is under
 *   way ends with its body or its timeouts, and its thread with it.
 * - **What stays.** Nothing that goes wrong here takes a chunk back that a reader may use: the finished shots stay.
 *   A question that fails is asked again at the same pace.
 *
 * [lock] guards every field and is never held during a request, a log line or a call into a session. A thread that
 * waits on [changed] gives it up meanwhile.
 */
@UnstableApi
internal class LiveManifestFeed(
    /** The first 12 digits of the `lookup_key`, for the log. */
    private val key: String,
    val header: ByteArray,
    first: LiveManifestAnswer,
    private val source: Source,
    val buffer: LiveEdgeBuffer,
    val timing: LiveTiming,
    private val log: (String) -> Unit,
) {
    fun interface Source {
        /** The chunks after chunk [after], or from the first one; stops with an exception once [cancelled]. */
        @Throws(IOException::class)
        fun ask(after: Int?, cancelled: () -> Boolean): LiveManifestAnswer
    }

    private val lock = ReentrantLock()
    private val changed: Condition = lock.newCondition()
    private val run = first.run

    // The place of a chunk is its index.
    private val chunks = ArrayList<ByteArray>()
    private var coveredSeconds = 0.0
    private var ended = false
    private var readers = 0
    private var waiting = 0
    private var edgeAtMs: Long? = null
    private var polling = false
    private var polledAtMs = 0L
    private var askAtOnce = false
    private var gapAsked = false
    private var failing = false

    init {
        log(
            "live manifest for lookup $key opened: ${first.chunksTotal} chunks, ${seconds(first.coveredSeconds)} covered, " +
                "run ${first.run.take(RUN_DIGITS)}, ${first.state.name.lowercase(Locale.ROOT)}"
        )
        update { take(first) }
    }

    /** A reader more: the poller runs while there is one. */
    fun attach() {
        val start = lock.withLock {
            readers++
            (!ended && !polling).also { if (it) polling = true }
        }
        if (start) timing.start(::poll)
    }

    /** The reader is gone. Its own wait ends too, when another thread closes it. */
    fun detach() = update {
        readers--
        null
    }

    /** No reader wants the manifest any more: a track dropped it. */
    fun drop() = update {
        ended = true
        null
    }

    /** The chunks from [index] on that are here. */
    fun chunksFrom(index: Int): List<ByteArray> = lock.withLock {
        if (index >= chunks.size) emptyList() else chunks.subList(index, chunks.size).toList()
    }

    /** The library does not take chunk [index]: the shots before it stay, and nothing after it can be used. */
    fun refuse(index: Int, code: DoviRpuBuilder.Code) = update {
        if (index < chunks.size) chunks.subList(index, chunks.size).clear()
        giveUp("chunk $index refused: $code")
    }

    /**
     * Waits for chunk [index] on a reader's thread, for as long as [goOn], which is asked again every
     * [LiveEdgeBuffer.CHECK_MS]. Whether the chunk is here; false also once no more chunks will come. A chunk that
     * arrived before the call counts: it is looked for under the lock that stores it.
     */
    @Throws(InterruptedException::class)
    fun awaitChunk(index: Int, goOn: () -> Boolean): Boolean = lock.withLock {
        val now = timing.nowMs()
        // The poller may be asleep at the slow pace.
        if (!LivePace.isNear(now, waiting > 0, edgeAtMs)) changed.signalAll()
        edgeAtMs = now
        waiting++
        try {
            while (chunks.size <= index && !ended && goOn()) timing.await(changed, LiveEdgeBuffer.CHECK_MS)
            chunks.size > index
        } finally {
            waiting--
            edgeAtMs = timing.nowMs()
        }
    }

    private fun poll() {
        while (awaitNextPoll()) pollOnce()
    }

    /** Waits until the next question is due; false when there is none to ask, and then the poller is over. */
    private fun awaitNextPoll(): Boolean = lock.withLock {
        while (true) {
            val wait = untilNextPollMs() ?: break
            if (wait <= 0) return true
            try {
                timing.await(changed, wait)
            } catch (e: InterruptedException) {
                // Nothing here interrupts the poller; whoever does wants its thread to end.
                ended = true
            }
        }
        // Under the lock that attach takes: a new reader starts the next poller, or finds this one still at work.
        polling = false
        false
    }

    /** The time until the next question, 0 or less when it is due, or null when there is none to ask. */
    internal fun untilNextPollMs(): Long? = lock.withLock {
        val now = timing.nowMs()
        when {
            ended || readers == 0 -> null
            askAtOnce -> 0
            else -> LivePace.untilNextPollMs(now, polledAtMs, LivePace.isNear(now, waiting > 0, edgeAtMs))
        }
    }

    /** One question and what its answer changes. */
    internal fun pollOnce() {
        val held = lock.withLock { chunks.size }
        try {
            val answer = source.ask(if (held == 0) null else held - 1) { lock.withLock { ended || readers == 0 } }
            update { take(answer) }
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            // 400 is a question the server will never answer; 404 and 503 may pass.
            update { if (e.responseCode == 400 && !ended) giveUp("HTTP 400") else failed("HTTP ${e.responseCode}") }
        } catch (e: IOException) {
            update { failed(e.message) }
        } catch (e: RuntimeException) {
            // An exception that leaves this thread would end the app.
            update { if (ended) null else giveUp("the poll failed: $e") }
        }
    }

    // Below: under the lock. Each returns the line to log, if any.

    private fun take(answer: LiveManifestAnswer): String? {
        polledAtMs = timing.nowMs()
        askAtOnce = false
        failing = false
        if (ended) return null
        // Its chunks may be cut at other pictures, so none of them fits behind the ones here.
        if (answer.run != run) return giveUp("the server has another run (${answer.run.take(RUN_DIGITS)})")
        val before = chunks.size
        for (chunk in answer.chunks) {
            if (chunk.index < chunks.size) continue
            if (chunk.index > chunks.size) {
                if (gapAsked) return giveUp("chunk ${chunks.size} is missing")
                gapAsked = true
                askAtOnce = true
                return null
            }
            chunks += chunk.json
            gapAsked = false
        }
        coveredSeconds = answer.coveredSeconds
        if (chunks.size < answer.chunksTotal) {
            // One answer holds a part. An answer that brought nothing is no reason to ask again at once.
            askAtOnce = chunks.size > before
            return null
        }
        return when (answer.state) {
            LiveManifestAnswer.State.RUNNING -> null
            LiveManifestAnswer.State.COMPLETE -> end("complete")
            LiveManifestAnswer.State.STOPPED -> end("stopped before its end, its finished shots stay in use")
        }
    }

    private fun failed(reason: String?): String? {
        polledAtMs = timing.nowMs()
        askAtOnce = false
        // A question cut short because nobody reads any more did not fail; of a row of failures the first is logged.
        if (ended || readers == 0 || failing) return null
        failing = true
        return "live manifest $key: a poll failed ($reason) and is tried again"
    }

    private fun giveUp(reason: String): String = end("given up ($reason), its finished shots stay in use")

    private fun end(how: String): String {
        ended = true
        return "live manifest $key $how: ${chunks.size} chunks, ${seconds(coveredSeconds)} covered"
    }

    private fun seconds(value: Double): String = "%.1f s".format(Locale.ROOT, value)

    /** Changes the state under the lock, wakes the poller and every waiting reader, and logs outside the lock. */
    private inline fun update(change: () -> String?) {
        val line = lock.withLock { change().also { changed.signalAll() } }
        if (line != null) log(line)
    }

    private companion object {
        const val RUN_DIGITS = 8
    }
}
