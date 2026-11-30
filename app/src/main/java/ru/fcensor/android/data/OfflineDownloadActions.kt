package ru.fcensor.android.data

import androidx.annotation.OptIn as Media3OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import ru.fcensor.android.FckCensorApplication
import ru.fcensor.android.model.OfflineDownloadEntry
import ru.fcensor.android.model.OfflineStorageReservation
import ru.fcensor.android.model.estimateOfflineDownloadBytes
import ru.fcensor.android.model.projectedOfflineBytes
import ru.fcensor.android.player.OfflineDownloadService

internal const val USER_DOWNLOAD_STOP_REASON = 1

internal data class OfflineDownloadRuntime(val state: Int, val stopReason: Int, val percent: Float, val bytesDownloaded: Long)
internal data class OfflineDownloadsSnapshot(
    val downloads: Map<String, OfflineDownloadRuntime> = emptyMap(),
    val globallyPaused: Boolean = false,
    val notMetRequirements: Int = 0,
    val usedBytes: Long = 0,
    val projectedBytes: Long = 0
)

internal enum class OfflineDownloadPhase {
    COMPLETED, FAILED, REMOVING, RESTARTING, PAUSED_TRACK, PAUSED_ALL,
    WAIT_NETWORK, WAIT_UNMETERED, WAIT_STORAGE, WAIT_CHARGING, WAIT_IDLE, WAIT_SLOT, DOWNLOADING
}

internal enum class OfflineCleanupScope { COMPLETED, UNFINISHED, ALL }

@Media3OptIn(markerClass = [UnstableApi::class])
internal fun offlineDownloadPhase(state: Int, stopReason: Int, globallyPaused: Boolean, notMetRequirements: Int): OfflineDownloadPhase = when {
    state == Download.STATE_COMPLETED -> OfflineDownloadPhase.COMPLETED
    state == Download.STATE_FAILED -> OfflineDownloadPhase.FAILED
    state == Download.STATE_REMOVING -> OfflineDownloadPhase.REMOVING
    state == Download.STATE_RESTARTING -> OfflineDownloadPhase.RESTARTING
    stopReason != Download.STOP_REASON_NONE || state == Download.STATE_STOPPED -> OfflineDownloadPhase.PAUSED_TRACK
    globallyPaused -> OfflineDownloadPhase.PAUSED_ALL
    notMetRequirements and Requirements.NETWORK != 0 -> OfflineDownloadPhase.WAIT_NETWORK
    notMetRequirements and Requirements.NETWORK_UNMETERED != 0 -> OfflineDownloadPhase.WAIT_UNMETERED
    notMetRequirements and Requirements.DEVICE_STORAGE_NOT_LOW != 0 -> OfflineDownloadPhase.WAIT_STORAGE
    notMetRequirements and Requirements.DEVICE_CHARGING != 0 -> OfflineDownloadPhase.WAIT_CHARGING
    notMetRequirements and Requirements.DEVICE_IDLE != 0 -> OfflineDownloadPhase.WAIT_IDLE
    state == Download.STATE_DOWNLOADING -> OfflineDownloadPhase.DOWNLOADING
    else -> OfflineDownloadPhase.WAIT_SLOT
}

@Media3OptIn(markerClass = [UnstableApi::class])
internal fun matchesOfflineCleanup(state: Int, scope: OfflineCleanupScope): Boolean =
    state != Download.STATE_REMOVING && when (scope) {
        OfflineCleanupScope.COMPLETED -> state == Download.STATE_COMPLETED
        OfflineCleanupScope.UNFINISHED -> state != Download.STATE_COMPLETED
        OfflineCleanupScope.ALL -> true
    }

/** Read from the DownloadManager's application thread, also used by the Compose screen. */
@Media3OptIn(markerClass = [UnstableApi::class])
internal fun AppState.offlineDownloadsSnapshot(): OfflineDownloadsSnapshot {
    val app = FckCensorApplication.instance
    val manager = app.downloadManager
    val current = manager.currentDownloads.associate { download ->
        download.request.id to OfflineDownloadRuntime(download.state, download.stopReason, download.percentDownloaded, download.bytesDownloaded)
    }
    val used = app.offlineCache.cacheSpace
    val reservations = offlineDownloads.map { entry ->
        val runtime = current[entry.id]
        OfflineStorageReservation(runtime?.bytesDownloaded ?: entry.bytesDownloaded,
            estimateOfflineDownloadBytes(entry.track.durationMs), (runtime?.state ?: entry.state) == Download.STATE_COMPLETED)
    }
    return OfflineDownloadsSnapshot(current, manager.downloadsPaused, manager.notMetRequirements, used,
        projectedOfflineBytes(used, reservations))
}

@Media3OptIn(markerClass = [UnstableApi::class])
internal fun AppState.pauseDownload(entry: OfflineDownloadEntry): Boolean = runOfflineAction("Не удалось приостановить загрузку.") {
    val app = FckCensorApplication.instance
    val download = app.downloadManager.downloadIndex.getDownload(entry.id) ?: return@runOfflineAction
    if (download.state == Download.STATE_COMPLETED || download.state == Download.STATE_REMOVING || download.state == Download.STATE_FAILED) return@runOfflineAction
    // Media3 persists non-zero stop reasons together with the partial file.
    DownloadService.sendSetStopReason(app, OfflineDownloadService::class.java, entry.id, USER_DOWNLOAD_STOP_REASON, false)
}

@Media3OptIn(markerClass = [UnstableApi::class])
internal fun AppState.resumeDownload(entry: OfflineDownloadEntry): Boolean = runOfflineAction("Не удалось продолжить загрузку.") {
    val app = FckCensorApplication.instance
    val download = app.downloadManager.downloadIndex.getDownload(entry.id) ?: return@runOfflineAction
    if (download.state == Download.STATE_COMPLETED || download.state == Download.STATE_REMOVING) return@runOfflineAction
    DownloadService.sendSetStopReason(app, OfflineDownloadService::class.java, entry.id, Download.STOP_REASON_NONE, false)
}

/** The caller confirms this exact selection; state is checked again before sending removals. */
@Media3OptIn(markerClass = [UnstableApi::class])
internal fun AppState.removeOfflineDownloads(entries: List<OfflineDownloadEntry>, scope: OfflineCleanupScope): Int {
    val app = FckCensorApplication.instance
    var removed = 0
    runOfflineAction("Не удалось удалить все выбранные загрузки. Попробуй ещё раз.") {
        for (entry in entries.distinctBy(OfflineDownloadEntry::id)) {
            val current = app.downloadManager.downloadIndex.getDownload(entry.id) ?: continue
            if (!matchesOfflineCleanup(current.state, scope)) continue
            DownloadService.sendRemoveDownload(app, OfflineDownloadService::class.java, entry.id, false)
            removed++
        }
    }
    return removed
}

private inline fun AppState.runOfflineAction(failureMessage: String, action: () -> Unit): Boolean = try {
    action()
    true
} catch (_: Exception) {
    message = failureMessage
    false
}
