package com.nuvio.tv.ui.screens.player

import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.core.aitranslate.SourceLine
import com.nuvio.tv.core.aitranslate.TranslationMemory
import org.junit.Assert.assertEquals
import org.junit.Test

class AiTranslationSourceLinesTest {
    private fun timed(startMs: Long, vararg texts: String) =
        CuesWithTiming(texts.map { Cue.Builder().setText(it).build() }, startMs * 1_000L, 2_000_000L)

    @Test
    fun `two cues that show together are two lines, and both come back translated`() {
        val cues = listOf(timed(1_000, "NEW YORK, 1987", "Where are you?"), timed(4_000, "<i>Over here.</i>"))
        val lines = cueSourceLines(cues)
        assertEquals(
            listOf(SourceLine(1_000L, "NEW YORK, 1987"), SourceLine(1_000L, "Where are you?"), SourceLine(4_000L, "Over here.")),
            lines
        )
        val memory = TranslationMemory()
        memory.putAll(lines.associate { it.key to it.key.lowercase() })
        val shown = translateCues(collectActiveSidecarCues(cues, 1_500_000L), memory)
        assertEquals(listOf("new york, 1987", "where are you?"), shown.map { it.text.toString() })
    }

    @Test
    fun `joined into one line the same two cues stay in English`() {
        val cues = listOf(timed(1_000, "NEW YORK, 1987", "Where are you?"))
        val memory = TranslationMemory()
        memory.putAll(sourceLinesOf(cues).associate { it.key to it.key.lowercase() })
        val shown = translateCues(collectActiveSidecarCues(cues, 1_500_000L), memory)
        assertEquals(listOf("NEW YORK, 1987", "Where are you?"), shown.map { it.text.toString() })
    }

    @Test
    fun `a cue without text or with only tags gives no line`() {
        val cues = listOf(CuesWithTiming(listOf(Cue.Builder().setText("<i> </i>").build(), Cue.Builder().setText("Hi.").build()), 0L, 1_000_000L))
        assertEquals(listOf(SourceLine(0L, "Hi.")), cueSourceLines(cues))
    }
}
