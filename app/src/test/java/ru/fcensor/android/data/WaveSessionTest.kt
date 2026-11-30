package ru.fcensor.android.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.model.WaveStation
import ru.fcensor.android.model.YandexTrack

class WaveSessionTest {
    @Test
    fun threeFiveTrackBatchesContinueWithTrackCursorAndKeepOriginalFeedbackBatches() {
        val session = session()
        val first = session.accept(batch("batch-1", 1..5), emptySet())
        assertEquals(5, first.size)
        session.transition("1")
        assertEquals("1", session.cursor)
        session.transition("2")
        assertEquals("1", session.cursor)

        val second = session.accept(batch("batch-2", 6..10), emptySet())
        session.transition("3")
        val third = session.accept(batch("batch-3", 11..15), emptySet())

        assertEquals((1..15).map(Int::toString), (first + second + third).map(YandexTrack::id))
        assertEquals("2", session.previousTrackId)
        assertEquals("3", session.currentTrackId)
        assertEquals("2", session.cursor)
        for (id in 1..5) assertEquals("batch-1", session.batchFor(id.toString()))
        for (id in 6..10) assertEquals("batch-2", session.batchFor(id.toString()))
        for (id in 11..15) assertEquals("batch-3", session.batchFor(id.toString()))
        // Duplicate transition events must not turn the current song into its own predecessor.
        session.transition("3")
        assertEquals("2", session.cursor)
    }

    @Test
    fun seedDuplicatesAndDislikedTracksDoNotEnterAcceptedQueueOrOverwriteBatchOwnership() {
        val session = session()
        session.includeSeed("99")
        val first = session.accept(WaveBatch(listOf(99, 1, 1, 2, 3).map(::track), "batch-1"), setOf("2"))
        val second = session.accept(WaveBatch(listOf(1, 3, 4, 2).map(::track), "batch-2"), setOf("2"))

        assertEquals(listOf("1", "3"), first.map(YandexTrack::id))
        assertEquals(listOf("4"), second.map(YandexTrack::id))
        assertEquals("batch-1", session.batchFor("1"))
        assertEquals("batch-1", session.batchFor("3"))
        assertEquals("batch-2", session.batchFor("4"))
        assertNull(session.batchFor("2"))
        assertNull(session.batchFor("99"))
    }

    @Test
    fun savedSessionRestoresSameAccountQueueCursorSeenIdsAndFeedbackAssociations() {
        val session = session()
        session.accept(batch("batch-1", 1..5), emptySet())
        session.transition("1")
        session.transition("2")
        val encoded = session.encode()
        val restored = WaveSession.restore(encoded, "account-1", (1..5).map(Int::toString).toSet())!!

        assertEquals(session.station, restored.station)
        assertEquals(session.accountId, restored.accountId)
        assertEquals("2", restored.currentTrackId)
        assertEquals("1", restored.previousTrackId)
        assertEquals("1", restored.cursor)
        val savedJson = JSONObject(encoded)
        val restoredJson = JSONObject(restored.encode())
        for (key in listOf("account", "station", "title", "category", "current", "previous")) {
            assertEquals(savedJson.optString(key), restoredJson.optString(key))
        }
        val savedSeen = savedJson.getJSONArray("seen")
        val restoredSeen = restoredJson.getJSONArray("seen")
        assertEquals((0 until savedSeen.length()).map(savedSeen::getString),
            (0 until restoredSeen.length()).map(restoredSeen::getString))
        val savedBatches = savedJson.getJSONObject("batches")
        val restoredBatches = restoredJson.getJSONObject("batches")
        assertEquals(savedBatches.length(), restoredBatches.length())
        for (id in (1..5).map(Int::toString)) assertEquals(savedBatches.getString(id), restoredBatches.getString(id))
        assertEquals(listOf("6"), restored.accept(batch("batch-2", 3..6), emptySet()).map(YandexTrack::id))
        assertEquals("batch-1", restored.batchFor("3"))
        assertEquals("batch-2", restored.batchFor("6"))
    }

    @Test
    fun restoreRejectsChangedAccountAndForeignQueueButAllowsRetainedWaveSubset() {
        val session = session()
        session.accept(batch("batch-1", 1..5), emptySet())
        val encoded = session.encode()

        assertNull(WaveSession.restore(encoded, "account-2", setOf("1", "2")))
        assertNull(WaveSession.restore(encoded, null, setOf("1", "2")))
        assertNull(WaveSession.restore(encoded, "account-1", setOf("900", "901")))
        assertNull(WaveSession.restore(encoded, "account-1", emptySet()))
        assertNull(WaveSession.restore(encoded, "account-1", setOf("1", "900")))
        assertNotNull(WaveSession.restore(encoded, "account-1", setOf("3", "4")))
    }

    @Test
    fun repeatAndBothSleepModesTakePriorityOverWaveAfterQueue() {
        assertTrue(shouldStartQueueWave(repeatMode = 0, sleepAtEnd = false, sleepDeadline = 0))
        assertFalse(shouldStartQueueWave(repeatMode = 1, sleepAtEnd = false, sleepDeadline = 0))
        assertFalse(shouldStartQueueWave(repeatMode = 2, sleepAtEnd = false, sleepDeadline = 0))
        assertFalse(shouldStartQueueWave(repeatMode = 0, sleepAtEnd = true, sleepDeadline = 0))
        assertFalse(shouldStartQueueWave(repeatMode = 0, sleepAtEnd = false, sleepDeadline = 60_000))
        assertFalse(shouldStartQueueWave(repeatMode = 2, sleepAtEnd = true, sleepDeadline = 60_000))
    }

    private fun session() = WaveSession(WaveStation.personal, "account-1")
    @Test fun manuallyInsertedLocalSongKeepsWaveRestorableAndDoesNotReplaceItsCursor() {
        val session = session()
        session.accept(batch("batch-1", 1..5), emptySet())
        session.transition("1")
        session.transition("2")
        session.includeSeed("600000001000091")
        session.transition("600000001000091")
        assertEquals("1", session.cursor)
        session.transition("3")
        assertEquals("2", session.cursor)
        assertNotNull(WaveSession.restore(session.encode(), "account-1", setOf("1", "2", "3", "600000001000091")))
    }
    private fun track(id: Int) = YandexTrack(id.toString(), "Песня $id", "Артист")
    private fun batch(id: String, tracks: IntRange) = WaveBatch(tracks.map(::track), id)
}
