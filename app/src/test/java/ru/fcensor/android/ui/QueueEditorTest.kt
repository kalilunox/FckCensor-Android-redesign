package ru.fcensor.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueEditorTest {
    @Test
    fun draggingUsesScrolledViewportCoordinatesAndCanReachAnOffscreenSource() {
        val rows = listOf(QueueRowGeometry(12, -20, 76), QueueRowGeometry(13, 56, 76), QueueRowGeometry(14, 132, 76))
        assertEquals(12, queueDropTarget(0f, rows, 50))
        assertEquals(13, queueDropTarget(100f, rows, 50))
        assertEquals(14, queueDropTarget(350f, rows, 50))
    }

    @Test
    fun partialRowsAndDifferentHeightsUseTheirActualCentres() {
        val rows = listOf(QueueRowGeometry(2, -40, 120), QueueRowGeometry(3, 80, 48), QueueRowGeometry(4, 128, 96))
        assertEquals(2, queueDropTarget(15f, rows, 8))
        assertEquals(3, queueDropTarget(125f, rows, 8))
        assertEquals(4, queueDropTarget(167f, rows, 8))
    }

    @Test
    fun staleRowsAfterQueueShrinksCannotBecomeDropTargets() {
        val rows = listOf(QueueRowGeometry(3, 0, 76), QueueRowGeometry(4, 76, 76))
        assertEquals(3, queueDropTarget(120f, rows, 4))
        assertNull(queueDropTarget(120f, rows, 3))
        assertNull(queueDropTarget(Float.NaN, rows, 8))
        assertNull(queueDropTarget(0f, emptyList(), 8))
        assertNull(queueDropTarget(0f, rows, 0))
    }
}
