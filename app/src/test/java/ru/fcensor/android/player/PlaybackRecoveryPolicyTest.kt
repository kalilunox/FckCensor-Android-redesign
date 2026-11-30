package ru.fcensor.android.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.fcensor.android.data.RecoveryBackoff
import ru.fcensor.android.data.RecoveryFailure
import ru.fcensor.android.data.RecoveryIdentity
import ru.fcensor.android.data.RecoveryTicket
import ru.fcensor.android.data.PlaybackHealth
import ru.fcensor.android.data.PlaybackHealthPhase
import ru.fcensor.android.data.PlaybackHealthStore
import ru.fcensor.android.data.recoveryFailure
import ru.fcensor.android.data.recoveryTicketIsCurrent
import ru.fcensor.android.data.networkReachability

class PlaybackRecoveryPolicyTest {
    @Test fun validatedInternetIsReachable() {
        assertEquals(true, networkReachability(internet = true, validated = true))
    }

    @Test fun blockedValidationDoesNotClaimThatInternetIsUnavailable() {
        assertNull(networkReachability(internet = true, validated = false))
    }

    @Test fun networkWithoutInternetCapabilityIsUnreachableRegardlessOfValidation() {
        assertEquals(false, networkReachability(internet = false, validated = false))
        assertEquals(false, networkReachability(internet = false, validated = true))
    }

    @Test fun authAndPermanentHttpFailuresNeverStartAnAutomaticRetryLoop() {
        for (status in listOf(401, 403)) {
            val issue = recoveryFailure(status, networkCause = true)
            assertEquals(RecoveryFailure.AUTHENTICATION, issue)
            assertNull(RecoveryBackoff().nextDelayMs(issue))
        }
        for (status in listOf(400, 404, 410)) {
            val issue = recoveryFailure(status, networkCause = true)
            assertEquals(RecoveryFailure.PERMANENT, issue)
            assertNull(RecoveryBackoff().nextDelayMs(issue))
        }
        assertEquals(RecoveryFailure.PERMANENT, recoveryFailure(null, true, formatOrDecoderFailure = true))
    }

    @Test fun transientNetworkAndServerFailuresHaveABoundedIncreasingBudget() {
        for (issue in listOf(recoveryFailure(null, true), recoveryFailure(408, true), recoveryFailure(503, true))) {
            val backoff = RecoveryBackoff()
            val attempts = (1..3).map { backoff.nextDelayMs(issue).also { backoff.attempted() } }
            assertEquals(listOf(1_000L, 3_000L, 8_000L), attempts)
            assertNull(backoff.nextDelayMs(issue))
        }
        assertEquals(10_000L, RecoveryBackoff().nextDelayMs(recoveryFailure(429, true)))
    }

    @Test fun pausedSeekedReplacedOrOldAccountTicketsCannotResumeAutomatically() {
        val identity = RecoveryIdentity("42", 2, "fcktrack://track/42?version=original")
        val ticket = RecoveryTicket(identity, 31_000, 7)
        fun allowed(id: RecoveryIdentity? = identity, position: Long = 31_000, generation: Long = 7,
                    play: Boolean = true, suppressed: Boolean = false, automatic: Boolean = true) =
            recoveryTicketIsCurrent(ticket, id, position, generation, play, suppressed, automatic)

        assertTrue(allowed())
        assertFalse(allowed(play = false))
        assertFalse(allowed(suppressed = true))
        assertFalse(allowed(position = 45_000))
        assertFalse(allowed(generation = 8))
        assertFalse(allowed(id = identity.copy(index = 3)))
        assertFalse(allowed(id = identity.copy(uri = "fcktrack://track/42?version=replacement")))
        // An explicit retry may prepare a paused item; the caller never sets playWhenReady.
        assertTrue(allowed(play = false, automatic = false))
    }

    @Test fun serviceReplacementRejectsOldStatusesAndOldReleaseCannotHideNewError() {
        val oldOwner = Any()
        val activeOwner = Any()
        PlaybackHealthStore.bind(oldOwner) { }
        PlaybackHealthStore.bind(activeOwner) { }
        val error = PlaybackHealth(PlaybackHealthPhase.ERROR, "42", 0, "fcktrack://track/42", "Ошибка", true)
        PlaybackHealthStore.publish(activeOwner, error)
        PlaybackHealthStore.publish(oldOwner, PlaybackHealth())
        PlaybackHealthStore.release(oldOwner)
        assertEquals(error, PlaybackHealthStore.state.value)
        PlaybackHealthStore.release(activeOwner)
    }

    @Test fun retryFromStaleQueueEntryCannotControlCurrentService() {
        val owner = Any()
        var retries = 0
        PlaybackHealthStore.bind(owner) { retries++ }
        PlaybackHealthStore.publish(owner, PlaybackHealth(PlaybackHealthPhase.ERROR, "42", 2,
            "fcktrack://track/42?version=original", "Ошибка", true))
        PlaybackHealthStore.retry("42", 1, "fcktrack://track/42?version=original")
        PlaybackHealthStore.retry("42", 2, "fcktrack://track/42?version=replacement")
        assertEquals(0, retries)
        PlaybackHealthStore.retry("42", 2, "fcktrack://track/42?version=original")
        assertEquals(1, retries)
        PlaybackHealthStore.release(owner)
    }
}
