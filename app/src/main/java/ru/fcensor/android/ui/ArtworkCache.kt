package ru.fcensor.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal object ArtworkCache {
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val MAX_DISK_BYTES = 100L * 1024 * 1024
    private val memory = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = Semaphore(4)
    private val lock = Any()
    private val inflight = mutableMapOf<String, Deferred<Bitmap?>>()

    suspend fun load(context: Context, address: String): Bitmap? {
        memory.get(address)?.let { return it }
        // A recycled list row must not cancel the same cover requested by another visible row.
        val pending = synchronized(lock) {
            inflight[address] ?: scope.async {
                requests.withPermit { runCatching { loadBlocking(context.applicationContext, address) }.getOrNull() }
            }.also { task ->
                inflight[address] = task
                task.invokeOnCompletion { synchronized(lock) { if (inflight[address] === task) inflight.remove(address) } }
            }
        }
        return pending.await()
    }

    private fun loadBlocking(context: Context, address: String): Bitmap? {
        val uri = Uri.parse(address)
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.userInfo != null) return null
        memory.get(address)?.let { return it }

        val directory = File(context.cacheDir, "artwork")
        val file = File(directory, sha256(address) + ".img")
        if (file.isFile && file.length() in 1..MAX_IMAGE_BYTES.toLong()) {
            decode(file.readBytes())?.let { bitmap ->
                file.setLastModified(System.currentTimeMillis())
                memory.put(address, bitmap)
                return bitmap
            }
            file.delete()
        }

        val connection = URL(address).openConnection() as? HttpURLConnection ?: return null
        connection.connectTimeout = 7_000
        connection.readTimeout = 10_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "F_ckCensor-Android/0.1.0")
        connection.setRequestProperty("Accept", "image/jpeg,image/png,image/webp;q=0.9,*/*;q=0.5")
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            if (!connection.url.protocol.equals("https", true)) return null
            if (connection.contentLengthLong > MAX_IMAGE_BYTES) return null
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_IMAGE_BYTES) return null
                    output.write(buffer, 0, count)
                }
            }
            val bytes = output.toByteArray()
            val bitmap = decode(bytes) ?: return null
            directory.mkdirs()
            runCatching {
                val temporary = File.createTempFile("cover-", ".tmp", directory)
                try {
                    temporary.writeBytes(bytes)
                    if (!temporary.renameTo(file)) temporary.delete()
                } finally { if (temporary.exists()) temporary.delete() }
                trimDisk(directory)
            }
            memory.put(address, bitmap)
            return bitmap
        } finally {
            connection.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 1400).coerceAtLeast(1))
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun trimDisk(directory: File) {
        val files = directory.listFiles()?.filter { it.isFile && it.extension == "img" }?.sortedBy(File::lastModified) ?: return
        var total = files.sumOf(File::length)
        for (file in files) {
            if (total <= MAX_DISK_BYTES) break
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
