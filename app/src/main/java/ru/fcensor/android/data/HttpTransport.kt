package ru.fcensor.android.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class HttpResult(val status: Int, val body: ByteArray, val headers: Map<String, List<String>>)
interface HttpTransport {
    fun execute(url: String, method: String = "GET", headers: Map<String, String> = emptyMap(),
                body: ByteArray? = null, timeoutMs: Int = 25_000): HttpResult

    suspend fun executeAsync(url: String, method: String = "GET", headers: Map<String, String> = emptyMap(),
                             body: ByteArray? = null, timeoutMs: Int = 25_000): HttpResult = withContext(Dispatchers.IO) {
        execute(url, method, headers, body, timeoutMs)
    }
}

class UrlConnectionTransport(private val openConnection: (String) -> HttpURLConnection = {
    URL(it).openConnection() as HttpURLConnection
}) : HttpTransport {
    override fun execute(url: String, method: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResult {
        val connection = openConnection(url)
        return executeConnection(connection, method, headers, body, timeoutMs)
    }

    override suspend fun executeAsync(url: String, method: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResult =
        suspendCancellableCoroutine { continuation ->
            val connection = openConnection(url)
            continuation.invokeOnCancellation { connection.disconnect() }
            searchExecutor.execute {
                if (continuation.isActive) {
                    try {
                        val response = executeConnection(connection, method, headers, body, timeoutMs)
                        if (continuation.isActive) continuation.resume(response)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                } else connection.disconnect()
            }
        }

    private fun executeConnection(connection: HttpURLConnection, method: String, headers: Map<String, String>,
                                  body: ByteArray?, timeoutMs: Int): HttpResult {
        try {
        connection.requestMethod = method
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.instanceFollowRedirects = true
        connection.useCaches = false
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body) }
        }
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        val bytes = stream?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= 12 * 1024 * 1024) { "Ответ сервера слишком большой." }
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } ?: ByteArray(0)
        return HttpResult(status, bytes, connection.headerFields.filterKeys { it != null })
        } finally { connection.disconnect() }
    }

    companion object {
        private val searchExecutor = Executors.newFixedThreadPool(2) { task ->
            Thread(task, "fckcensor-search-http").apply { isDaemon = true }
        }
    }
}
