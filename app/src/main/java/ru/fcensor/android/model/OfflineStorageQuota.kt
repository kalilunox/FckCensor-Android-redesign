package ru.fcensor.android.model

/** Reserves 384 kbit/s (48 bytes per millisecond) plus 1 MiB for container data. */
internal fun estimateOfflineDownloadBytes(durationMs: Long?): Long {
    val knownDuration = durationMs?.takeIf { it > 0 } ?: return 25L * 1024 * 1024
    return knownDuration * 48L + 1_048_576L
}
