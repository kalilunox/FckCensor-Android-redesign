package ru.fcensor.android.data

import android.content.Context
import org.json.JSONObject
import ru.fcensor.android.model.YandexTrack
import java.net.URI
import java.util.UUID

/** Sends a report only after the user confirms it in the form. */
class CensorshipReportService(
    private val context: Context,
    private val transport: HttpTransport = UrlConnectionTransport()
) {
    fun submit(track: YandexTrack, comment: String, rawSourceUrl: String, wrongReplacement: Boolean): Boolean {
        require(track.id.isNotBlank() && track.id.all(Char::isDigit)) { "У этой песни нет числового ID для формы." }
        val sourceUrl = validateSourceUrl(rawSourceUrl)
        val preferences = context.getSharedPreferences("reports", Context.MODE_PRIVATE)
        val clientId = preferences.getString("client_id", null) ?: UUID.randomUUID().toString().also {
            preferences.edit().putString("client_id", it).apply()
        }
        val payload = JSONObject()
            .put("track_id", track.id.toLong())
            .put("type", "track")
            .put("replaced", false)
            .put("title", track.title.take(300))
            .put("artists", track.displayArtist.take(300))
            .put("client_id", clientId)
        comment.trim().take(500).takeIf(String::isNotBlank)?.let { payload.put("comment", it) }
        sourceUrl?.let { payload.put("source_url", it) }
        if (wrongReplacement) payload.put("wrong", true)

        val response = try {
            transport.execute(
                REPORTS_ENDPOINT,
                method = "POST",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "apikey" to PUBLIC_REPORT_KEY,
                    "Authorization" to "Bearer $PUBLIC_REPORT_KEY"
                ),
                body = payload.toString().toByteArray(Charsets.UTF_8)
            )
        } catch (error: Exception) {
            throw ApiException("Не удалось отправить форму. Проверьте интернет и повторите.")
        }
        if (response.status in 200..299 || response.status == 409) return true
        throw ApiException("Сервер формы ответил HTTP ${response.status}. Попробуйте позже.", response.status)
    }

    companion object {
        private const val REPORTS_ENDPOINT = "https://mrqlfhiqjinueibsxnof.supabase.co/rest/v1/reports"
        // Public publishable key used by the original desktop client; it grants report submission only.
        private const val PUBLIC_REPORT_KEY = "sb_publishable_6yhyZv93vTD26vz-F4VQSQ_pN12qEMn"
        private val forbiddenExtensions = setOf(".exe", ".msi", ".bat", ".cmd", ".scr", ".apk", ".dmg", ".pkg", ".zip", ".rar", ".7z", ".js", ".vbs", ".ps1")

        internal fun validateSourceUrl(raw: String): String? {
            val value = raw.trim()
            if (value.isEmpty()) return null
            require(value.length <= 500 && value.none { it.code <= 32 }) {
                "Ссылка должна быть короче 500 символов и не содержать пробелы."
            }
            val uri = runCatching { URI(value).normalize() }.getOrNull()
                ?: throw ApiException("Укажите корректную ссылку http:// или https://.")
            require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
                "Подойдут только ссылки http:// и https://."
            }
            require(!uri.host.isNullOrBlank() && uri.userInfo == null) {
                "Ссылка должна вести на страницу и не содержать логин или пароль."
            }
            val path = uri.path.orEmpty().lowercase()
            require(forbiddenExtensions.none(path::endsWith)) {
                "Нужна ссылка на страницу с песней, а не на файл программы или архив."
            }
            return uri.toASCIIString()
        }
    }
}
