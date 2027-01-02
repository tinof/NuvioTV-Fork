package com.nuvio.tv.ui.screens.player

import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.core.aitranslate.SourceLine
import com.nuvio.tv.core.aitranslate.TranslationMemory

/**
 * One line per cue of an add-on subtitle. The screen looks each cue up on its own, so two cues that show at the
 * same moment (a sign above a line of dialogue) are sent as two lines. Joined into one, as `sourceLinesOf` does,
 * they were translated and paid for, and stayed in English. Fork-owned; AiSubtitlePlayer.kt calls it.
 */
internal fun cueSourceLines(cues: List<CuesWithTiming>): List<SourceLine> {
    val lines = ArrayList<SourceLine>(cues.size)
    for (entry in cues) {
        val startMs = entry.startTimeUs / 1_000L
        for (cue in entry.cues) {
            val key = TranslationMemory.keyOf(cue.text ?: continue)
            if (key.isNotEmpty()) lines += SourceLine(startMs, key)
        }
    }
    return lines
}
