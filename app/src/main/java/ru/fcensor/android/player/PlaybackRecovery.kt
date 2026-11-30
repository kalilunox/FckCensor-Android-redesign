package ru.fcensor.android.player

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.fcensor.android.data.ApiException
import ru.fcensor.android.data.PlaybackHealth
import ru.fcensor.android.data.PlaybackHealthPhase
import ru.fcensor.android.data.PlaybackHealthStore
import ru.fcensor.android.data.RecoveryBackoff
import ru.fcensor.android.data.RecoveryFailure
import ru.fcensor.android.data.RecoveryIdentity
import ru.fcensor.android.data.RecoveryTicket
import ru.fcensor.android.data.networkReachability
import ru.fcensor.android.data.recoveryFailure
import ru.fcensor.android.data.recoveryTicketIsCurrent
import java.io.IOException

/**
 * Service-owned recovery. Bind/release on the player's application looper.
 * Automatic attempts begin after a stream error; buffering without an error stays owned by ExoPlayer.
 * Retrying uses prepare() at the existing position; it never calls play() or changes playWhenReady.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackRecovery(context: Context, private val player: Player, private val scope: CoroutineScope) {
    private val application = context.applicationContext
    private val handler = Handler(player.applicationLooper)
    private val dispatcher = handler.asCoroutineDispatcher("playback-recovery")
    private val connectivity = application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val preferences = application.getSharedPreferences("library", Context.MODE_PRIVATE)
    private var bound = false
    private var generation = 0L
    private var networkUsable: Boolean? = null
    private var defaultNetwork: Network? = null
    private var networkCallbackRegistered = false
    private var retryJob: Job? = null
    private var stablePlaybackJob: Job? = null
    private val backoff = RecoveryBackoff()
    private var pending: RecoveryTicket? = null
    private var failure: RecoveryFailure? = null
    private var playlist = emptyList<Pair<String, String?>>()

    private val accountListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "account_id" || key == "account_epoch") onPlayerThread { invalidate() }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onPlayerThread {
            defaultNetwork = network
            networkChanged(null)
            // Capabilities arrive separately. Do not race the callback with a synchronous lookup.
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = onPlayerThread {
            if (network != defaultNetwork) return@onPlayerThread
            networkChanged(networkReachability(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)))
        }

        override fun onLost(network: Network) = onPlayerThread {
            if (network != defaultNetwork) return@onPlayerThread
            defaultNetwork = null
            networkChanged(false)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) = failed(error)

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            invalidate()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val currentPlaylist = playlistIdentity()
            if (currentPlaylist != playlist) {
                playlist = currentPlaylist
                invalidate()
                player.playerError?.let(::failed)
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                reason == Player.DISCONTINUITY_REASON_REMOVE) invalidate()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) {
                // Includes user pause, sleep, becoming noisy and permanent focus loss.
                invalidate()
                refreshStatus()
            } else {
                player.playerError?.let(::failed) ?: refreshStatus()
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                retryJob?.cancel(); retryJob = null
            } else if (player.playWhenReady) scheduleRetry()
            refreshStatus()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && player.playerError == null) {
                retryJob?.cancel(); retryJob = null
                pending = null
                failure = null
            }
            refreshStatus()
            observeStablePlayback()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = observeStablePlayback()
    }

    fun bind() {
        check(Looper.myLooper() == player.applicationLooper)
        if (bound) return
        bound = true
        playlist = playlistIdentity()
        PlaybackHealthStore.bind(this) { onPlayerThread { retryManually() } }
        preferences.registerOnSharedPreferenceChangeListener(accountListener)
        player.addListener(listener)
        connectivity?.let { manager ->
            runCatching {
                val current = manager.activeNetwork
                defaultNetwork = current
                val capabilities = current?.let(manager::getNetworkCapabilities)
                networkUsable = if (current == null) false else capabilities?.let {
                    networkReachability(it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                }
                manager.registerDefaultNetworkCallback(networkCallback)
                networkCallbackRegistered = true
            }.onFailure { networkUsable = null }
        }
        player.playerError?.let(::failed) ?: refreshStatus()
    }

    /** Call for an account epoch change, including replacing credentials for the same account. */
    fun invalidate() {
        check(Looper.myLooper() == player.applicationLooper)
        generation++
        retryJob?.cancel(); retryJob = null
        stablePlaybackJob?.cancel(); stablePlaybackJob = null
        pending = null
        failure = null
        backoff.reset()
        if (bound) PlaybackHealthStore.publish(this, PlaybackHealth())
    }

    fun release() {
        check(Looper.myLooper() == player.applicationLooper)
        if (!bound) return
        invalidate()
        bound = false
        player.removeListener(listener)
        preferences.unregisterOnSharedPreferenceChangeListener(accountListener)
        if (networkCallbackRegistered) runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
        PlaybackHealthStore.release(this)
    }

    private fun onPlayerThread(action: () -> Unit) {
        if (Looper.myLooper() == player.applicationLooper) {
            if (bound) action()
        } else handler.post { if (bound) action() }
    }

    private fun failed(error: PlaybackException) {
        if (!bound) return
        retryJob?.cancel(); retryJob = null
        stablePlaybackJob?.cancel(); stablePlaybackJob = null
        val identity = identity() ?: return
        pending = RecoveryTicket(identity, player.currentPosition.coerceAtLeast(0), generation)
        failure = classify(error)
        refreshStatus()
        scheduleRetry()
    }

    private fun classify(error: PlaybackException): RecoveryFailure {
        val causes = generateSequence<Throwable>(error) { it.cause }.take(16).toList()
        val httpStatus = causes.firstNotNullOfOrNull {
            when (it) {
                is HttpDataSource.InvalidResponseCodeException -> it.responseCode
                is ApiException -> it.status
                else -> null
            }
        }
        val needsAccount = causes.filterIsInstance<ApiException>().any {
            it.message.orEmpty().contains("Подключите аккаунт", ignoreCase = true) ||
                it.message.orEmpty().contains("отклонил токен", ignoreCase = true)
        }
        return recoveryFailure(httpStatus,
            networkCause = causes.any { it is IOException } || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            formatOrDecoderFailure = causes.any { it is ParserException } || error.errorCode in 3000..5999,
            needsAccount = needsAccount)
    }

    private fun networkChanged(usable: Boolean?) {
        val changed = networkUsable != usable
        networkUsable = usable
        if (usable == false) {
            retryJob?.cancel(); retryJob = null
        } else if (changed) scheduleRetry()
        refreshStatus()
    }

    private fun scheduleRetry() {
        val ticket = pending ?: return
        val issue = failure ?: return
        val delayMs = backoff.nextDelayMs(issue) ?: return
        if (!bound || retryJob?.isActive == true || networkUsable == false || !isCurrent(ticket, automatic = true)) return
        publish(PlaybackHealthPhase.RETRYING, "Пробуем снова через ${delayMs / 1_000} сек. · ${backoff.attempts + 1} из 3", canRetry = true)
        retryJob = scope.launch(dispatcher) {
            delay(delayMs)
            retryJob = null
            if (!bound || networkUsable == false || !isCurrent(ticket, automatic = true)) return@launch
            backoff.attempted()
            prepareAgain()
        }
    }

    private fun retryManually() {
        val identity = identity() ?: return
        if (player.playerError == null && failure == null) return
        retryJob?.cancel(); retryJob = null
        backoff.reset()
        pending = RecoveryTicket(identity, player.currentPosition.coerceAtLeast(0), generation)
        // Explicit retry may prepare a paused item, but cannot restart playback.
        // Connectivity hints cannot veto a user request, including playback from a local file.
        if (!isCurrent(pending!!, automatic = false)) return
        prepareAgain()
    }

    private fun prepareAgain() {
        if (!player.isCommandAvailable(Player.COMMAND_PREPARE)) return
        pending = null
        failure = null
        publish(PlaybackHealthPhase.BUFFERING, "Подключаем аудио…", canRetry = false)
        runCatching { player.prepare() }.onFailure {
            pending = null
            failure = RecoveryFailure.PERMANENT
            publish(PlaybackHealthPhase.ERROR, "Не удалось открыть аудио. Попробуй выбрать песню ещё раз.", canRetry = true)
        }
    }

    private fun isCurrent(ticket: RecoveryTicket, automatic: Boolean): Boolean = recoveryTicketIsCurrent(
        ticket, identity(), player.currentPosition.coerceAtLeast(0), generation, player.playWhenReady,
        player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE, automatic
    )

    private fun identity(): RecoveryIdentity? = player.currentMediaItem?.let {
        RecoveryIdentity(it.mediaId, player.currentMediaItemIndex, it.localConfiguration?.uri?.toString())
    }

    private fun playlistIdentity(): List<Pair<String, String?>> = (0 until player.mediaItemCount).map {
        val item = player.getMediaItemAt(it)
        item.mediaId to item.localConfiguration?.uri?.toString()
    }

    private fun observeStablePlayback() {
        stablePlaybackJob?.cancel(); stablePlaybackJob = null
        if (!player.isPlaying) return
        val item = identity()
        stablePlaybackJob = scope.launch(dispatcher) {
            delay(15_000)
            if (bound && player.isPlaying && item == identity()) backoff.reset()
        }
    }

    private fun refreshStatus() {
        if (!bound || player.currentMediaItem == null) return
        val issue = failure
        when {
            issue == RecoveryFailure.AUTHENTICATION -> publish(PlaybackHealthPhase.AUTH_REQUIRED,
                "Нет доступа к аудио. Проверь аккаунт или выбери другую версию.", canRetry = true)
            issue != null && networkUsable == false -> publish(PlaybackHealthPhase.WAITING_FOR_NETWORK,
                "Нет доступа к интернету. Продолжим, когда появится сеть.", canRetry = true)
            issue != null && retryJob?.isActive != true -> publish(PlaybackHealthPhase.ERROR,
                if (issue == RecoveryFailure.PERMANENT) "Не удалось открыть эту версию песни. Можно повторить или выбрать другую версию."
                else "Аудиосервер пока недоступен. Можно повторить подключение.", canRetry = true)
            retryJob?.isActive == true -> Unit
            player.playWhenReady && player.playbackState == Player.STATE_BUFFERING -> publish(
                if (networkUsable == false) PlaybackHealthPhase.WAITING_FOR_NETWORK else PlaybackHealthPhase.BUFFERING,
                if (networkUsable == false) "Нет доступа к интернету. Ждём сеть…" else "Загружаем аудио…", canRetry = false)
            else -> PlaybackHealthStore.publish(this, PlaybackHealth())
        }
    }

    private fun publish(phase: PlaybackHealthPhase, message: String, canRetry: Boolean) {
        val identity = identity() ?: return
        PlaybackHealthStore.publish(this, PlaybackHealth(phase, identity.mediaId, identity.index, identity.uri, message, canRetry))
    }
}
