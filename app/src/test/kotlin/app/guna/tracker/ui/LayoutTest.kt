package app.guna.tracker.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutTest {
    @Test
    fun homeGridDropsToTwoColumnsForANarrowScreenOrAnEnlargedFont() {
        assertEquals(3, homeColumns(360, 1.0f))
        assertEquals(3, homeColumns(411, 1.1f))
        assertEquals(2, homeColumns(360, 1.3f))
        assertEquals(2, homeColumns(320, 1.0f))
    }

    @Test
    fun aScaleTooWideForOneRowTakesTwo() {
        // A 360 dp screen leaves a form 328 dp.
        assertEquals(
            listOf(listOf(-4, -3, -2, -1, 0), listOf(1, 2, 3, 4)),
            scaleRows((-4..4).toList(), 328f),
        )
        assertEquals(listOf((1..7).toList()), scaleRows((1..7).toList(), 328f))
        assertEquals(listOf((-4..4).toList()), scaleRows((-4..4).toList(), 360f))
        assertEquals(emptyList<List<Int>>(), scaleRows(emptyList(), 328f))
    }
}
