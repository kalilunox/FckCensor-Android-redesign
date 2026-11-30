package ru.fcensor.android.data

import android.net.Uri
import android.util.Base64
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import ru.fcensor.android.FckCensorApplication
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class StreamResolver(private val app: FckCensorApplication = FckCensorApplication.instance) {
    fun candidates(trackId: String, version: String?): List<Uri> {
        if (trackId.isBlank() || !trackId.all(Char::isDigit)) throw ApiException("Некорректный ID трека Яндекса.")
        val replacement = app.catalog.find(trackId)
        if (version == "replacement" && replacement == null) throw ApiException("Для этого трека нет доступной замены.")
        if (version != "original" && replacement != null) return listOf(Uri.parse(replacement.audioUrl))

        val token = app.tokenStore.read() ?: throw ApiException("Подключите аккаунт Яндекс Музыки.")
        val messages = mutableListOf<String>()
        val urls = mutableListOf<Uri>()
        try { urls += modern(trackId, token) } catch (error: Exception) { messages += safeMessage(error) }
        try { urls += legacy(trackId, token) } catch (error: Exception) {
            if (error is ApiException && error.status == 401) throw error
            messages += safeMessage(error)
        }
        val unique = urls.distinctBy(Uri::toString).take(5)
        if (unique.isNotEmpty()) return unique
        throw ApiException(messages.firstOrNull() ?: "Не удалось получить аудиофайл Яндекса.")
    }

    private fun modern(id: String, token: String): List<Uri> {
        val timestamp = (System.currentTimeMillis() / 1000L).toString()
        val quality = resolvedQuality()
        val message = timestamp + id + quality + "mp3raw"
        val key = SecretKeySpec("kzqU4XhfCaY6B6JTHODeq5".toByteArray(Charsets.UTF_8), "HmacSHA256")
        val mac = Mac.getInstance("HmacSHA256").apply { init(key) }
        val signature = Base64.encodeToString(mac.doFinal(message.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP).trimEnd('=')
        val envelope = app.musicApi.rawApi("get-file-info", listOf("ts" to timestamp, "trackId" to id,
            "quality" to quality, "codecs" to "mp3", "transports" to "raw", "sign" to signature), token,
            mapOf("X-Yandex-Music-Client" to "YandexMusicDesktopAppWindows/5.95.0"))
        val info = envelope.optJSONObject("result")?.optJSONObject("downloadInfo")
            ?: throw ApiException("Яндекс не предоставил обычный аудиофайл.")
        if (info.optString("transport") != "raw" || info.optBoolean("preview")) {
            throw ApiException("Яндекс не предоставил полную версию этого трека.")
        }
        val values = mutableListOf<String>()
        info.optString("url").takeIf(String::isNotBlank)?.let(values::add)
        val array = info.optJSONArray("urls")
        if (array != null) for (i in 0 until array.length()) array.optString(i).takeIf(String::isNotBlank)?.let(values::add)
        val found = values.mapNotNull(::https).distinctBy(Uri::toString)
        if (found.isEmpty()) throw ApiException("В ответе Яндекса нет адресов аудиофайла.")
        return found
    }

    private fun legacy(id: String, token: String): List<Uri> {
        val response = app.musicApi.rawApi("tracks/$id/download-info", token = token)
        val variants = response.optJSONArray("result") ?: throw ApiException("Яндекс не прислал список аудиоверсий.")
        val ordered = (0 until variants.length()).mapNotNull(variants::optJSONObject)
            .filter { it.optString("codec") == "mp3" && !it.optBoolean("preview") }
            .sortedWith(compareByDescending<org.json.JSONObject> { it.optInt("bitrateInKbps") > 0 }
                .thenBy { if (resolvedQuality() == "hq") -it.optInt("bitrateInKbps") else it.optInt("bitrateInKbps") })
        val urls = mutableListOf<Uri>()
        for (variant in ordered.take(2)) {
            val address = https(variant.optString("downloadInfoUrl")) ?: continue
            if (variant.optBoolean("direct")) { urls += address; continue }
            val result = UrlConnectionTransport().execute(address.toString(), headers = mapOf("User-Agent" to "F_ckCensor-Android"))
            if (result.status != 200) continue
            val fields = parseDownloadInfo(result.body) ?: continue
            val text = "XGRlBW9FXlekgbPrRHuSiA" + fields.path.removePrefix("/") + fields.salt
            val md5 = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            val signedUrl = "https://" + fields.host + "/get-mp3/$md5/" + fields.timestamp + fields.path
            https(signedUrl)?.let(urls::add)
        }
        if (urls.isEmpty()) throw ApiException("Не удалось получить резервную ссылку Яндекса.")
        return urls
    }

    private data class DownloadInfo(val host: String, val path: String, val timestamp: String, val salt: String)

    private fun parseDownloadInfo(bytes: ByteArray): DownloadInfo? = runCatching {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var event = parser.eventType
        var root: String? = null
        val found = mutableMapOf<String, String>()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                if (root == null) root = parser.name
                if (parser.name in setOf("host", "path", "ts", "s")) found[parser.name] = parser.nextText().trim()
            }
            event = parser.next()
        }
        if (root != "download-info") return null
        val host = found["host"] ?: return null
        val path = found["path"] ?: return null
        val timestamp = found["ts"] ?: return null
        val salt = found["s"] ?: return null
        if (path.startsWith("/") && host.none(Char::isWhitespace)) DownloadInfo(host, path, timestamp, salt) else null
    }.getOrNull()

    private fun https(raw: String?): Uri? {
        if (raw.isNullOrBlank()) return null
        val fixed = if (raw.startsWith("//")) "https:$raw" else if ("://" !in raw) "https://$raw" else raw
        val uri = Uri.parse(fixed)
        return if (uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null) uri else null
    }

    private fun resolvedQuality(): String {
        val setting = app.getSharedPreferences("library", 0).getString("audio_quality", "automatic")
        if (setting == "high") return "hq"
        if (setting == "economy") return "nq"
        val connectivity = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = connectivity.activeNetwork ?: return "nq"
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return "nq"
        return if (capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) "hq" else "nq"
    }

    private fun safeMessage(error: Exception): String = when (error) {
        is ApiException -> error.message.orEmpty()
        is java.net.UnknownHostException -> "DNS не нашёл CDN. Проверьте другую сеть."
        is java.net.SocketTimeoutException -> "Яндекс не ответил вовремя."
        else -> "Не удалось получить ссылку Яндекса."
    }
}
