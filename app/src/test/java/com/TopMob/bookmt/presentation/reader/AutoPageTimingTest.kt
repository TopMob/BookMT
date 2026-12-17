package com.TopMob.bookmt.presentation.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoPageTimingTest {
    @Test fun followsTextLengthAndPreservesInterval() {
        assertEquals(listOf(1000L, 3000L, 1000L), lineDurations(listOf(1, 3, 1), 5000))
        assertEquals(30000L, lineDurations(List(37) { 7 }, 30000).sum())
    }

    @Test fun blankAndSingleLinePages() {
        assertEquals(emptyList<Long>(), lineDurations(emptyList(), 5000))
        assertEquals(listOf(180000L), lineDurations(listOf(42), 180000))
    }
}
