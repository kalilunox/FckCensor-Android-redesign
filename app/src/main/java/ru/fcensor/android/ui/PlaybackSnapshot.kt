package ru.fcensor.android.ui

import androidx.compose.runtime.*
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.delay

internal data class PlaybackItemKey(val index: Int, val id: String, val uri: String?)

internal data class PlaybackSnapshot(
    val item: MediaItem?,
    val currentKey: PlaybackItemKey?,
    val previousKey: PlaybackItemKey?,
    val nextKey: PlaybackItemKey?,
    val positionMs: Long,
    val durationMs: Long,
    val playWhenReady: Boolean,
    val isPlaying: Boolean,
    val playbackState: Int,
    val shuffle: Boolean,
    val repeatMode: Int,
    val timelineRevision: Long
) {
    val showPause: Boolean get() = playWhenReady && playbackState != Player.STATE_ENDED
}

internal fun Player.itemKey(index: Int): PlaybackItemKey? {
    if (index == C.INDEX_UNSET || index !in 0 until mediaItemCount) return null
    val item = getMediaItemAt(index)
    return PlaybackItemKey(index, item.mediaId, item.localConfiguration?.uri?.toString())
}

private fun Player.snapshot(revision: Long) = PlaybackSnapshot(
    currentMediaItem, itemKey(currentMediaItemIndex), itemKey(previousMediaItemIndex), itemKey(nextMediaItemIndex),
    currentPosition.coerceAtLeast(0), duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 0,
    playWhenReady, isPlaying, playbackState, shuffleModeEnabled, repeatMode, revision
)

/** Controller properties are not Compose state. Observe events, including buffering play/pause. */
@Composable
internal fun rememberPlaybackSnapshot(player: Player): PlaybackSnapshot {
    var revision by remember(player) { mutableLongStateOf(0) }
    var snapshot by remember(player) { mutableStateOf(player.snapshot(0)) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY)) revision++
                snapshot = player.snapshot(revision)
            }
        }
        player.addListener(listener)
        snapshot = player.snapshot(revision)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player) {
        while (true) {
            delay(500)
            if (player.isPlaying) snapshot = player.snapshot(revision)
        }
    }
    return snapshot
}

internal fun togglePlayback(player: Player) {
    if (player.playbackState == Player.STATE_ENDED) {
        player.seekToDefaultPosition()
        player.play()
    } else if (player.playWhenReady) {
        player.pause()
    } else {
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }
}

internal fun seekToNeighbor(player: Player, from: PlaybackItemKey?, target: PlaybackItemKey?, direction: Int) {
    if (from == null || target == null || player.itemKey(player.currentMediaItemIndex) != from ||
        player.itemKey(target.index) != target) return
    val actualIndex = when (direction) {
        -1 -> player.previousMediaItemIndex
        1 -> player.nextMediaItemIndex
        else -> return
    }
    if (actualIndex != target.index) return
    player.seekTo(target.index, 0)
}
