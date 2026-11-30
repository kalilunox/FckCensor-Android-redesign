package ru.fcensor.android.data

import org.json.JSONObject
import ru.fcensor.android.model.YandexTrack
import ru.fcensor.android.model.optStringOrNull

/** Station protocol: queue is a track ID; batch-id is reserved for feedback. */
internal object WaveProtocol {
    // Reference implementation: MarshalX/yandex-music-api, _client_async/radio.py.
    private val trackIdentifier = Regex("^([0-9]+)(?::[0-9]+)?$")
    private val feedbackTypes = setOf("radioStarted", "trackStarted", "trackFinished", "skip")

    fun normalizedTrackId(value: String): String {
        val id = trackIdentifier.matchEntire(value.trim())?.groupValues?.get(1)
            ?.takeUnless { digits -> digits.all { it == '0' } }
            ?: throw ApiException("Для продолжения волны нужен ID предыдущего трека.")
        return id
    }

    fun tracksQuery(afterTrackId: String?): List<Pair<String, String>> = buildList {
        add("settings2" to "True")
        afterTrackId?.trim()?.takeIf(String::isNotEmpty)?.let { add("queue" to normalizedTrackId(it)) }
    }

    fun parseBatch(result: JSONObject): WaveBatch {
        val batchId = result.optStringOrNull("batchId") ?: throw malformed()
        val sequence = result.optJSONArray("sequence") ?: throw malformed()
        val tracks = (0 until sequence.length()).mapNotNull { index ->
            sequence.optJSONObject(index)?.optJSONObject("track")?.let(YandexTrack::fromJson)
        }.distinctBy(YandexTrack::id)
        if (tracks.isEmpty()) throw ApiException("Волна пока не вернула песни. Попробуйте ещё раз.")
        return WaveBatch(tracks, batchId)
    }

    fun feedbackQuery(batchId: String?): List<Pair<String, String>> = batchId?.trim()?.takeIf(String::isNotEmpty)
        ?.let { listOf("batch-id" to it) }.orEmpty()

    fun feedbackBody(type: String, timestamp: String, trackId: String?, playedSeconds: Double): JSONObject {
        if (type !in feedbackTypes) throw ApiException("Неизвестный тип события волны.")
        if (!playedSeconds.isFinite() || playedSeconds < 0) throw ApiException("Некорректное время прослушивания.")
        val track = trackId?.let(::normalizedTrackId)
        if (type != "radioStarted" && track == null) throw ApiException("Событию волны требуется ID трека.")
        return JSONObject().put("type", type).put("timestamp", timestamp).put("from", "mobile-radio-fckcensor").also { body ->
            track?.let { body.put("trackId", it) }
            if (type == "trackFinished" || type == "skip" || playedSeconds > 0) body.put("totalPlayedSeconds", playedSeconds)
        }
    }

    fun httpError(status: Int): ApiException = if (status == 401 || status == 403) {
        ApiException("Яндекс отклонил токен. Проверьте его в настройках аккаунта.", status)
    } else ApiException("Яндекс ответил ошибкой HTTP $status. Повторите позже.", status)

    private fun malformed() = ApiException("Формат ответа Яндекс Музыки изменился.")
}
