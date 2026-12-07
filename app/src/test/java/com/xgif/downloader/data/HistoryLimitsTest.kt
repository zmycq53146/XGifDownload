package com.xgif.downloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HistoryLimits] is the single place that decides which keep values are legal,
 * so it is the one thing worth pinning down: the UI offers only legal values and
 * the store clamps whatever else it is handed.
 */
class HistoryLimitsTest {

    @Test
    fun choicesStayInsideTheBounds() {
        assertTrue("choices must not be empty", HistoryLimits.choices.isNotEmpty())
        assertEquals("first choice is the minimum", HistoryLimits.MIN, HistoryLimits.choices.first())
        assertEquals("last choice is the maximum", HistoryLimits.MAX, HistoryLimits.choices.last())
        assertEquals(
            "default must be one of the offered values",
            HistoryLimits.DEFAULT,
            HistoryLimits.snap(HistoryLimits.DEFAULT),
        )
    }

    @Test
    fun choicesStepEvenly() {
        val steps = HistoryLimits.choices.zipWithNext { a, b -> b - a }.toSet()
        assertEquals("every step must be the same size", setOf(HistoryLimits.STEP), steps)
    }

    @Test
    fun clampKeepsValuesInsideTheRange() {
        assertEquals(HistoryLimits.MIN, HistoryLimits.clamp(0))
        assertEquals(HistoryLimits.MIN, HistoryLimits.clamp(-500))
        assertEquals(HistoryLimits.MAX, HistoryLimits.clamp(HistoryLimits.MAX + 1000))
        assertEquals(42, HistoryLimits.clamp(42))
    }

    @Test
    fun snapRoundsToTheNearestStep() {
        // 13 is closer to 15 than to 10, and 12 is closer to 10.
        assertEquals(15, HistoryLimits.snap(13))
        assertEquals(10, HistoryLimits.snap(12))
        // Snapping never escapes the range.
        assertEquals(HistoryLimits.MIN, HistoryLimits.snap(1))
        assertEquals(HistoryLimits.MAX, HistoryLimits.snap(9_999))
    }
}
