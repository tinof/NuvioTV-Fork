package com.nuvio.tv.core.player

import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.player.DoviRpuBuilder.Code
import com.nuvio.tv.core.player.DoviRpuBuilder.Outcome
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the player's thread and the loading thread tell each other while a live manifest plays (ROADMAP DV4.21).
 * Neither ever waits for the other: both sides read values.
 *
 * - The player's thread says how much is buffered ahead of the position ([publish]): on its 500 ms tick and at
 *   every player event, a seek and a pause included. The loading thread asks [hasTimeToWait].
 * - The loading thread says that it stands at the edge ([loaderWaits]), so that nothing takes a loader that waits
 *   on purpose for a slow line.
 *
 * One per player, so a new playback starts with an unknown buffer.
 */
internal class LiveEdgeBuffer(private val nowMs: () -> Long = LiveTiming.Real::nowMs) {

    private class Level(val aheadMs: Long, val playing: Boolean, val atMs: Long)

    @Volatile
    private var level: Level? = null
    private val waits = AtomicInteger()

    /** Whether a loading thread waits for a chunk now. */
    val loaderWaits: Boolean get() = waits.get() > 0

    /**
     * On the player's thread. [ready] is false while the player buffers, has not drawn its first picture or has
     * nothing to play: then a wait could hold back what it needs to start, whatever is buffered, so the level is
     * unknown.
     */
    fun publish(ready: Boolean, playing: Boolean, positionMs: Long, bufferedMs: Long) {
        level = if (ready) Level(bufferedMs - positionMs, playing, nowMs()) else null
    }

    /**
     * Whether the loading thread may wait: the player has at least [MIN_AHEAD_MS] ahead of its position now. While it
     * plays the published level has shrunk by its age since, and one older than [MAX_AGE_MS] says nothing. Paused,
     * nothing drains.
     */
    fun hasTimeToWait(): Boolean {
        val level = level ?: return false
        if (!level.playing) return level.aheadMs >= MIN_AHEAD_MS
        val age = nowMs() - level.atMs
        return age <= MAX_AGE_MS && level.aheadMs - age >= MIN_AHEAD_MS
    }

    internal fun waitStarts() {
        waits.incrementAndGet()
    }

    internal fun waitEnds() {
        waits.decrementAndGet()
    }

    companion object {
        /** Below this much buffered video the loading thread goes on with the fallback instead of waiting. */
        const val MIN_AHEAD_MS = 15_000L
        const val MAX_AGE_MS = 2_000L

        /** How often a wait looks at the buffer again. */
        const val CHECK_MS = 250L
    }
}

/**
 * One track's place in a [LiveManifestFeed] (ROADMAP DV4.21): it takes the feed's chunks into the track's [session]
 * and, at the edge, waits for the next one while that is safe. All on the extractor's loading thread, except that
 * another thread may [close] it.
 *
 * [onPending] is asked when the matcher answers `Pending`. It first takes the chunks that are here. Without a new
 * one it waits, with no lock held but the feed's, which the wait gives up: the poller stores its chunk under that
 * lock, and the session's own lock stays free. The wait ends with the next chunk, or without it as soon as
 *
 * - [LiveEdgeBuffer.hasTimeToWait] says no, looked at every [LiveEdgeBuffer.CHECK_MS]: one extractor reads picture
 *   and sound, so a wait holds back both, and the 15 s keep it from ever becoming a stall. Only what is buffered
 *   counts, not the saved buffer setting: with a player that never holds 15 s (its buffer settings, or a title
 *   whose 15 s do not fit the buffer's memory) no wait starts. That is fine: the edge then gets the fallback at
 *   once;
 * - no chunk will come: the analysis is complete or stopped, the feed gave up, or a track dropped the manifest;
 * - the thread is interrupted, as Media3 does to a load that a seek or a stop cancels. The thread keeps its interrupt
 *   flag, so the extractor's next read ends the load. A chunk that comes at the same moment is left for later;
 * - the reader is closed.
 *
 * There is no other limit: a paused player can wait for as long as it is paused.
 */
@UnstableApi
internal class LiveManifestReader(
    private val feed: LiveManifestFeed,
    private val session: PlaybackManifestSession,
) : AutoCloseable {
    @Volatile
    private var closed = false

    // The first chunk the session does not have.
    private var next = 0
    private var waits = 0
    private var waitedMs = 0L
    private var longestMs = 0L

    init {
        feed.attach()
    }

    /** Whether the session has a chunk more than when the matcher answered: then ask it again for the same AU. */
    fun onPending(): Boolean {
        while (true) {
            // Asked before every take: a chunk may come together with the interrupt that ends the wait.
            if (closed || Thread.currentThread().isInterrupted) return false
            if (takeChunks()) return true
            if (!waitForChunk()) return false
        }
    }

    private fun takeChunks(): Boolean {
        var took = false
        for (chunk in feed.chunksFrom(next)) {
            when (val appended = session.append(chunk)) {
                is Outcome.Ok -> took = true
                // The session has it already: the next one follows it.
                is Outcome.Failed -> if (appended.code != Code.LIVE_CHUNK_HELD) {
                    // A closed session takes nothing, and says nothing about the chunk.
                    if (!closed) feed.refuse(next, appended.code)
                    return took
                }
            }
            next++
        }
        return took
    }

    private fun waitForChunk(): Boolean {
        val from = feed.timing.nowMs()
        var waited = false
        feed.buffer.waitStarts()
        try {
            return feed.awaitChunk(next) { (!closed && feed.buffer.hasTimeToWait()).also { if (it) waited = true } }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        } finally {
            feed.buffer.waitEnds()
            if (waited) {
                val ms = feed.timing.nowMs() - from
                waits++
                waitedMs += ms
                longestMs = maxOf(longestMs, ms)
            }
        }
    }

    /** The waits so far, for the release line. */
    fun waitSummary(): String = "$waits waits at the edge, $waitedMs ms in total, longest $longestMs ms"

    override fun close() {
        if (closed) return
        closed = true
        feed.detach()
    }
}
