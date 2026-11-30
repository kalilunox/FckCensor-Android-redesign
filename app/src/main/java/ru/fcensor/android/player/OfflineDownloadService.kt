package ru.fcensor.android.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import ru.fcensor.android.FckCensorApplication

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class OfflineDownloadService : DownloadService(NOTIFICATION_ID, 1_000L) {
    override fun onCreate() {
        ensureChannel(this)
        super.onCreate()
    }

    override fun getDownloadManager(): DownloadManager = FckCensorApplication.instance.downloadManager

    override fun getScheduler(): Scheduler = PlatformScheduler(this, JOB_ID)

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val active = downloads.filter { it.state == Download.STATE_DOWNLOADING }
        val percent = active.map { it.percentDownloaded.takeIf { value -> value >= 0 } ?: 0f }.average().toInt().coerceIn(0, 100)
        val text = when {
            notMetRequirements != 0 -> "Ожидает подходящей сети"
            active.isEmpty() -> "Загрузка аудио"
            active.size == 1 -> "Загрузка · $percent%"
            else -> "Загружается треков: ${active.size}"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("F_ckCensor · офлайн")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(active.isNotEmpty())
            .setProgress(100, percent, active.isEmpty() && notMetRequirements == 0)
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        FckCensorApplication.instance.downloadManager.pauseDownloads()
        stopSelf(startId)
    }

    companion object {
        const val CHANNEL_ID = "offline_downloads"
        private const val CHANNEL_NAME = "Офлайн-загрузки"
        private const val NOTIFICATION_ID = 7301
        private const val JOB_ID = 7302

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                    manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW))
                }
            }
        }
    }
}
