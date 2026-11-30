package ru.fcensor.android.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ru.fcensor.android.model.*
import ru.fcensor.android.model.coverUrl
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal data class ParsedCatalog(
    val tracks: Map<String, ReplacementTrack>,
    val metadata: Map<String, JSONObject>,
    val albums: List<MusicAlbum>
)

class ReplacementCatalog(context: Context) {
    private val file = File(context.filesDir, "catalog-v2.json")
    private val metadataFile = AtomicFile(File(context.filesDir, "catalog-metadata-v1.json"))
    private data class CatalogState(val parsed: ParsedCatalog, val index: CatalogSearchIndex)
    private var sourceSnapshot = ParsedCatalog(emptyMap(), emptyMap(), emptyList())
    private var metadataById: Map<String, YandexTrack> = emptyMap()
    @Volatile private var state = CatalogState(sourceSnapshot, CatalogSearchIndex(emptyList(), emptyList()))
    private val refreshLock = Mutex()
    private val cachedLoad = CoroutineScope(SupervisorJob() + Dispatchers.IO).async<Unit> {
        if (file.isFile) runCatching { publish(parseSnapshot(file.readBytes())) }
    }
    private val tracks get() = state.parsed.tracks
    private val albums get() = state.parsed.albums
    @Volatile var lastUpdated: Long = file.lastModified()
        private set

    suspend fun awaitLoaded() { cachedLoad.await() }
    fun find(id: String): ReplacementTrack? = tracks[id]
    fun all(): List<ReplacementTrack> = tracks.values.toList()

    fun localTracks(ids: List<String>): List<YandexTrack> = state.index.tracks(ids)

    fun localArtistForTrack(id: String): Artist? {
        return state.index.artistForTrack(id)
    }

    fun localAlbumsFor(artist: Artist): List<MusicAlbum> = albums.filter { album ->
        album.localTrackIds.any { it in artist.localTrackIds } ||
            (artist.id.toLongOrNull() != null && album.artistId?.toLongOrNull() != null && album.artistId == artist.id) ||
            ((artist.id.toLongOrNull() == null || album.artistId?.toLongOrNull() == null) &&
                normalizeMusicName(album.artist) == normalizeMusicName(artist.name))
    }

    fun search(query: String): CatalogSearchResult {
        return state.index.search(query)
    }

    private fun publish(snapshot: ParsedCatalog) {
        val metadata = if (metadataById.isEmpty()) readMetadataCache(snapshot.tracks.keys)
            else metadataById.filterKeys { it in snapshot.tracks }
        val enriched = snapshot.copy(tracks = enrichReplacementTracks(snapshot.tracks, metadata))
        val index = CatalogSearchIndex(enriched.tracks.values.map(::toYandexTrack), enriched.albums)
        sourceSnapshot = snapshot
        metadataById = metadata
        state = CatalogState(enriched, index)
    }

    suspend fun enrichMetadata(tracks: List<YandexTrack>): Boolean = withContext(Dispatchers.IO) {
        awaitLoaded()
        refreshLock.withLock {
            val updated = metadataById.toMutableMap()
            for (track in tracks) {
                if (track.id !in sourceSnapshot.tracks) continue
                val previous = updated[track.id]
                updated[track.id] = (previous?.let { mergeTrackMetadata(track, it) } ?: track).copy(isLocal = false)
            }
            if (updated == metadataById) return@withLock false
            writeMetadataCache(updated, sourceSnapshot.tracks.keys)
            val previousTracks = state.parsed.tracks
            metadataById = updated
            publish(sourceSnapshot)
            previousTracks != state.parsed.tracks
        }
    }

    private fun readMetadataCache(replacementIds: Set<String>): Map<String, YandexTrack> = runCatching {
        metadataFile.openRead().use { decodeReplacementMetadataCache(it.readBytes(), replacementIds) }
    }.getOrDefault(emptyMap())

    private fun writeMetadataCache(metadata: Map<String, YandexTrack>, replacementIds: Set<String>) {
        val output = metadataFile.startWrite()
        try {
            output.write(encodeReplacementMetadataCache(metadata, replacementIds))
            metadataFile.finishWrite(output)
        } catch (error: Exception) {
            metadataFile.failWrite(output)
            throw error
        }
    }

    suspend fun refresh(force: Boolean = false): Int = withContext(Dispatchers.IO) {
        awaitLoaded()
        refreshLock.withLock {
        if (!force && System.currentTimeMillis() - lastUpdated < 10 * 60 * 1000 && tracks.isNotEmpty()) return@withContext tracks.size
        val connection = URL(SOURCE).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("User-Agent", "F_ckCensor-Android")
        try {
        val response = connection.responseCode
        if (response != 200) throw ApiException("База замен не обновилась (HTTP $response). Сохранённая база остаётся доступной.")
        val bytes = connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= 64 * 1024 * 1024) { "Файл базы замен слишком большой." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val parsed = parseSnapshot(bytes)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        publish(parsed)
        if (metadataFile.baseFile.isFile || metadataById.isNotEmpty()) writeMetadataCache(metadataById, parsed.tracks.keys)
        lastUpdated = System.currentTimeMillis()
        parsed.tracks.size
        } finally { connection.disconnect() }
        }
    }

    companion object {
        const val SOURCE = "https://raw.githubusercontent.com/fcensor-data/FkCensorData/refs/heads/main/list_v2.json"

        fun parse(bytes: ByteArray): Map<String, ReplacementTrack> = parseSnapshot(bytes).tracks

        internal fun searchSnapshot(bytes: ByteArray, query: String): CatalogSearchResult {
            val snapshot = parseSnapshot(bytes)
            val localTracks = snapshot.tracks.values.map(::toYandexTrack)
            return CatalogSearchIndex(localTracks, snapshot.albums).search(query)
        }

        internal fun parseSnapshot(bytes: ByteArray): ParsedCatalog {
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val sources = root.optJSONArray("sources") ?: throw ApiException("Непонятный формат базы замен.")
            val metadata = linkedMapOf<String, JSONObject>()
            val albums = linkedMapOf<String, JSONObject>()
            val storages = mutableListOf<JSONObject>()
            for (i in 0 until sources.length()) {
                val source = sources.optJSONObject(i) ?: continue
                if (!supported(source.opt("supportedVersions"))) continue
                source.optJSONObject("tracks")?.let { objectEntries(it) { id, value -> if (value is JSONObject) metadata.putIfAbsent(id, value) } }
                source.optJSONObject("albums")?.let { objectEntries(it) { id, value -> if (value is JSONObject) albums.putIfAbsent(id, value) } }
                source.optJSONArray("tracksStorages")?.let { storage ->
                    for (j in 0 until storage.length()) storage.optJSONObject(j)?.let(storages::add)
                }
            }

            albums.toSortedMap().forEach { (albumId, album) ->
                val volumes = album.optJSONArray("volumes") ?: return@forEach
                for (i in 0 until volumes.length()) {
                    val volume = volumes.optJSONArray(i) ?: continue
                    for (j in 0 until volume.length()) {
                        val entry = volume.opt(j)
                        val id = if (entry is JSONObject) entry.idString("id") else entry?.toString()
                        if (id != null) {
                            val value = metadata.getOrPut(id) { JSONObject() }
                            if (entry is JSONObject) objectEntries(entry) { key, raw ->
                                if (!value.has(key) || value.isNull(key) || (value.opt(key) is String && value.optString(key).isBlank()) ||
                                    (key == "artists" && (value.optJSONArray(key)?.length() ?: 0) == 0)) value.put(key, raw)
                            }
                            if (value.optStringOrNull("title") == null && entry is JSONObject) entry.optStringOrNull("title")?.let { value.put("title", it) }
                            if ((value.optJSONArray("artists")?.length() ?: 0) == 0) {
                                album.optJSONArray("artists")?.takeIf { it.length() > 0 }?.let { value.put("artists", it) }
                            }
                            if (value.optStringOrNull("coverUri") == null) album.optStringOrNull("coverUri")?.let { value.put("coverUri", it) }
                            if (value.idString("albumId") == null) value.put("albumId", albumId)
                            if (value.optStringOrNull("albumTitle") == null) value.put("albumTitle", album.optString("title"))
                            if (value.optInt("albumYear") <= 0) value.put("albumYear", albumYear(album))
                            if (value.optInt("albumPosition") <= 0) value.put("albumPosition", j + 1)
                        }
                    }
                }
            }

            val result = linkedMapOf<String, ReplacementTrack>()
            for (storage in storages) {
                val template = storage.optString("urlTemplate").takeIf(String::isNotBlank)
                storage.optJSONObject("tracks")?.let { entries ->
                    objectEntries(entries) { id, raw ->
                        val detail = raw as? JSONObject ?: JSONObject().put("url", raw)
                        addTrack(result, id, detail.opt("url"), detail, template, metadata[id])
                    }
                }
                storage.optJSONArray("trackIds")?.let { ids ->
                    for (i in 0 until ids.length()) {
                        val raw = ids.opt(i)
                        val detail = raw as? JSONObject ?: JSONObject()
                        val id = detail.idString("id") ?: raw?.toString() ?: continue
                        addTrack(result, id, id, detail, template, metadata[id], templateId = true)
                    }
                }
            }
            if (result.isEmpty()) throw ApiException("В базе нет совместимых аудиозамен.")
            val localAlbums = albums.mapNotNull { (albumId, album) ->
                val artists = album.optJSONArray("artists") ?: JSONArray()
                val artistObjects = (0 until artists.length()).mapNotNull { artists.optJSONObject(it) }
                val artistName = artistObjects.mapNotNull { it.optString("name").takeIf(String::isNotBlank) }.joinToString(", ")
                val trackIds = mutableListOf<String>()
                val volumes = album.optJSONArray("volumes") ?: JSONArray()
                for (i in 0 until volumes.length()) {
                    val volume = volumes.optJSONArray(i) ?: continue
                    for (j in 0 until volume.length()) {
                        val row = volume.opt(j)
                        val id = if (row is JSONObject) row.idString("id") else row?.toString()
                        if (id != null && id in result) trackIds += id
                    }
                }
                if (trackIds.isEmpty()) return@mapNotNull null
                MusicAlbum(albumId, album.optString("title", "Альбом"), artistName,
                    artistObjects.firstOrNull()?.idString("id"), coverUrl(album.optString("coverUri")),
                    albumYear(album), trackIds.distinct(), isLocal = true)
            }
            return ParsedCatalog(result, metadata, localAlbums)
        }

        private fun addTrack(output: MutableMap<String, ReplacementTrack>, id: String, raw: Any?, details: JSONObject,
                             template: String?, meta: JSONObject?, templateId: Boolean = false) {
            if (id in output || raw == null) return
            val value = when (raw) { is String -> raw; is Number -> raw.toString(); else -> return }
            val address = if (templateId || "://" !in value) template?.replace("%%", value) ?: return else value
            val audio = secureHttps(address) ?: return
            val artists = meta?.optJSONArray("artists") ?: JSONArray()
            val artistNames = (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optStringOrNull("name") }
            val artistMeta = artists.optJSONObject(0)
            val baseTitle = meta?.optStringOrNull("title") ?: "Трек $id"
            val version = meta?.optStringOrNull("version")
            val lyrics = meta?.optJSONObject("__fckCensor")?.optStringOrNull("lyrics")?.let(::secureHttps)
            output[id] = ReplacementTrack(id, baseTitle + (version?.let { " ($it)" } ?: ""),
                artistNames.joinToString(", ").ifBlank { "Исполнитель не указан" },
                coverUrl(meta?.optString("coverUri")), audio, details.optLong("durationMs").takeIf { it > 0 }
                    ?: meta?.optLong("durationMs")?.takeIf { it > 0 },
                artistMeta?.idString("id"), meta?.idString("albumId"), lyrics,
                meta?.optString("albumTitle")?.takeIf(String::isNotBlank), meta?.optInt("albumYear")?.takeIf { it > 0 },
                meta?.optInt("albumPosition")?.takeIf { it > 0 })
        }

        private fun albumYear(album: JSONObject): Int? = album.optInt("year").takeIf { it > 0 }
            ?: album.optString("releaseDate").take(4).toIntOrNull()?.takeIf { it > 0 }

        private fun objectEntries(obj: JSONObject, block: (String, Any?) -> Unit) {
            val keys = obj.keys()
            while (keys.hasNext()) { val key = keys.next(); block(key, obj.opt(key)) }
        }

        private fun supported(raw: Any?): Boolean {
            if (raw == null) return true
            val constraints = when (raw) {
                is JSONArray -> (0 until raw.length()).map { raw.optString(it) }
                is String -> raw.split("&")
                else -> emptyList()
            }
            return constraints.all(::supports)
        }

        private fun supports(input: String): Boolean {
            val match = Regex("^(>=|<=|!=|[><=^~])?\\s*(\\d+(?:\\.\\d+)*)$").find(input.trim()) ?: return true
            val op = match.groupValues[1].ifEmpty { ">=" }
            val required = match.groupValues[2].split(".").mapNotNull(String::toIntOrNull)
            val current = listOf(2, 0, 0)
            fun cmp(a: List<Int>, b: List<Int>): Int {
                for (i in 0 until maxOf(a.size, b.size)) {
                    val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                    if (x != y) return x.compareTo(y)
                }
                return 0
            }
            val compared = cmp(current, required)
            return when (op) {
                ">" -> compared > 0
                ">=" -> compared >= 0
                "<" -> compared < 0
                "<=" -> compared <= 0
                "=" -> compared == 0
                "!=" -> compared != 0
                "^", "~" -> {
                    val major = required.getOrElse(0) { 0 }; val minor = required.getOrElse(1) { 0 }; val patch = required.getOrElse(2) { 0 }
                    val upper = if (op == "~") { if (required.size == 1) listOf(major + 1, 0, 0) else listOf(major, minor + 1, 0) }
                        else if (major > 0 || required.size == 1) listOf(major + 1, 0, 0)
                        else if (minor > 0 || required.size == 2) listOf(0, minor + 1, 0) else listOf(0, 0, patch + 1)
                    compared >= 0 && cmp(current, upper) < 0
                }
                else -> false
            }
        }

        private fun secureHttps(raw: String): String? = runCatching {
            val fixed = if (raw.startsWith("//")) "https:$raw" else if ("://" !in raw) "https://$raw" else raw
            val uri = java.net.URI(fixed).normalize()
            if (uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null) uri.toString() else null
        }.getOrNull()
    }
}

private fun toYandexTrack(replacement: ReplacementTrack) = YandexTrack(replacement.id, replacement.title,
    replacement.artist, replacement.cover, replacement.durationMs, replacement.artistId, replacement.albumId,
    isLocal = true, albumTitle = replacement.albumTitle, albumYear = replacement.albumYear,
    albumPosition = replacement.albumPosition)

private fun localArtistKeyForTrack(track: YandexTrack): String = track.artistId?.let { "id:$it" }
    ?: "name:${normalizeMusicName(track.displayArtist)}"

/** An immutable snapshot: expensive conversion and normalization run once per catalog update. */
internal class CatalogSearchIndex(allTracks: List<YandexTrack>, albums: List<MusicAlbum>) {
    private data class Row(val track: YandexTrack, val title: String, val artist: String, val album: String,
                           val artistKey: String, val searchableText: String)
    private val tracksById = allTracks.associateBy(YandexTrack::id)
    private val albumsById = albums.associateBy(MusicAlbum::id)
    private val albumTitleByTrackId = albums.flatMap { album -> album.localTrackIds.map { it to album.title } }.toMap()
    private val rows = tracksById.values.map { track ->
        val title = normalizeMusicName(track.title)
        val artist = normalizeMusicName(track.displayArtist)
        val album = normalizeMusicName(track.albumId?.let { albumsById[it]?.title }
            ?: track.albumTitle ?: albumTitleByTrackId[track.id].orEmpty())
        Row(track, title, artist, album, localArtistKeyForTrack(track), "$title $artist $album ${track.id}")
    }
    private val rowsByTrackId = rows.associateBy { it.track.id }
    private val artistGroups = rows.groupBy(Row::artistKey)
    private val artistsByKey = artistGroups.mapValues { (key, group) ->
        val first = group.first().track
        Artist(first.artistId ?: "local:$key", first.displayArtist, group.firstNotNullOfOrNull { it.track.cover },
            group.map { it.track.id }, isLocal = true)
    }

    fun tracks(ids: List<String>): List<YandexTrack> = ids.distinct().mapNotNull(tracksById::get)
    fun artistForTrack(id: String): Artist? = rowsByTrackId[id]?.artistKey?.let(artistsByKey::get)

    fun search(query: String): CatalogSearchResult {
        val needle = normalizeMusicName(query)
        if (needle.isBlank()) return CatalogSearchResult(emptyList(), emptyList())
        val words = needle.split(' ')
        val matched = rows.asSequence().filter { row -> words.all { row.searchableText.contains(it) } }
            .sortedWith(compareBy<Row> { row -> when {
                row.title == needle -> 0
                row.artist == needle -> 1
                row.title.startsWith(needle) -> 2
                row.artist.startsWith(needle) -> 3
                row.album == needle -> 4
                else -> 5
            } }.thenBy(Row::title).thenBy { it.track.id }).toList()
        val artistKeys = matched.mapTo(linkedSetOf(), Row::artistKey)
        val artists = artistKeys.mapNotNull(artistsByKey::get)
            .sortedWith(compareBy<Artist> { if (normalizeMusicName(it.name) == needle) 0 else 1 }.thenBy(Artist::name))
        return CatalogSearchResult(artists, matched.map(Row::track))
    }
}
