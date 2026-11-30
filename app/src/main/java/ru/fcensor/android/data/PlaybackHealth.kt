package ru.fcensor.android.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PlaybackHealthPhase { HIDDEN, BUFFERING, WAITING_FOR_NETWORK, RETRYING, ERROR, AUTH_REQUIRED }

data class PlaybackHealth(
    val phase: PlaybackHealthPhase = PlaybackHealthPhase.HIDDEN,
    val mediaId: String? = null,
    val index: Int = -1,
    val uri: String? = null,
    val message: String = "",
    val canRetry: Boolean = false
)

/** The active playback service owns this state; an old service cannot clear a newer one. */
object PlaybackHealthStore {
    private val mutableState = MutableStateFlow(PlaybackHealth())
    val state: StateFlow<PlaybackHealth> = mutableState.asStateFlow()
    private var owner: Any? = null
    private var retry: (() -> Unit)? = null

    @Synchronized fun bind(owner: Any, retry: () -> Unit) {
        this.owner = owner
        this.retry = retry
        mutableState.value = PlaybackHealth()
    }

    @Synchronized fun publish(owner: Any, health: PlaybackHealth) {
        if (this.owner === owner) mutableState.value = health
    }

    @Synchronized fun release(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        retry = null
        mutableState.value = PlaybackHealth()
    }

    fun retry(mediaId: String, index: Int, uri: String?) {
        val callback = synchronized(this) {
            val health = mutableState.value
            retry.takeIf { health.canRetry && health.mediaId == mediaId && health.index == index && health.uri == uri }
        }
        callback?.invoke()
    }
}

internal enum class RecoveryFailure { NETWORK, TEMPORARY, RATE_LIMITED, AUTHENTICATION, PERMANENT }

/** Missing Android validation is inconclusive: HTTPS may work through a VPN or a filtered network. */
internal fun networkReachability(internet: Boolean, validated: Boolean): Boolean? = when {
    !internet -> false
    validated -> true
    else -> null
}

/** Only failures that can plausibly change without user action get automatic retries. */
internal fun recoveryFailure(
    httpStatus: Int?,
    networkCause: Boolean,
    formatOrDecoderFailure: Boolean = false,
    needsAccount: Boolean = false
): RecoveryFailure = when {
    needsAccount || httpStatus == 401 || httpStatus == 403 -> RecoveryFailure.AUTHENTICATION
    formatOrDecoderFailure -> RecoveryFailure.PERMANENT
    httpStatus == 429 -> RecoveryFailure.RATE_LIMITED
    httpStatus == 408 || httpStatus != null && httpStatus in 500..599 -> RecoveryFailure.TEMPORARY
    httpStatus != null -> RecoveryFailure.PERMANENT
    networkCause -> RecoveryFailure.NETWORK
    else -> RecoveryFailure.PERMANENT
}

internal class RecoveryBackoff {
    var attempts: Int = 0
        private set

    fun nextDelayMs(failure: RecoveryFailure): Long? {
        if (failure == RecoveryFailure.AUTHENTICATION || failure == RecoveryFailure.PERMANENT || attempts >= 3) return null
        val delays = if (failure == RecoveryFailure.RATE_LIMITED) listOf(10_000L, 30_000L, 60_000L)
            else listOf(1_000L, 3_000L, 8_000L)
        return delays[attempts]
    }

    fun attempted() { attempts++ }
    fun reset() { attempts = 0 }
}

internal data class RecoveryIdentity(val mediaId: String, val index: Int, val uri: String?)
internal data class RecoveryTicket(val identity: RecoveryIdentity, val positionMs: Long, val generation: Long)

internal fun recoveryTicketIsCurrent(
    ticket: RecoveryTicket,
    identity: RecoveryIdentity?,
    positionMs: Long,
    generation: Long,
    playWhenReady: Boolean,
    suppressed: Boolean,
    automatic: Boolean
): Boolean = ticket.generation == generation && ticket.identity == identity &&
    kotlin.math.abs(ticket.positionMs - positionMs) <= 1_000 && !suppressed && (!automatic || playWhenReady)
