package ru.fcensor.android.data

import org.json.JSONArray
import org.json.JSONObject
import ru.fcensor.android.model.ReplacementTrack
import ru.fcensor.android.model.YandexTrack
import ru.fcensor.android.model.coverUrl
import ru.fcensor.android.model.normalizeMusicName
import ru.fcensor.android.model.optStringOrNull

/** Missing names require hydration; optional album/cover fields alone do not trigger network work. */
fun hasMissingTrackMetadata(track: YandexTrack): Boolean = placeholderTitle(track.title, track.id) || placeholderArtist(track.artist)

/** Fills gaps without replacing intentional names or changing the source flag of the primary track. */
fun mergeTrackMetadata(primary: YandexTrack, fallback: YandexTrack): YandexTrack {
    if (primary.id != fallback.id) return primary
    return primary.copy(
        title = if (placeholderTitle(primary.title, primary.id) && !placeholderTitle(fallback.title, fallback.id)) fallback.title else primary.title,
        artist = if (placeholderArtist(primary.artist) && !placeholderArtist(fallback.artist)) fallback.artist else primary.artist,
        cover = useful(primary.cover) ?: useful(fallback.cover),
        durationMs = primary.durationMs?.takeIf { it > 0 } ?: fallback.durationMs?.takeIf { it > 0 },
        artistId = useful(primary.artistId) ?: useful(fallback.artistId),
        albumId = useful(primary.albumId) ?: useful(fallback.albumId),
        albumTitle = useful(primary.albumTitle) ?: useful(fallback.albumTitle),
        albumYear = primary.albumYear?.takeIf { it > 0 } ?: fallback.albumYear?.takeIf { it > 0 },
        albumPosition = primary.albumPosition?.takeIf { it > 0 } ?: fallback.albumPosition?.takeIf { it > 0 }
    )
}

fun mergeReplacementMetadata(local: ReplacementTrack, remote: YandexTrack): ReplacementTrack {
    if (local.id != remote.id) return local
    val merged = mergeTrackMetadata(local.asMetadataTrack(), remote)
    return local.copy(title = merged.title, artist = merged.artist, cover = merged.cover, durationMs = merged.durationMs,
        artistId = merged.artistId, albumId = merged.albumId, albumTitle = merged.albumTitle,
        albumYear = merged.albumYear, albumPosition = merged.albumPosition)
}

fun displayTrackWithReplacement(track: YandexTrack, replacement: ReplacementTrack?): YandexTrack {
    if (replacement == null || replacement.id != track.id) return track
    return mergeTrackMetadata(replacement.asMetadataTrack().copy(isLocal = track.isLocal), track)
}

private fun ReplacementTrack.asMetadataTrack() = YandexTrack(id, title, artist, cover, durationMs, artistId, albumId,
    isLocal = true, albumTitle = albumTitle, albumYear = albumYear, albumPosition = albumPosition)

private fun useful(value: String?): String? = value?.takeIf { it.isNotBlank() && !it.trim().equals("null", true) }

private fun placeholderTitle(value: String, id: String): Boolean {
    if (useful(value) == null) return true
    val normalized = normalizeMusicName(value)
    if (normalized in placeholderTitles) return true
    return Regex("^(?:трек|track)\\s*#?\\s*${Regex.escape(id)}(?:\\s*\\([^)]*\\))?$", RegexOption.IGNORE_CASE)
        .matches(value.trim())
}

private val placeholderTitles = setOf("трек", "неизвестный трек", "unknown track", "метаданные недоступны")
    .map(::normalizeMusicName).toSet()

private val placeholderArtists = setOf(
    "исполнитель не указан", "исполнитель неизвестен", "неизвестный исполнитель", "неизвестный артист", "неизвестный",
    "метаданные недоступны", "unknown artist", "unknown"
).map(::normalizeMusicName).toSet()

private fun placeholderArtist(value: String): Boolean = useful(value) == null || normalizeMusicName(value) in placeholderArtists

internal fun enrichReplacementTracks(tracks: Map<String, ReplacementTrack>, metadata: Map<String, YandexTrack>): Map<String, ReplacementTrack> =
    tracks.mapValues { (id, local) -> metadata[id]?.let { mergeReplacementMetadata(local, it) } ?: local }

internal fun encodeReplacementMetadataCache(metadata: Map<String, YandexTrack>, replacementIds: Set<String>): ByteArray {
    val rows = JSONArray()
    metadata.values.filter { it.id in replacementIds }.sortedBy(YandexTrack::id).forEach { track ->
        rows.put(JSONObject().put("id", track.id).put("title", track.title).put("artist", track.artist).put("cover", track.cover)
            .put("durationMs", track.durationMs).put("artistId", track.artistId).put("albumId", track.albumId)
            .put("albumTitle", track.albumTitle).put("albumYear", track.albumYear).put("albumPosition", track.albumPosition))
    }
    return JSONObject().put("version", 1).put("tracks", rows).toString().toByteArray(Charsets.UTF_8)
}

internal fun decodeReplacementMetadataCache(bytes: ByteArray, replacementIds: Set<String>): Map<String, YandexTrack> = runCatching {
    val root = JSONObject(String(bytes, Charsets.UTF_8))
    if (root.optInt("version") != 1) return emptyMap()
    val rows = root.optJSONArray("tracks") ?: return emptyMap()
    val result = linkedMapOf<String, YandexTrack>()
    for (index in 0 until rows.length()) {
        val value = rows.optJSONObject(index) ?: continue
        val id = value.optStringOrNull("id")?.takeIf { it in replacementIds } ?: continue
        result[id] = YandexTrack(id, value.optStringOrNull("title") ?: "Трек $id", value.optStringOrNull("artist").orEmpty(),
            coverUrl(value.optStringOrNull("cover")), value.optLong("durationMs").takeIf { it > 0 },
            value.optStringOrNull("artistId"), value.optStringOrNull("albumId"), albumTitle = value.optStringOrNull("albumTitle"),
            albumYear = value.optInt("albumYear").takeIf { it > 0 }, albumPosition = value.optInt("albumPosition").takeIf { it > 0 })
    }
    result
}.getOrDefault(emptyMap())
