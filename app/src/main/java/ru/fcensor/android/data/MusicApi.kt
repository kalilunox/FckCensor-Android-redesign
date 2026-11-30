package ru.fcensor.android.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ru.fcensor.android.model.*
import ru.fcensor.android.security.TokenStore
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class MusicSearchResult(val artists: List<Artist>, val tracks: List<YandexTrack>)
data class AccountSnapshot(val uid: String, val liked: List<YandexTrack>)
data class WaveBatch(val tracks: List<YandexTrack>, val batchId: String)
class ApiException(message: String, val status: Int? = null) : Exception(message)

class MusicApi(context: Context, private val tokenStore: TokenStore,
               private val transport: HttpTransport = UrlConnectionTransport()) {
    private val base = "https://api.music.yandex.net"

    fun search(text: String): MusicSearchResult {
        if (text.isBlank()) return MusicSearchResult(emptyList(), emptyList())
        val result = data("search", listOf("text" to text.trim(), "type" to "all", "page" to "0",
            "nocorrect" to "False", "playlist-in-best" to "True"))
        return parseSearchResult(result)
    }

    suspend fun searchAsync(text: String): MusicSearchResult {
        if (text.isBlank()) return MusicSearchResult(emptyList(), emptyList())
        val token = withContext(Dispatchers.IO) { savedToken() }
        val address = apiUrl("search", listOf("text" to text.trim(), "type" to "all", "page" to "0",
            "nocorrect" to "False", "playlist-in-best" to "True"))
        val response = try {
            transport.executeAsync(address, headers = mapOf("Authorization" to "OAuth $token", "Accept-Language" to "ru",
                "User-Agent" to "F_ckCensor-Android/0.1.0"), timeoutMs = 6_000)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { throw networkError(error) }
        if (response.status == 401 || response.status == 403) throw unauthorized(response.status)
        if (response.status != 200) throw responseError(response.status)
        return withContext(Dispatchers.Default) {
            val result = parseObject(response.body).optJSONObject("result") ?: throw malformed()
            parseSearchResult(result)
        }
    }

    private fun parseSearchResult(result: JSONObject): MusicSearchResult {
        val artists = result.optJSONObject("artists")?.optJSONArray("results").toObjects().mapNotNull(Artist::fromJson)
        val tracks = result.optJSONObject("tracks")?.optJSONArray("results").toObjects().mapNotNull(YandexTrack::fromJson)
        return MusicSearchResult(artists, tracks)
    }

    fun account(token: String? = null): AccountSnapshot {
        val effectiveToken = token ?: savedToken()
        val status = data("account/status", token = effectiveToken)
        val account = status.optJSONObject("account") ?: throw malformed()
        val uid = account.idString("uid")?.takeIf { it.all(Char::isDigit) } ?: throw malformed()
        val likes = data("users/$uid/likes/tracks", token = effectiveToken).optJSONObject("library")
            ?.optJSONArray("tracks")?.toObjects() ?: throw malformed()
        val ids = likes.mapNotNull { it.idString("id") }.distinct()
        val tracksById = fetchTracks(ids, effectiveToken).associateBy(YandexTrack::id)
        return AccountSnapshot(uid, ids.map { tracksById[it] ?: YandexTrack(it, "Трек $it", "Метаданные недоступны") })
    }

    fun dislikes(uid: String): Set<String> {
        val rows = data("users/$uid/dislikes/tracks").optJSONObject("library")?.optJSONArray("tracks").toObjects()
        return rows.mapNotNull { it.idString("id") }.toSet()
    }

    fun playlists(uid: String): List<MusicPlaylist> {
        val own = result("users/$uid/playlists/list").arrayOrEmpty().toObjects().mapNotNull { MusicPlaylist.fromJson(it, uid) }
        val liked = result("users/$uid/likes/playlists").arrayOrEmpty().toObjects().mapNotNull {
            it.optJSONObject("playlist")?.let { p -> MusicPlaylist.fromJson(p) }
        }
        return (own + liked).distinctBy(MusicPlaylist::id)
    }

    fun playlistTracks(playlist: MusicPlaylist): List<YandexTrack> {
        val path = "users/" + playlist.owner + "/playlists/" + playlist.kind
        val container = result(path) as? JSONObject ?: throw malformed()
        val entries = container.optJSONArray("tracks").toObjects()
        val embedded = linkedMapOf<String, YandexTrack>()
        val ids = entries.mapNotNull { row ->
            val nested = row.optJSONObject("track")?.let(YandexTrack::fromJson)
            if (nested != null) embedded[nested.id] = nested
            nested?.id ?: row.idString("id")
        }
        embedded.putAll(fetchTracks(ids.filterNot(embedded::containsKey).distinct()).associateBy(YandexTrack::id))
        return ids.mapNotNull(embedded::get)
    }

    fun react(uid: String, trackId: String, dislike: Boolean, remove: Boolean): Boolean {
        val section = if (dislike) "dislikes" else "likes"
        val action = if (remove) "remove" else "add-multiple"
        val result = data("users/$uid/$section/tracks/$action", method = "POST", form = listOf("track-ids" to trackId))
        return result.idString("revision")?.toLongOrNull()?.let { it >= 0 } == true
    }

    fun waveStations(): List<WaveStation> = result("rotor/stations/list", listOf("language" to "ru"))
        .arrayOrEmpty().toObjects().mapNotNull(WaveStation::fromJson).distinctBy(WaveStation::id)

    fun personalWaveSettings(): JSONObject? = runCatching {
        result("rotor/station/user:onyourwave/info").arrayOrEmpty().optJSONObject(0)?.optJSONObject("settings2")
    }.getOrNull()

    fun setWaveSettings(station: String, mood: String, diversity: String, language: String) {
        val path = "rotor/station/" + pathPart(station) + "/settings3"
        val response = data(path, method = "POST", json = JSONObject().put("moodEnergy", mood)
            .put("diversity", diversity).put("language", language).put("type", "rotor"))
        if (response.optString("result") != "ok") throw malformed()
    }

    fun wave(station: String, afterTrackId: String? = null): WaveBatch {
        val result = data("rotor/station/" + pathPart(station) + "/tracks", WaveProtocol.tracksQuery(afterTrackId))
        return WaveProtocol.parseBatch(result)
    }

    fun waveFeedback(station: String, batch: String?, type: String, track: String? = null, playedSeconds: Double = 0.0) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val body = WaveProtocol.feedbackBody(type, timestamp, track, playedSeconds)
        val query = WaveProtocol.feedbackQuery(batch)
        val answer = data("rotor/station/" + pathPart(station) + "/feedback", query, method = "POST", json = body)
        if (answer.optString("result") != "ok") throw malformed()
    }

    fun artistReference(trackId: String, knownId: String?): String =
        knownId ?: fetchTracks(listOf(trackId)).firstOrNull()?.artistId ?: throw ApiException("Не удалось найти страницу исполнителя.")

    fun artistDetails(id: String): Pair<Artist, List<YandexTrack>> {
        val result = data("artists/" + id + "/brief-info")
        val artistObject = result.optJSONObject("artist") ?: throw malformed()
        val artist = Artist.fromJson(artistObject)
            ?: Artist.fromJson(JSONObject(artistObject.toString()).put("id", id)) ?: throw malformed()
        return artist to result.optJSONArray("popularTracks").toObjects().mapNotNull(YandexTrack::fromJson)
    }

    fun artistAlbums(id: String, page: Int): Pair<List<MusicAlbum>, Boolean> {
        val result = data("artists/$id/direct-albums",
            listOf("page" to page.toString(), "page-size" to "20", "sort-by" to "year"))
        val albums = result.optJSONArray("albums").toObjects().mapNotNull(MusicAlbum::fromJson)
        val total = result.optJSONObject("pager")?.optInt("total", -1) ?: -1
        return albums to if (total >= 0) (page + 1) * 20 < total else albums.size == 20
    }

    fun albumTracks(id: String): Pair<MusicAlbum, List<YandexTrack>> {
        val result = data("albums/$id/with-tracks")
        return parseAlbumTrackList(result) ?: throw malformed()
    }

    fun rawApi(path: String, query: List<Pair<String, String>> = emptyList(), token: String? = null, extraHeaders: Map<String, String> = emptyMap()): JSONObject {
        val response = execute(apiUrl(path, query), token ?: savedToken(), extra=extraHeaders)
        if (response.status == 401 || response.status == 403) throw unauthorized(response.status)
        if (response.status != 200) throw responseError(response.status)
        return parseObject(response.body)
    }

    fun tracks(ids: List<String>): List<YandexTrack> = fetchTracks(ids)

    private fun fetchTracks(ids: List<String>, token: String? = null): List<YandexTrack> =
        ids.distinct().chunked(100).flatMap { chunk ->
            if (chunk.isEmpty()) emptyList() else {
                val result = data("tracks", listOf("track-ids" to chunk.joinToString(",")), token = token)
                (result.optJSONArray("result") ?: JSONArray()).toObjects().mapNotNull(YandexTrack::fromJson)
            }
        }

    private fun result(path: String, query: List<Pair<String, String>> = emptyList(), token: String? = null): Any? {
        val envelope = rawApi(path, query, token)
        if (!envelope.has("result")) throw malformed()
        return envelope.opt("result")
    }

    private fun data(path: String, query: List<Pair<String, String>> = emptyList(), method: String = "GET",
                     json: JSONObject? = null, form: List<Pair<String, String>> = emptyList(), token: String? = null): JSONObject {
        val effectiveToken = token ?: savedToken()
        val address = apiUrl(path, query)
        val headers = linkedMapOf("Content-Type" to "application/json")
        var payload: ByteArray? = null
        if (json != null) payload = json.toString().toByteArray(StandardCharsets.UTF_8)
        else if (form.isNotEmpty()) {
            headers["Content-Type"] = "application/x-www-form-urlencoded"
            payload = form.joinToString("&") { enc(it.first) + "=" + enc(it.second) }.toByteArray(StandardCharsets.UTF_8)
        }
        val response = execute(address, effectiveToken, method, headers, payload)
        if (response.status == 401 || response.status == 403) throw unauthorized(response.status)
        if (response.status != 200) throw responseError(response.status)
        val envelope = parseObject(response.body)
        if (!envelope.has("result")) throw malformed()
        val value = envelope.opt("result")
        return if (value is JSONObject) value else JSONObject().put("result", value)
    }

    private fun execute(url: String, token: String, method: String = "GET", extra: Map<String, String> = emptyMap(),
                        payload: ByteArray? = null): HttpResult {
        if (token.isBlank()) throw ApiException("Подключите аккаунт Яндекс Музыки.")
        val headers = linkedMapOf("Authorization" to "OAuth $token", "Accept-Language" to "ru",
            "User-Agent" to "F_ckCensor-Android/0.1.0").apply { putAll(extra) }
        return try { transport.execute(url, method, headers, payload) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            throw networkError(error)
        }
    }

    private fun networkError(error: Exception): ApiException = ApiException(when (error) {
        is java.net.UnknownHostException -> "DNS не нашёл сервер. Попробуйте другую сеть."
        is java.net.SocketTimeoutException -> "Сервер не ответил вовремя."
        else -> "Проверьте подключение к интернету и повторите."
    })

    private fun savedToken(): String = tokenStore.read() ?: throw ApiException("Подключите аккаунт Яндекс Музыки.")
    private fun apiUrl(path: String, query: List<Pair<String, String>>): String {
        val suffix = if (query.isEmpty()) "" else query.joinToString("&", prefix = "?") { enc(it.first) + "=" + enc(it.second) }
        return "$base/" + path.trimStart('/') + suffix
    }
    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    private fun pathPart(value: String): String = value.split("/").joinToString("/") { enc(it) }
    private fun malformed() = ApiException("Формат ответа Яндекс Музыки изменился.")
    private fun unauthorized(code: Int) = WaveProtocol.httpError(code)
    private fun responseError(code: Int) = WaveProtocol.httpError(code)
    private fun parseObject(data: ByteArray): JSONObject = try { JSONObject(String(data, StandardCharsets.UTF_8)) }
        catch (_: Exception) { throw malformed() }

    private fun Any?.arrayOrEmpty(): JSONArray = this as? JSONArray ?: JSONArray()
    private fun JSONArray?.toObjects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }
}

internal fun parseAlbumTrackList(result: JSONObject): Pair<MusicAlbum, List<YandexTrack>>? {
    val album = MusicAlbum.fromJson(result) ?: return null
    val volumes = result.optJSONArray("volumes") ?: JSONArray()
    val tracks = mutableListOf<YandexTrack>()
    var positionInAlbum = 0
    for (volumeIndex in 0 until volumes.length()) {
        val rows = when (val volume = volumes.opt(volumeIndex)) {
            is JSONArray -> volume
            is JSONObject -> volume.optJSONArray("tracks") ?: JSONArray()
            else -> JSONArray()
        }
        for (rowIndex in 0 until rows.length()) {
            positionInAlbum++
            val track = rows.optJSONObject(rowIndex)?.let(YandexTrack::fromJson) ?: continue
            tracks += track.copy(albumId = album.id, albumTitle = album.title, albumYear = album.year ?: track.albumYear,
                artist = track.artist.ifBlank { album.artist }, artistId = track.artistId ?: album.artistId,
                cover = track.cover ?: album.cover, albumPosition = track.albumPosition ?: positionInAlbum)
        }
    }
    return album to tracks
}
