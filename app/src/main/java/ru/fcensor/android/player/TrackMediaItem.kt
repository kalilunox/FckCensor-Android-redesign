package ru.fcensor.android.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject
import ru.fcensor.android.data.decodeTrackCacheEntry
import ru.fcensor.android.data.encodeTrackCacheEntry
import ru.fcensor.android.model.TrackVersionChoice
import ru.fcensor.android.model.YandexTrack

data class QueuedTrack(val track: YandexTrack, val version: TrackVersionChoice = TrackVersionChoice.AUTOMATIC)
data class SavedQueue(val tracks: List<QueuedTrack>, val index: Int, val positionMs: Long)

object TrackMediaItem {
    fun uri(item: QueuedTrack): Uri = Uri.Builder().scheme(YandexDataSource.SCHEME).authority("track")
        .appendPath(item.track.id).appendQueryParameter("version", item.version.name.lowercase()).build()

    fun create(item: QueuedTrack): MediaItem {
        val track = item.track
        val uri = uri(item)
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setDisplayTitle(track.title)
            .setArtist(track.displayArtist)
            .setAlbumTitle(track.albumTitle)
            .setArtworkUri(track.cover?.let(Uri::parse))
            .build()
        return MediaItem.Builder().setMediaId(track.id).setUri(uri).setMediaMetadata(metadata).build()
    }
}

object QueueStore {
    private const val PREFS = "playback"
    private const val QUEUE = "saved_queue"
    private const val INDEX = "saved_index"
    private const val POSITION = "saved_position_ms"

    fun savePosition(context: Context, index: Int, positionMs: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(INDEX, index.coerceAtLeast(0)).putLong(POSITION, positionMs.coerceAtLeast(0)).apply()
    }

    fun save(context: Context, items: List<QueuedTrack>, index: Int, positionMs: Long) {
        val array = JSONArray()
        items.forEach { queued ->
            array.put(encodeEntry(queued))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(QUEUE, array.toString()).putInt(INDEX, index).putLong(POSITION, positionMs).apply()
    }

    fun restore(context: Context): SavedQueue? = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val array = JSONArray(prefs.getString(QUEUE, "[]"))
        val tracks = (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            decodeEntry(o)
        }
        if (tracks.isEmpty()) null else SavedQueue(tracks, prefs.getInt(INDEX, 0).coerceIn(0, tracks.lastIndex),
            prefs.getLong(POSITION, 0).coerceAtLeast(0))
    }.getOrNull()

    internal fun encodeEntry(queued: QueuedTrack): JSONObject =
        encodeTrackCacheEntry(queued.track).put("version", queued.version.name)

    internal fun decodeEntry(value: JSONObject): QueuedTrack? {
        val track = decodeTrackCacheEntry(value) ?: return null
        val version = runCatching { TrackVersionChoice.valueOf(value.optString("version")) }
            .getOrDefault(TrackVersionChoice.AUTOMATIC)
        return QueuedTrack(track, version)
    }
}
