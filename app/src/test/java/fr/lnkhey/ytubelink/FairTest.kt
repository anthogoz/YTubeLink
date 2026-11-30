package fr.lnkhey.ytubelink

import org.junit.Assert.assertEquals
import org.junit.Test

class FairTest {
    private val R = "Radio"

    /** Simulates a series of "at the end" additions and returns the resulting order. */
    private fun play(start: List<String>, upStart: Int, adds: List<String>, fair: Boolean = true): List<String> {
        val q = start.toMutableList()
        for (who in adds) q.add(Fair.insertIndex(q, upStart, who, R, fair), who)
        return q
    }

    @Test
    fun alternatesBetweenPeople() {
        // Lea adds 3 songs, then Paul adds 2: Paul must not wait for Lea's 3.
        val q = play(listOf("host"), 1, listOf("Lea", "Lea", "Lea", "Paul", "Paul"))
        assertEquals(listOf("host", "Lea", "Paul", "Lea", "Paul", "Lea"), q)
    }

    @Test
    fun newcomerGetsFirstTurnQuickly() {
        val q = play(listOf("cur"), 1, listOf("A", "A", "A", "A", "B"))
        assertEquals(listOf("cur", "A", "B", "A", "A", "A"), q)
    }

    @Test
    fun historyIsIgnored() {
        // Videos already played (before upStart) don't count.
        val q = play(listOf("B", "B", "B", "cur"), 4, listOf("B", "A"))
        assertEquals(listOf("B", "B", "B", "cur", "B", "A"), q)
    }

    @Test
    fun radioAlwaysLast() {
        val q = play(listOf("cur", R), 1, listOf("Lea"))
        assertEquals(listOf("cur", "Lea", R), q)
        // The radio itself goes to the very end.
        assertEquals(3, Fair.insertIndex(q, 1, R, R))
    }

    @Test
    fun withoutFairStillBeforeRadio() {
        val q = play(listOf("cur", "A", R), 1, listOf("B", "B"), fair = false)
        assertEquals(listOf("cur", "A", "B", "B", R), q)
    }

    @Test
    fun emptyQueue() {
        assertEquals(0, Fair.insertIndex(emptyList(), 0, "A", R))
        assertEquals(listOf("A", "B", "A"), play(emptyList(), 0, listOf("A", "A", "B")))
    }
}
