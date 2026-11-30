package ru.fcensor.android.player

import androidx.media3.common.C
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var player: CrossfadePlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recovery: PlaybackRecovery? = null

    override fun onCreate() {
        super.onCreate()
        val app = ru.fcensor.android.FckCensorApplication.instance
        val upstream = YandexDataSource.Factory(this)
        val warmedUpstream = CacheDataSource.Factory()
            .setCache(app.playbackCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val cached = CacheDataSource.Factory()
            .setCache(app.offlineCache)
            .setUpstreamDataSourceFactory(warmedUpstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val sourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(cached)
        val newPlayer = ExoPlayer.Builder(this).setMediaSourceFactory(sourceFactory)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(5_000, 10_000, 1_000, 2_000).build()).build()
        newPlayer.setAudioAttributes(AudioAttributes.DEFAULT, true)
        newPlayer.setHandleAudioBecomingNoisy(true)
        newPlayer.repeatMode = Player.REPEAT_MODE_OFF
        val warmPlayer = ExoPlayer.Builder(this).setMediaSourceFactory(sourceFactory)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(5_000, 10_000, 1_000, 2_000).build())
            .build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, false)
            setHandleAudioBecomingNoisy(true)
            repeatMode = Player.REPEAT_MODE_OFF
        }
        QueueStore.restore(this)?.let { saved ->
            newPlayer.setMediaItems(saved.tracks.map(TrackMediaItem::create), saved.index, saved.positionMs)
            newPlayer.playWhenReady = false
        }
        val sessionPlayer = CrossfadePlayer(newPlayer, warmPlayer, serviceScope) {
            CrossfadeSettings(app.appState.crossfadeSeconds, app.appState.sleepAtEnd, app.appState.sleepDeadline)
        }
        player = sessionPlayer
        mediaSession = MediaSession.Builder(this, sessionPlayer).build()
        app.appState.attachPlaybackPlayer(sessionPlayer)
        recovery = PlaybackRecovery(this, sessionPlayer, serviceScope).also { it.bind() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        player?.let { ru.fcensor.android.FckCensorApplication.instance.appState.detachPlaybackPlayer(it) }
        recovery?.release()
        recovery = null
        mediaSession?.release()
        player?.release()
        serviceScope.cancel()
        mediaSession = null
        player = null
        super.onDestroy()
    }
}
