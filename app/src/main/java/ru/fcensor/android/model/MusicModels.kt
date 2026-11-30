package ru.fcensor.android.model

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.text.Normalizer
import java.util.Locale

data class YandexTrack(
    val id: String,
    val title: String,
    val artist: String,
    val cover: String? = null,
    val durationMs: Long? = null,
    val artistId: String? = null,
    val albumId: String? = null,
    val isLocal: Boolean = false,
    val albumTitle: String? = null,
    val albumYear: Int? = null,
    val albumPosition: Int? = null
) {
    val displayArtist: String get() = artist.ifBlank { "Исполнитель не указан" }

    companion object {
        fun fromJson(value: JSONObject): YandexTrack? {
            val id = value.idString("id") ?: return null
            val artists = value.optJSONArray("artists") ?: JSONArray()
            val names = (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }
            val firstArtist = artists.optJSONObject(0)
            val album = value.optJSONArray("albums")?.optJSONObject(0)
            val version = value.optStringOrNull("version")
            val title = (value.optStringOrNull("title") ?: "Трек $id") + (version?.let { " ($it)" } ?: "")
            return YandexTrack(id, title, names.joinToString(", "), value.musicCoverUrl() ?: album?.musicCoverUrl(),
                value.optLong("durationMs").takeIf { it > 0 }, firstArtist?.idString("id"), album?.idString("id"),
                albumTitle = album?.optStringOrNull("title"),
                albumYear = album?.musicYear(),
                albumPosition = value.optJSONObject("trackPosition")?.nonNegativeInt("index")?.takeIf { it > 0 })
        }
    }
}

data class Artist(val id: String, val name: String, val cover: String? = null,
                  val localTrackIds: List<String> = emptyList(), val isLocal: Boolean = false,
                  val genres: List<String> = emptyList(), val trackCount: Int? = null, val albumCount: Int? = null) {
    companion object {
        fun fromJson(value: JSONObject): Artist? {
            val id = value.idString("id") ?: return null
            val counts = value.optJSONObject("counts")
            val genreValues = value.optJSONArray("genres") ?: JSONArray()
            val genres = (0 until genreValues.length()).mapNotNull { genreValues.optString(it).takeIf { name -> name.isNotBlank() && name != "null" } }
            return Artist(id, value.optStringOrNull("name") ?: "Исполнитель", value.musicCoverUrl(), genres = genres.distinct(),
                trackCount = counts?.nonNegativeInt("tracks") ?: value.nonNegativeInt("trackCount"),
                albumCount = counts?.nonNegativeInt("directAlbums") ?: value.nonNegativeInt("albumCount"))
        }
    }
}

data class MusicAlbum(val id: String, val title: String, val artist: String, val artistId: String?, val cover: String?, val year: Int?,
                      val localTrackIds: List<String> = emptyList(), val isLocal: Boolean = false) {
    companion object {
        fun fromJson(value: JSONObject): MusicAlbum? {
            val id = value.idString("id") ?: return null
            val artists = value.optJSONArray("artists") ?: JSONArray()
            val names = (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank) }
            return MusicAlbum(id, value.optString("title", "Альбом"), names.joinToString(", "),
                artists.optJSONObject(0)?.idString("id"), value.musicCoverUrl(), value.musicYear())
        }
    }
}

data class MusicPlaylist(val owner: String, val kind: String, val title: String, val cover: String?, val count: Int) {
    val id: String get() = "$owner:$kind"

    companion object {
        fun fromJson(value: JSONObject, ownerFallback: String? = null): MusicPlaylist? {
            val owner = value.optJSONObject("owner")?.idString("uid") ?: value.idString("uid") ?: ownerFallback ?: return null
            val kind = value.idString("kind") ?: return null
            val cover = value.optJSONObject("cover")
            val uri = cover?.optString("uri")?.takeIf { it.isNotBlank() } ?: cover?.optJSONArray("itemsUri")?.optString(0).orEmpty()
            return MusicPlaylist(owner, kind, value.optString("title", "Плейлист"), coverUrl(uri), value.optInt("trackCount"))
        }
    }
}

data class WaveStation(val id: String, val title: String, val category: String, val mood: String? = null,
                       val diversity: String? = null, val language: String? = null) {
    val isActivity: Boolean get() = category.contains("activ", ignoreCase = true)
    val isMood: Boolean get() = category.contains("mood", ignoreCase = true)
    companion object {
        val personal = WaveStation("user:onyourwave", "Моя волна", "user")
        fun fromJson(value: JSONObject): WaveStation? {
            val station = value.optJSONObject("station") ?: return null
            val id = station.optJSONObject("id") ?: return null
            val type = id.optString("type").takeIf { it.isNotBlank() } ?: return null
            val tag = id.idString("tag") ?: return null
            val settings = value.optJSONObject("settings2") ?: JSONObject()
            return WaveStation("$type:$tag", value.optString("customName").ifBlank { station.optString("name", "Сценарий") },
                "$type " + station.optString("idForFrom") + " $tag", settings.optStringOrNull("moodEnergy"),
                settings.optStringOrNull("diversity"), settings.optStringOrNull("language"))
        }
    }
}

data class ReplacementTrack(val id: String, val title: String, val artist: String, val cover: String?, val audioUrl: String,
                           val durationMs: Long?, val artistId: String?, val albumId: String?, val lyricsUrl: String?,
                           val albumTitle: String? = null, val albumYear: Int? = null, val albumPosition: Int? = null)
data class CatalogSearchResult(val artists: List<Artist>, val tracks: List<YandexTrack>)
data class OfflineDownloadEntry(val id: String, val track: YandexTrack, val version: TrackVersionChoice,
                                val state: Int, val percent: Float, val bytesDownloaded: Long, val uri: String, val requestData: ByteArray)
data class OfflineStorageReservation(val downloadedBytes: Long, val estimatedBytes: Long, val complete: Boolean)

fun projectedOfflineBytes(cacheBytes: Long, reservations: List<OfflineStorageReservation>, incomingBytes: Long = 0): Long {
    val indexedBytes = reservations.sumOf { it.downloadedBytes.coerceAtLeast(0) }
    val remaining = reservations.asSequence().filterNot(OfflineStorageReservation::complete)
        .sumOf { (it.estimatedBytes.coerceAtLeast(0) - it.downloadedBytes.coerceAtLeast(0)).coerceAtLeast(0) }
    return maxOf(cacheBytes.coerceAtLeast(0), indexedBytes) + remaining + incomingBytes.coerceAtLeast(0)
}

enum class TrackVersionChoice { AUTOMATIC, ORIGINAL, REPLACEMENT }

fun JSONObject.idString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return when (val raw = opt(key)) {
        is String -> raw.takeIf { it.isNotBlank() }
        is Number -> raw.toLong().toString()
        else -> null
    }
}
fun JSONObject.optStringOrNull(key: String): String? = optString(key).takeIf { it.isNotBlank() && it != "null" }

private fun JSONObject.nonNegativeInt(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optLong(key, -1).takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
}

private fun JSONObject.musicCoverUrl(): String? = coverUrl(optJSONObject("cover")?.optStringOrNull("uri"))
    ?: coverUrl(optStringOrNull("coverUri"))

private fun JSONObject.musicYear(): Int? = optInt("year").takeIf { it > 0 }
    ?: optStringOrNull("releaseDate")?.take(4)?.toIntOrNull()?.takeIf { it > 0 }

fun normalizeMusicName(raw: String): String = Normalizer.normalize(raw.replace('ё', 'е').replace('Ё', 'Е'), Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT)
    .let { Normalizer.normalize(it, Normalizer.Form.NFD) }
    .filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
    .trim().replace(Regex("\\s+"), " ")

fun isSyntheticArtistId(id: String): Boolean = id.startsWith("local:") || id.startsWith("name:")

fun coverUrl(raw: String?): String? {
    if (raw.isNullOrBlank() || raw.trim().equals("null", ignoreCase = true)) return null
    val address = raw.trim().replace("%%", "400x400").let { if (it.startsWith("//")) "https:$it" else it }
    return runCatching {
        val uri = URI(if ("://" in address) address else "https://$address").normalize()
        if (uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null) uri.toString() else null
    }.getOrNull()
}
