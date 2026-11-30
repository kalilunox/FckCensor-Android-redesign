package ru.fcensor.android.player

import kotlin.math.cos
import kotlin.math.sin

internal data class CrossfadeGains(val outgoing: Float, val incoming: Float)

internal fun crossfadeGains(fraction: Float): CrossfadeGains {
    val angle = fraction.coerceIn(0f, 1f) * Math.PI / 2
    return CrossfadeGains(cos(angle).toFloat(), sin(angle).toFloat())
}

internal fun crossfadeDurationMs(configuredSeconds: Int, durationMs: Long, incomingDurationMs: Long = Long.MAX_VALUE): Long =
    if (configuredSeconds <= 0 || durationMs <= 0 || incomingDurationMs <= 0) 0L
    else minOf(configuredSeconds.coerceAtMost(12) * 1_000L, durationMs / 2, incomingDurationMs / 2)

internal fun canStartCrossfade(
    playing: Boolean, repeatOne: Boolean, sleepAtEnd: Boolean, deadlineMs: Long, nowMs: Long,
    durationMs: Long, positionMs: Long, fadeMs: Long, nextReady: Boolean, differentOccurrence: Boolean
): Boolean = playing && !repeatOne && !sleepAtEnd && nextReady && differentOccurrence && fadeMs > 0 &&
    durationMs > 0 && positionMs > 0 && (durationMs - positionMs) in 1..fadeMs &&
    (deadlineMs <= 0 || deadlineMs - nowMs > fadeMs)
