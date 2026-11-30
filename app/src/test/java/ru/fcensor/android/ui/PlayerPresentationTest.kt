package ru.fcensor.android.ui

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPresentationTest {
    @Test
    fun coverOnlyTakesDownwardScrollAtTheTop() {
        assertEquals(0f, playerDismissScrollConsumption(0f, -40f, atTop = true), 0f)
        assertEquals(0f, playerDismissScrollConsumption(0f, 40f, atTop = false), 0f)
        assertEquals(40f, playerDismissScrollConsumption(0f, 40f, atTop = true), 0f)
    }

    @Test
    fun reversingTheDragReturnsTheCoverThenScrollsWithTheRemainingDistance() {
        val consumed = playerDismissScrollConsumption(30f, -80f, atTop = true)
        assertEquals(-30f, consumed, 0f)
        assertEquals(-50f, -80f - consumed, 0f)
        assertEquals(0f, playerDismissScrollConsumption(0f, -50f, atTop = true), 0f)
        assertFalse(shouldDismissPlayer(30f + consumed, -1_000f, 1f))
    }

    @Test
    fun reopeningCannotUseTheDisposedFullCoverAndReadsResizedLayoutLive() {
        val anchor = PlayerCoverAnchor()
        val owner = Any()
        var attached = true
        var currentLayout = Rect(30f, 90f, 330f, 390f)
        anchor.record(owner) { currentLayout.takeIf { attached } }
        assertEquals(currentLayout, anchor.bounds())
        currentLayout = Rect(16f, 100f, 216f, 300f)
        assertEquals(currentLayout, anchor.bounds())
        attached = false
        assertNull(anchor.bounds())
        anchor.clear(owner)
        attached = true
        assertNull(anchor.bounds())
    }

    @Test
    fun disposingAnOldPlayerCannotRemoveTheNewPlayersMeasurement() {
        val anchor = PlayerCoverAnchor()
        val oldOwner = Any()
        val newOwner = Any()
        val newBounds = Rect(20f, 70f, 280f, 330f)
        anchor.record(oldOwner) { Rect.Zero }
        anchor.record(newOwner) { newBounds }
        anchor.clear(oldOwner)
        assertEquals(newBounds, anchor.bounds())
        anchor.clear(newOwner)
        assertNull(anchor.bounds())
    }

    @Test
    fun sharedCoverMovesAndResizesBetweenMeasuredAnchors() {
        val mini = Rect(16f, 600f, 64f, 648f)
        val full = Rect(30f, 90f, 330f, 390f)
        assertEquals(mini, interpolateCoverBounds(mini, full, -0.2f))
        assertEquals(Rect(23f, 345f, 197f, 519f), interpolateCoverBounds(mini, full, .5f))
        assertEquals(full, interpolateCoverBounds(mini, full, 1.2f))
    }

    @Test
    fun dismissalNeedsDownwardDistanceOrAnIntentionalDownwardFlick() {
        assertFalse(shouldDismissPlayer(5f, 2_000f, 1f))
        assertFalse(shouldDismissPlayer(70f, -2_000f, 1f))
        assertTrue(shouldDismissPlayer(30f, 900f, 1f))
        assertTrue(shouldDismissPlayer(120f, 0f, 1f))
    }

    @Test
    fun samePhysicalGestureWorksAtDifferentDensities() {
        assertTrue(shouldDismissPlayer(60f, 1_800f, 2f))
        assertFalse(shouldDismissPlayer(60f, 900f, 2f))
        assertTrue(shouldDismissPlayer(240f, 0f, 2f))
        assertFalse(shouldDismissPlayer(Float.NaN, 900f, 1f))
        assertFalse(shouldDismissPlayer(120f, 900f, 0f))
    }
}
