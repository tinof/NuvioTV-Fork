package com.nuvio.tv.core.player

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import java.io.IOException
import okio.Buffer

/**
 * One answer to a live manifest question (the subtitles add-on's H1.41): how far the manifest is, its header
 * when the question asked from the start, and the next chunks in order. The header and the chunks are the bytes
 * the server sent, cut out unparsed: the library's parser is strict and must see every number as it was written.
 */
internal class LiveManifestAnswer(
    /** The analysis that made the chunks; another one may cut the same title differently. */
    val run: String,
    val state: State,
    /** The chunks the server has, which one answer does not always hold. */
    val chunksTotal: Int,
    /** How much of the title those chunks cover, for the log. */
    val coveredSeconds: Double,
    val header: ByteArray?,
    val chunks: List<Chunk>,
) {
    enum class State { RUNNING, COMPLETE, STOPPED }

    /** A chunk's JSON as sent, and its own `index`. */
    class Chunk(val index: Int, val json: ByteArray)

    companion object {
        /** Reads the answer in [json]; keys it does not know are skipped. */
        @Throws(IOException::class)
        fun parse(json: ByteArray): LiveManifestAnswer = try {
            read(JsonReader.of(Buffer().write(json)))
        } catch (e: JsonDataException) {
            // A RuntimeException: valid JSON of another shape.
            throw IOException("not a live manifest answer: ${e.message}", e)
        }

        private fun read(reader: JsonReader): LiveManifestAnswer {
            var run: String? = null
            var state: State? = null
            var total: Int? = null
            var seconds = 0.0
            var header: ByteArray? = null
            val chunks = ArrayList<Chunk>()
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "run" -> run = reader.nextString()
                    "state" -> state = stateOf(reader.nextString())
                    "chunks_total" -> total = reader.nextInt()
                    "covered_seconds" -> seconds = reader.nextDouble()
                    "header" -> header = document(reader)
                    "chunks" -> {
                        reader.beginArray()
                        while (reader.hasNext()) chunks += document(reader).let { Chunk(indexOf(it), it) }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            return LiveManifestAnswer(
                run ?: throw IOException("a live manifest answer without its run"),
                state ?: throw IOException("a live manifest answer without its state"),
                total ?: throw IOException("a live manifest answer without its number of chunks"),
                seconds,
                header,
                chunks,
            )
        }

        /** Any other word is a state this app does not know: it goes on asking, as while the analysis runs. */
        private fun stateOf(name: String): State = when (name) {
            "complete" -> State.COMPLETE
            "stopped" -> State.STOPPED
            else -> State.RUNNING
        }

        private fun document(reader: JsonReader): ByteArray {
            if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) throw IOException("a live manifest document is not an object")
            return reader.nextSource().use { it.readByteArray() }
        }

        private fun indexOf(chunk: ByteArray): Int {
            val reader = JsonReader.of(Buffer().write(chunk))
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() == "index") return reader.nextInt()
                reader.skipValue()
            }
            throw IOException("a live chunk without its index")
        }
    }
}

/**
 * The live manifests of [ShotListManifests]' folder (ROADMAP DV4.21): the playback manifest of a title whose
 * analysis still runs, at `<folder>/<lookup_key>/live` beside the finished ones. [ShotListManifests] asks here
 * only after a 404 for the finished manifest, within the same wait at track init. The first answer becomes the
 * playback's [LiveManifestFeed], which asks for the chunks after it.
 *
 * Only with `debug.nuvio.dv_manifest_live` 1 ([SWITCH]). Without it there is no object of this class, and nothing
 * asks, waits or logs.
 */
@UnstableApi
internal class LiveManifestClient(
    private val baseUrl: String,
    private val dataSourceFactory: DataSource.Factory,
    /** What the player says about its buffer, for the wait at the edge ([LiveManifestReader]). */
    val buffer: LiveEdgeBuffer = LiveEdgeBuffer(),
    private val timing: LiveTiming = LiveTiming.Real,
    private val log: (String) -> Unit,
) {
    /** What the folder has of [identity]'s file by now, or null (logged) without a header: the viewing goes on without one. */
    fun open(identity: ManifestSourceIdentity): LiveManifestFeed? {
        val key = identity.lookupKeyHex.take(12)
        val answer = try {
            // Track init that waited too long cancels this fetch, which interrupts it.
            ask(identity.lookupKeyHex, null) { Thread.currentThread().isInterrupted }
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            log("no live manifest for lookup $key (HTTP ${e.responseCode})")
            return null
        } catch (e: IOException) {
            log("the live manifest for lookup $key could not be fetched: ${e.message}")
            return null
        }
        val header = answer.header ?: return null.also { log("the live manifest for lookup $key has no header") }
        return LiveManifestFeed(key, header, answer, { after, cancelled -> ask(identity.lookupKeyHex, after, cancelled) }, buffer, timing, log)
    }

    private fun ask(lookupKeyHex: String, after: Int?, cancelled: () -> Boolean): LiveManifestAnswer {
        val url = liveUrl(baseUrl, lookupKeyHex, after)
        val json = ShotListManifests.download(dataSourceFactory, Uri.parse(url), cancelled)
            ?: throw IOException("the answer is too long")
        return LiveManifestAnswer.parse(json)
    }

    companion object {
        /** `adb shell setprop debug.nuvio.dv_manifest_live 1`; read once per player. */
        const val SWITCH = "debug.nuvio.dv_manifest_live"

        internal fun liveUrl(baseUrl: String, lookupKeyHex: String, after: Int?): String =
            "${baseUrl.trimEnd('/')}/$lookupKeyHex/live" + if (after == null) "" else "?after=$after"
    }
}
