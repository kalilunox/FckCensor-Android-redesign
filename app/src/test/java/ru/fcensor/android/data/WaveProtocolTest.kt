package ru.fcensor.android.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveProtocolTest {
    @Test
    fun initialRequestOmitsCursorAndRefillUsesTrackIdInsteadOfBatchId() {
        val batch = WaveProtocol.parseBatch(batchFixture())
        val initial = WaveProtocol.tracksQuery(null).toMap()
        val refill = WaveProtocol.tracksQuery(batch.tracks[1].id).toMap()

        assertEquals("True", initial["settings2"])
        assertFalse(initial.containsKey("queue"))
        assertEquals("102", refill["queue"])
        assertFalse(refill.values.contains(batch.batchId))
        assertFalse(refill.containsKey("batch-id"))
    }

    @Test
    fun batchIdentifierCannotAccidentallyBeUsedAsTheTrackCursor() {
        val result = runCatching { WaveProtocol.tracksQuery("batch-page-1") }
        assertTrue(result.exceptionOrNull() is ApiException)
        assertEquals("123", WaveProtocol.tracksQuery("123:456").toMap()["queue"])
    }

    @Test
    fun responseBatchKeepsFeedbackIdentityAndDeduplicatesRepeatedTracks() {
        val fixture = batchFixture()
        fixture.getJSONArray("sequence").put(JSONObject().put("track", JSONObject().put("id", "101").put("title", "Дубликат")))
        val batch = WaveProtocol.parseBatch(fixture)

        assertEquals("batch-page-1", batch.batchId)
        assertEquals(listOf("101", "102", "103", "104", "105"), batch.tracks.map { it.id })
    }

    @Test
    fun feedbackCarriesBatchOnlyInQueryAndPlayedDurationInSeconds() {
        val query = WaveProtocol.feedbackQuery("batch-page-1").toMap()
        val finished = WaveProtocol.feedbackBody("trackFinished", "2026-11-30T00:00:00.000Z", "102", 12.75)
        val skip = WaveProtocol.feedbackBody("skip", "2026-11-30T00:00:01.000Z", "103", 0.0)

        assertEquals(mapOf("batch-id" to "batch-page-1"), query)
        assertEquals("102", finished.getString("trackId"))
        assertEquals(12.75, finished.getDouble("totalPlayedSeconds"), 0.0)
        assertEquals(0.0, skip.getDouble("totalPlayedSeconds"), 0.0)
        assertFalse(finished.has("queue"))
        assertFalse(finished.has("batchId"))
    }

    @Test
    fun invalidPlayedDurationsNeverBecomeFeedbackPayloads() {
        assertTrue(runCatching { WaveProtocol.feedbackBody("skip", "fixture", "102", Double.NaN) }.isFailure)
        assertTrue(runCatching { WaveProtocol.feedbackBody("trackFinished", "fixture", "102", -1.0) }.isFailure)
    }

    @Test
    fun httpStatusRemainsAvailableForCursorRecoveryAndAuthHandling() {
        for (status in listOf(400, 401, 403, 429, 500, 503)) {
            assertEquals(status, WaveProtocol.httpError(status).status)
        }
    }

    private fun batchFixture(): JSONObject {
        val sequence = JSONArray()
        for (id in 101..105) {
            sequence.put(JSONObject().put("track", JSONObject().put("id", id).put("title", "Песня $id")
                .put("artists", JSONArray().put(JSONObject().put("id", "42").put("name", "Артист")))))
        }
        return JSONObject().put("batchId", "batch-page-1").put("sequence", sequence)
    }
}
