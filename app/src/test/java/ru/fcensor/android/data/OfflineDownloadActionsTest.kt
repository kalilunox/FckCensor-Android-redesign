package ru.fcensor.android.data

import androidx.annotation.OptIn as Media3OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Media3OptIn(markerClass = [UnstableApi::class])
class OfflineDownloadActionsTest {
    @Test
    fun completedAndFailedAreNotMisreportedAsWaitingForNetwork() {
        assertEquals(OfflineDownloadPhase.COMPLETED,
            phase(Download.STATE_COMPLETED, paused = true, missing = Requirements.NETWORK))
        assertEquals(OfflineDownloadPhase.FAILED,
            phase(Download.STATE_FAILED, paused = true, missing = Requirements.NETWORK))
    }

    @Test
    fun individualPauseRemainsVisibleWhileGlobalPauseIsActive() {
        assertEquals(OfflineDownloadPhase.PAUSED_TRACK,
            phase(Download.STATE_STOPPED, stopReason = USER_DOWNLOAD_STOP_REASON, paused = true, missing = Requirements.NETWORK))
        // The persisted stop reason can arrive before the state changes to STOPPED.
        assertEquals(OfflineDownloadPhase.PAUSED_TRACK,
            phase(Download.STATE_DOWNLOADING, stopReason = USER_DOWNLOAD_STOP_REASON))
    }

    @Test
    fun clearingIndividualStopReasonRespectsGlobalPauseAndNetwork() {
        assertEquals(OfflineDownloadPhase.PAUSED_ALL,
            phase(Download.STATE_QUEUED, paused = true, missing = Requirements.NETWORK))
        assertEquals(OfflineDownloadPhase.WAIT_NETWORK,
            phase(Download.STATE_QUEUED, missing = Requirements.NETWORK))
        assertEquals(OfflineDownloadPhase.WAIT_SLOT, phase(Download.STATE_QUEUED))
    }

    @Test
    fun distinguishesDisconnectedAndMeteredNetwork() {
        assertEquals(OfflineDownloadPhase.WAIT_NETWORK,
            phase(Download.STATE_QUEUED, missing = Requirements.NETWORK or Requirements.NETWORK_UNMETERED))
        assertEquals(OfflineDownloadPhase.WAIT_UNMETERED,
            phase(Download.STATE_QUEUED, missing = Requirements.NETWORK_UNMETERED))
        assertEquals(OfflineDownloadPhase.DOWNLOADING, phase(Download.STATE_DOWNLOADING))
    }

    @Test
    fun reportsDeviceRequirementsAndRemovalInsteadOfQueueSlot() {
        assertEquals(OfflineDownloadPhase.WAIT_STORAGE,
            phase(Download.STATE_QUEUED, missing = Requirements.DEVICE_STORAGE_NOT_LOW))
        assertEquals(OfflineDownloadPhase.WAIT_CHARGING,
            phase(Download.STATE_QUEUED, missing = Requirements.DEVICE_CHARGING))
        assertEquals(OfflineDownloadPhase.WAIT_IDLE,
            phase(Download.STATE_QUEUED, missing = Requirements.DEVICE_IDLE))
        assertEquals(OfflineDownloadPhase.REMOVING,
            phase(Download.STATE_REMOVING, paused = true, missing = Requirements.NETWORK))
        assertEquals(OfflineDownloadPhase.RESTARTING, phase(Download.STATE_RESTARTING))
    }

    @Test
    fun completedCleanupNeverRemovesQueuedOrFailedTracks() {
        assertTrue(matchesOfflineCleanup(Download.STATE_COMPLETED, OfflineCleanupScope.COMPLETED))
        assertFalse(matchesOfflineCleanup(Download.STATE_QUEUED, OfflineCleanupScope.COMPLETED))
        assertFalse(matchesOfflineCleanup(Download.STATE_FAILED, OfflineCleanupScope.COMPLETED))
    }

    @Test
    fun cancellationDoesNotDeleteTrackThatCompletedWhileDialogWasOpen() {
        assertTrue(matchesOfflineCleanup(Download.STATE_DOWNLOADING, OfflineCleanupScope.UNFINISHED))
        assertTrue(matchesOfflineCleanup(Download.STATE_STOPPED, OfflineCleanupScope.UNFINISHED))
        assertTrue(matchesOfflineCleanup(Download.STATE_FAILED, OfflineCleanupScope.UNFINISHED))
        assertFalse(matchesOfflineCleanup(Download.STATE_COMPLETED, OfflineCleanupScope.UNFINISHED))
    }

    @Test
    fun bulkCleanupDoesNotResubmitAlreadyRemovingEntries() {
        for (scope in OfflineCleanupScope.entries) {
            assertFalse(matchesOfflineCleanup(Download.STATE_REMOVING, scope))
        }
        assertTrue(matchesOfflineCleanup(Download.STATE_COMPLETED, OfflineCleanupScope.ALL))
        assertTrue(matchesOfflineCleanup(Download.STATE_QUEUED, OfflineCleanupScope.ALL))
    }

    private fun phase(state: Int, stopReason: Int = Download.STOP_REASON_NONE,
                      paused: Boolean = false, missing: Int = 0): OfflineDownloadPhase =
        offlineDownloadPhase(state, stopReason, paused, missing)
}
