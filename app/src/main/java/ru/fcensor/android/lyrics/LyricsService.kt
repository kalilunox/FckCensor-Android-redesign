package ru.fcensor.android.lyrics

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ru.fcensor.android.FckCensorApplication
import ru.fcensor.android.data.ApiException
import ru.fcensor.android.model.YandexTrack
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

 data class LyricsLine(val id: Int, val timeMs: Long?, val text: String)
data class LyricsDocument(val lines: List<LyricsLine>, val attribution: String?, val originalForReplacement: Boolean)

class LyricsService(private val context: Context) {
    suspend fun load(track: YandexTrack, replacement: Boolean, original: Boolean, replacementUrl: String?): LyricsDocument =
        withContext(Dispatchers.IO) {
            val cacheKey = "${track.id}:${if (replacement && !original) "replacement:${replacementUrl.orEmpty()}" else if (original) "plain-original" else "original"}"
            val file = File(File(context.noBackupFilesDir, "lyrics"), sha256(cacheKey) + ".txt")
            val contents = file.takeIf(File::isFile)?.readText(Charsets.UTF_8)?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (contents != null) {
                val parsed = parse(contents.optString("text"))
                if (parsed.isNotEmpty()) return@withContext LyricsDocument(parsed, contents.optString("attribution").takeIf(String::isNotBlank), contents.optBoolean("originalForReplacement"))
            }

            val text: String
            val attribution: String?
            if (replacement && !original) {
                val address = secureHttps(replacementUrl) ?: throw ApiException("Для этой версии без цензуры в базе пока нет текста.")
                text = download(address)
                attribution = "База замен"
            } else {
                var found: Pair<String, String?>? = null
                var lastError: Exception = ApiException("Текст этой песни пока недоступен.")
                for (format in if (original) listOf("TEXT") else listOf("LRC", "TEXT")) {
                    try {
                        val timestamp = (System.currentTimeMillis() / 1000L).toString()
                        val signature = sign(track.id, timestamp)
                        val response = FckCensorApplication.instance.musicApi.rawApi("tracks/${track.id}/lyrics", listOf(
                            "format" to format, "timeStamp" to timestamp, "sign" to signature))
                        val result = response.optJSONObject("result") ?: throw ApiException("Яндекс не прислал текст песни.")
                        val address = secureHttps(result.optString("downloadUrl")) ?: throw ApiException("Яндекс не прислал ссылку на текст.")
                        val writers = result.optJSONArray("writers")
                        val writerNames = (0 until (writers?.length() ?: 0)).mapNotNull { writers?.optString(it)?.takeIf(String::isNotBlank) }
                        val major = result.optJSONObject("major") ?: JSONObject()
                        val source = major.optString("prettyName").ifBlank { major.optString("name").ifBlank { "Яндекс Музыка" } }
                        found = download(address) to (if (writerNames.isEmpty()) source else "$source · ${writerNames.joinToString(", ")}")
                        break
                    } catch (error: Exception) { lastError = error }
                }
                val result = found ?: throw lastError
                text = result.first
                attribution = result.second
            }
            var lines = parse(text)
            if (lines.isEmpty()) throw ApiException("Текст этой песни пока недоступен.")
            if (replacement && original) lines = lines.map { it.copy(timeMs = null) }
            val document = LyricsDocument(lines, attribution, replacement && original)
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText(JSONObject().put("text", text).put("attribution", attribution)
                    .put("originalForReplacement", replacement && original).toString(), Charsets.UTF_8)
            }
            document
        }

    private fun sign(trackId: String, timestamp: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec("p93jhgh689SBReK6ghtw62".toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return Base64.encodeToString(mac.doFinal("$trackId$timestamp".toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun download(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", "F_ckCensor-Android/0.1.0")
        val status = connection.responseCode
        if (status != 200) throw ApiException("Сервер текста песни ответил HTTP $status.")
        val bytes = connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > 2 * 1024 * 1024) throw ApiException("Файл текста песни слишком большой.")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        return String(bytes, Charsets.UTF_8)
    }

    companion object {
        private val timestampPattern = Regex("\\[(\\d+):(\\d{2})(?:[.:](\\d{1,3}))?]")
        private val metadataPattern = Regex("(?i)^\\[(ar|ti|al|by|offset|re|ve|length|au):")
        private val offsetPattern = Regex("(?i)\\[offset:([+-]?\\d+)]")

        fun parse(text: String): List<LyricsLine> {
            val offsetSeconds = offsetPattern.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()?.div(1000.0) ?: 0.0
            val timed = mutableListOf<Pair<Long, String>>()
            val plain = mutableListOf<String>()
            for (raw in text.lineSequence()) {
                val matches = timestampPattern.findAll(raw).toList()
                if (matches.isEmpty()) {
                    val line = raw.trim()
                    if (line.isNotEmpty() && !metadataPattern.containsMatchIn(line)) plain += line
                    continue
                }
                val content = raw.substring(matches.last().range.last + 1).trim()
                for (match in matches) {
                    val minutes = match.groupValues[1].toLongOrNull() ?: continue
                    val seconds = match.groupValues[2].toLongOrNull() ?: continue
                    if (seconds >= 60) continue
                    val fraction = match.groupValues[3]
                    val fractionMs = when (fraction.length) {
                        1 -> (fraction.toLongOrNull() ?: 0L) * 100
                        2 -> (fraction.toLongOrNull() ?: 0L) * 10
                        3 -> fraction.toLongOrNull() ?: 0L
                        else -> 0L
                    }
                    val rawMs = (minutes * 60_000 + seconds * 1_000 + fractionMs - offsetSeconds * 1000).toLong().coerceAtLeast(0L)
                    timed += rawMs to content
                }
            }
            if (timed.isEmpty()) return plain.mapIndexed { index, line -> LyricsLine(index, null, line) }
            return timed.sortedBy(Pair<Long, String>::first).mapIndexed { index, (time, line) -> LyricsLine(index, time, line) }
        }

        private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        private fun secureHttps(raw: String?): String? = runCatching {
            if (raw.isNullOrBlank()) return null
            val fixed = if (raw.startsWith("//")) "https:$raw" else if ("://" !in raw) "https://$raw" else raw
            val uri = URI(fixed).normalize()
            uri.toString().takeIf { uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null }
        }.getOrNull()
    }
}
