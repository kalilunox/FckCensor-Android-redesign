package ru.fcensor.android.ui

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.lang.reflect.Proxy

class PlaybackControlsTest {
    @Test
    fun pauseWorksDuringBufferingEvenWhenAudioIsNotPlayingYet() {
        val fake = PlayerDouble(state = Player.STATE_BUFFERING, requestedToPlay = true)

        togglePlayback(fake.player)

        assertEquals(listOf("pause"), fake.calls)
        assertFalse(fake.requestedToPlay)
    }

    @Test
    fun firstPressRestartsEndedQueueWithoutAnExtraPausePress() {
        val fake = PlayerDouble(state = Player.STATE_ENDED, requestedToPlay = true)

        togglePlayback(fake.player)

        assertEquals(listOf("restart", "play"), fake.calls)
        assertFalse(snapshot(Player.STATE_ENDED, requestedToPlay = true).showPause)
    }

    @Test
    fun explicitPlayPreparesARestoredIdleQueue() {
        val fake = PlayerDouble(state = Player.STATE_IDLE, requestedToPlay = false)

        togglePlayback(fake.player)

        assertEquals(listOf("prepare", "play"), fake.calls)
    }

    @Test
    fun staleShuffleNeighbourIsRejectedEvenThoughItsTrackStillExists() {
        val fake = PlayerDouble(state = Player.STATE_READY, requestedToPlay = false,
            items = tracks("current", "old-next", "new-next"), currentIndex = 0, nextIndex = 2)

        seekToNeighbor(fake.player, PlaybackItemKey(0, "current", null), PlaybackItemKey(1, "old-next", null), direction = 1)

        assertEquals(emptyList<String>(), fake.calls)
    }

    @Test
    fun pausedSwipeSelectsTheNeighbourWithoutStartingPlayback() {
        val fake = PlayerDouble(state = Player.STATE_READY, requestedToPlay = false,
            items = tracks("current", "next"), currentIndex = 0, nextIndex = 1)

        seekToNeighbor(fake.player, PlaybackItemKey(0, "current", null), PlaybackItemKey(1, "next", null), direction = 1)

        assertEquals(listOf("seek:1:0"), fake.calls)
        assertFalse(fake.requestedToPlay)
    }

    @Test
    fun repeatedTrackIdsDoNotMakeAnOldQueueOccurrenceCurrent() {
        val fake = PlayerDouble(state = Player.STATE_READY, requestedToPlay = true,
            items = tracks("same", "same", "next"), currentIndex = 1, nextIndex = 2)

        seekToNeighbor(fake.player, PlaybackItemKey(0, "same", null), PlaybackItemKey(2, "next", null), direction = 1)

        assertEquals(emptyList<String>(), fake.calls)
    }

    private fun tracks(vararg ids: String): List<MediaItem> = ids.map { MediaItem.Builder().setMediaId(it).build() }

    private fun snapshot(state: Int, requestedToPlay: Boolean) = PlaybackSnapshot(
        item = null, currentKey = null, previousKey = null, nextKey = null, positionMs = 0, durationMs = 0,
        playWhenReady = requestedToPlay, isPlaying = false, playbackState = state, shuffle = false,
        repeatMode = Player.REPEAT_MODE_OFF, timelineRevision = 0
    )

    private class PlayerDouble(
        val state: Int,
        var requestedToPlay: Boolean,
        val items: List<MediaItem> = emptyList(),
        val currentIndex: Int = 0,
        val nextIndex: Int = -1,
        val previousIndex: Int = -1
    ) {
        val calls = mutableListOf<String>()
        val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getPlaybackState" -> state
                "getPlayWhenReady" -> requestedToPlay
                "getCurrentMediaItemIndex" -> currentIndex
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args!![0] as Int]
                "getNextMediaItemIndex" -> nextIndex
                "getPreviousMediaItemIndex" -> previousIndex
                "pause" -> { calls += "pause"; requestedToPlay = false; null }
                "play" -> { calls += "play"; requestedToPlay = true; null }
                "prepare" -> { calls += "prepare"; null }
                "seekToDefaultPosition" -> { calls += "restart"; null }
                "seekTo" -> { calls += "seek:${args!![0]}:${args[1]}"; null }
                "toString" -> "PlayerDouble"
                else -> error("Unexpected Player call: ${method.name}")
            }
        } as Player
    }
}
