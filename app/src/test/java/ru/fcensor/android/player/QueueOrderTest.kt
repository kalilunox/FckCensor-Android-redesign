package ru.fcensor.android.player

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueOrderTest {
    @Test fun movingOccurrenceKeepsRepeatedIdsAndRelativeOrder() {
        assertEquals(listOf("b", "a", "c", "a"), moveQueueEntry(listOf("a", "b", "a", "c"), 0, 3))
        assertEquals(listOf("a", "c", "b", "a"), moveQueueEntry(listOf("a", "b", "a", "c"), 3, 1))
        assertEquals(listOf("a"), moveQueueEntry(listOf("a"), 4, 0))
    }
    @Test fun explicitNextAndLastPreserveRestOfShufflePermutation() {
        val shuffled = listOf(3, 0, 4, 1, 2)
        assertEquals(listOf(3, 0, 2, 4, 1), prioritizeShuffleEntry(shuffled, 0, 2, false))
        assertEquals(listOf(3, 0, 1, 2, 4), prioritizeShuffleEntry(shuffled, 0, 4, true))
        assertEquals(shuffled, prioritizeShuffleEntry(shuffled, 0, 9, false))
    }
}
