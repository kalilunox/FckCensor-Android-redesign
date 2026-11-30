package ru.fcensor.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackCarouselTest {
    @Test
    fun shortDragReturnsToCurrentCardButLongDragSelectsVisibleNeighbour() {
        assertEquals(0, release(offset = -40f, velocity = -100f))
        assertEquals(1, release(offset = -110f, velocity = -100f))
        assertEquals(-1, release(offset = 110f, velocity = 100f))
    }

    @Test
    fun fastFlickNeedsMovementAndReturningFingerCancelsSelection() {
        assertEquals(1, release(offset = -25f, velocity = -1_000f))
        assertEquals(0, release(offset = -5f, velocity = -1_000f))
        assertEquals(0, release(offset = -140f, velocity = 1_000f))
    }

    @Test
    fun neverSelectsAMissingNeighbourAtQueueEdges() {
        assertEquals(0, release(offset = -160f, velocity = -2_000f, next = false))
        assertEquals(0, release(offset = 160f, velocity = 2_000f, previous = false))
        assertEquals(0, carouselReleaseTarget(-100f, -1_000f, 0f, 1f, true, true))
    }

    @Test
    fun flingThresholdScalesWithScreenDensity() {
        assertEquals(0, carouselReleaseTarget(-40f, -1_000f, 720f, 2f, true, true))
        assertEquals(1, carouselReleaseTarget(-40f, -2_000f, 720f, 2f, true, true))
    }

    private fun release(offset: Float, velocity: Float, previous: Boolean = true, next: Boolean = true): Int =
        carouselReleaseTarget(offset, velocity, widthPx = 360f, density = 1f, hasPrevious = previous, hasNext = next)
}
