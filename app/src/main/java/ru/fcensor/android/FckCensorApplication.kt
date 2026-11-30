package ru.fcensor.android

import android.app.Application
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.scheduler.Requirements
import ru.fcensor.android.data.MusicApi
import ru.fcensor.android.data.ReplacementCatalog
import ru.fcensor.android.player.YandexDataSource
import ru.fcensor.android.security.TokenStore
import java.io.File
import java.util.concurrent.Executors

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class FckCensorApplication : Application() {
    val appState by lazy { ru.fcensor.android.data.AppState(this) }
    lateinit var tokenStore: TokenStore
        private set
    lateinit var musicApi: MusicApi
        private set
    lateinit var catalog: ReplacementCatalog
        private set
    lateinit var offlineCache: SimpleCache
        private set
    lateinit var playbackCache: SimpleCache
        private set
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    lateinit var downloadManager: DownloadManager
        private set

    override fun onCreate() {
        super.onCreate()
        tokenStore = TokenStore(this)
        musicApi = MusicApi(this, tokenStore)
        catalog = ReplacementCatalog(this)
        initializeOfflineDownloads()
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun initializeOfflineDownloads() {
        val database = StandaloneDatabaseProvider(this)
        offlineCache = SimpleCache(File(filesDir, "offline-media"), NoOpCacheEvictor(), database)
        playbackCache = SimpleCache(File(cacheDir, "next-track-cache"),
            LeastRecentlyUsedCacheEvictor(64L * 1024 * 1024), StandaloneDatabaseProvider(this))
        downloadManager = DownloadManager(this, database, offlineCache, YandexDataSource.Factory(this),
            Executors.newFixedThreadPool(2)).apply {
            maxParallelDownloads = 2
            val wifiOnly = getSharedPreferences("library", MODE_PRIVATE)
                .getBoolean("offline_wifi_only", true)
            requirements = Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)
        }
    }

    companion object {
        private var current: FckCensorApplication? = null
        val instance: FckCensorApplication get() = current ?: error("Application not initialized")
    }

    override fun attachBaseContext(base: android.content.Context?) {
        super.attachBaseContext(base)
        current = this
    }
}
