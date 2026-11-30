package ru.fcensor.android.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import ru.fcensor.android.data.StreamResolver
import java.io.IOException

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class YandexDataSource(
    private val httpFactory: DefaultHttpDataSource.Factory,
    private val defaultFactory: DefaultDataSource.Factory,
    private val resolver: StreamResolver = StreamResolver()
) : DataSource {
    private var active: DataSource? = null
    private var currentUri: Uri? = null
    private val listeners = mutableListOf<TransferListener>()

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        if (dataSpec.uri.scheme != SCHEME) {
            active = defaultFactory.createDataSource().also { source -> listeners.forEach(source::addTransferListener) }
            return active!!.open(dataSpec)
        }
        val id = dataSpec.uri.lastPathSegment ?: dataSpec.uri.host ?: throw IOException("Не удалось прочитать ID трека.")
        val version = dataSpec.uri.getQueryParameter("version")
        val addresses = try { runBlocking(Dispatchers.IO) {
            ru.fcensor.android.FckCensorApplication.instance.catalog.awaitLoaded()
            resolver.candidates(id, version)
        } }
        catch (error: Exception) { throw IOException(error.message ?: "Не удалось получить поток аудио.", error) }

        var last: IOException? = null
        for (address in addresses) {
            val source = httpFactory.createDataSource()
            listeners.forEach(source::addTransferListener)
            try {
                val length = source.open(dataSpec.buildUpon().setUri(address).build())
                active = source
                currentUri = source.uri ?: address
                return length
            } catch (error: IOException) {
                runCatching { source.close() }
                last = error
            }
        }
        throw IOException("Не удалось подключиться к аудиосерверу. Проверьте интернет и повторите.", last)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = active?.uri ?: currentUri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()

    override fun close() {
        active?.close()
        active = null
        currentUri = null
    }

    class Factory(context: Context) : DataSource.Factory {
        private val appContext = context.applicationContext
        private val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("F_ckCensor-Android/0.1.0")
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(30_000)
        private val defaultFactory = DefaultDataSource.Factory(appContext, httpFactory)
        override fun createDataSource(): DataSource = YandexDataSource(httpFactory, defaultFactory)
    }

    companion object { const val SCHEME = "fcktrack" }
}
