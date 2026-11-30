package ru.fcensor.android.data

import org.json.JSONArray
import org.json.JSONObject
import ru.fcensor.android.model.WaveStation
import ru.fcensor.android.model.YandexTrack

/** Track cursors and feedback batches belong to different namespaces. */
internal class WaveSession(val station: WaveStation, val accountId: String) {
    private val seen = linkedSetOf<String>()
    private val batches = linkedMapOf<String, String>()
    var currentTrackId: String? = null
        private set
    var previousTrackId: String? = null
        private set
    val cursor: String? get() = previousTrackId ?: currentTrackId

    fun transition(trackId: String) {
        // Manually inserted local songs have no rotor batch and must not become its next cursor.
        if (trackId !in batches) return
        if (trackId != currentTrackId) {
            previousTrackId = currentTrackId
            currentTrackId = trackId
        }
    }

    fun batchFor(trackId: String): String? = batches[trackId]
    fun includeSeed(trackId: String) { seen += trackId }

    fun accept(batch: WaveBatch, disliked: Set<String>): List<YandexTrack> = batch.tracks.filter { track ->
        if (track.id in disliked || !seen.add(track.id)) false
        else { batches[track.id] = batch.batchId; true }
    }

    fun encode(): String = JSONObject().put("account", accountId)
        .put("station", station.id).put("title", station.title).put("category", station.category)
        .put("current", currentTrackId).put("previous", previousTrackId)
        .put("seen", JSONArray(seen.toList())).put("batches", JSONObject(batches.toMap())).toString()

    companion object {
        fun restore(encoded: String?, accountId: String?, queueIds: Set<String>): WaveSession? = runCatching {
            val value = JSONObject(encoded ?: return null)
            if (accountId.isNullOrBlank() || value.optString("account") != accountId) return null
            val id = value.getString("station").takeIf { it.isNotBlank() } ?: return null
            val session = WaveSession(WaveStation(id, value.getString("title"), value.getString("category")), accountId)
            val seen = value.getJSONArray("seen")
            for (index in 0 until seen.length()) session.seen += seen.getString(index)
            val batches = value.getJSONObject("batches")
            batches.keys().forEach { trackId -> session.batches[trackId] = batches.getString(trackId) }
            session.currentTrackId = value.optString("current").takeIf { it in queueIds }
            session.previousTrackId = value.optString("previous").takeIf { it.isNotBlank() && it != "null" }
            session.takeIf { queueIds.isNotEmpty() && queueIds.all(session.seen::contains) }
        }.getOrNull()
    }
}

internal fun shouldStartQueueWave(repeatMode: Int, sleepAtEnd: Boolean, sleepDeadline: Long): Boolean =
    repeatMode == 0 && !sleepAtEnd && sleepDeadline == 0L
