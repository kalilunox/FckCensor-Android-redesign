package ru.fcensor.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.model.OfflineStorageReservation
import ru.fcensor.android.model.estimateOfflineDownloadBytes
import ru.fcensor.android.model.projectedOfflineBytes

class OfflineStorageQuotaTest {
    @Test
    fun threeMinuteTrackReservesAudioBytesUsingMilliseconds() {
        assertEquals(9_688_576L, estimateOfflineDownloadBytes(180_000L))
    }

    @Test
    fun unknownDurationReservesTwentyFiveMiB() {
        assertEquals(26_214_400L, estimateOfflineDownloadBytes(null))
        assertEquals(26_214_400L, estimateOfflineDownloadBytes(0L))
    }

    @Test
    fun reservesSpaceForQueuedDownloadsBeforeTheyReachTheCache() {
        val projected = projectedOfflineBytes(
            cacheBytes = 80,
            reservations = listOf(
                OfflineStorageReservation(downloadedBytes = 60, estimatedBytes = 60, complete = true),
                OfflineStorageReservation(downloadedBytes = 20, estimatedBytes = 100, complete = false)
            ),
            incomingBytes = 40
        )

        assertEquals(200L, projected)
    }

    @Test
    fun acceptsOnlySafeAudioSourcePageLinks() {
        assertEquals("https://example.com/song", CensorshipReportService.validateSourceUrl("https://example.com/song"))
        assertEquals(null, CensorshipReportService.validateSourceUrl(""))
        assertFalse(runCatching { CensorshipReportService.validateSourceUrl("file:///sdcard/song.mp3") }.isSuccess)
        assertFalse(runCatching { CensorshipReportService.validateSourceUrl("https://example.com/client.apk") }.isSuccess)
        assertFalse(runCatching { CensorshipReportService.validateSourceUrl("https://user:pass@example.com/song") }.isSuccess)
        assertTrue(runCatching { CensorshipReportService.validateSourceUrl("https://example.com/watch?v=track") }.isSuccess)
    }
}
