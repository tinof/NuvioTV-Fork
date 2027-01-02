package com.nuvio.tv.core.aitranslate

/**
 * Picks the next lines to send by where they are said. [TranslationPlanner] keeps a repeated line ("Okay.") only
 * at its first showing, so a viewer who resumes at minute 70 got it last, after the rest of the film. Here the
 * play position is found among all showings, a line repeated inside one batch is still sent once, and the
 * context is the dialogue that really comes before the batch. Fork-owned; [TranslationRun] calls it.
 */
internal object PlayheadPlanner {
    private const val LEAD_IN = 2

    /** [lines] in time order; keys may repeat. [skip] holds lines that are done or given up on. */
    fun next(
        lines: List<SourceLine>,
        positionMs: Long,
        skip: (String) -> Boolean,
        size: Int = TranslationPlanner.BATCH
    ): TranslateBatch? {
        if (lines.isEmpty() || size <= 0) return null
        val here = lines.indexOfFirst { it.startMs >= positionMs }.let { if (it < 0) lines.size else it }
        val from = (here - LEAD_IN).coerceAtLeast(0)
        val keys = ArrayList<String>(size)
        val taken = HashSet<String>(size * 2)
        var start = -1
        var i = from
        while (i < lines.size && keys.size < size) {
            val key = lines[i].key
            if (!skip(key) && taken.add(key)) {
                if (start < 0) start = i
                keys += key
            }
            i++
        }
        val ahead = start >= 0
        if (!ahead) {
            // Everything from here on is done: the part already passed follows, the nearest lines first.
            i = from - 1
            while (i >= 0 && keys.size < size) {
                val key = lines[i].key
                if (!skip(key) && taken.add(key)) {
                    start = i
                    keys += key
                }
                i--
            }
            if (start < 0) return null
            keys.reverse()
        }
        val context = lines.subList((start - TranslationPlanner.CONTEXT).coerceAtLeast(0), start)
            .map { TranslationMemory.promptText(it.key) }
        return TranslateBatch(keys, context, lines[start].startMs.takeIf { ahead })
    }
}
