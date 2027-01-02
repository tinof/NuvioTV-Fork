package com.nuvio.tv.core.aitranslate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayheadPlannerTest {
    private fun lines(count: Int) = (0 until count).map { SourceLine(it * 1_000L, "l$it") }

    @Test
    fun `lines just before and after the play position go first`() {
        val batch = PlayheadPlanner.next(lines(100), 30_000L, { false }, 10)!!
        assertEquals((28 until 38).map { "l$it" }, batch.keys)
        assertEquals((23 until 28).map { "l$it" }, batch.context)
        assertEquals(28_000L, batch.startMs)
    }

    @Test
    fun `when everything ahead is done the part already passed follows`() {
        val batch = PlayheadPlanner.next(lines(100), 50_000L, { it.removePrefix("l").toInt() >= 48 }, 10)!!
        assertEquals((38 until 48).map { "l$it" }, batch.keys)
        assertNull(batch.startMs)
    }

    @Test
    fun `repeated lines are sent once and nothing is left at the end`() {
        val repeated = lines(5) + SourceLine(9_000L, "l1")
        assertEquals(listOf("l0", "l1", "l2", "l3", "l4"), PlayheadPlanner.next(repeated, 0L, { false })!!.keys)
        assertNull(PlayheadPlanner.next(repeated, 0L, { true }))
    }

    @Test
    fun `a line said earlier in the film is sent again where the viewer resumes`() {
        val film = lines(100).toMutableList()
        film[70] = SourceLine(70_000L, "l2")
        val batch = PlayheadPlanner.next(film, 70_000L, { false }, 5)!!
        assertEquals(listOf("l68", "l69", "l2", "l71", "l72"), batch.keys)
        // The upstream planner keeps "l2" at second 2 only, so this batch would leave it in English.
        assertEquals(listOf("l68", "l69", "l71", "l72", "l73"), TranslationPlanner.next(film, 70_000L, { false }, 5)!!.keys)
    }

    @Test
    fun `the context is the dialogue before the batch, repeats and finished lines included`() {
        val film = lines(20).toMutableList()
        film[8] = SourceLine(8_000L, "l1")
        val batch = PlayheadPlanner.next(film, 12_000L, { it == "l9" }, 3)!!
        assertEquals(listOf("l10", "l11", "l12"), batch.keys)
        assertEquals(listOf("l5", "l6", "l7", "l1", "l9"), batch.context)
    }

    @Test
    fun `a position past the last line sends the nearest unfinished lines in time order`() {
        val batch = PlayheadPlanner.next(lines(10), 99_000L, { it == "l9" || it == "l8" }, 3)!!
        assertEquals(listOf("l5", "l6", "l7"), batch.keys)
        assertEquals(listOf("l0", "l1", "l2", "l3", "l4"), batch.context)
    }

    @Test
    fun `no lines or nothing left gives no batch`() {
        assertNull(PlayheadPlanner.next(emptyList(), 0L, { false }))
        assertNull(PlayheadPlanner.next(lines(3), 0L, { true }))
    }
}
