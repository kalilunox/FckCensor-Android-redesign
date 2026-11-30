package ru.fcensor.android.player

import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class CrossfadeSettings(val seconds: Int, val sleepAtEnd: Boolean, val sleepDeadline: Long)

/** A stable session player. The prepared neighbor becomes active while the old tail fades out. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class CrossfadePlayer(
    first: ExoPlayer,
    second: ExoPlayer,
    scope: CoroutineScope,
    private val settings: () -> CrossfadeSettings
) : ForwardingSimpleBasePlayer(first) {
    private var active = first
    private var standby = second
    private var outgoing: ExoPlayer? = null
    private var preloadKey: PreloadKey? = null
    private var blendStart = 0L
    private var blendDuration = 0L
    private var baseVolume = first.volume
    private var fadeFraction = 1f
    private var automaticTarget: Pair<Int, String>? = null
    private var released = false
    private val ticker: Job

    private data class PreloadKey(val entries: List<Pair<String, String?>>, val next: Int,
                                  val shuffle: List<Int>, val shuffled: Boolean, val repeat: Int)

    private val activeListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (released) return
            if (outgoing != null && (!active.playWhenReady || active.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
                        active.playbackState != Player.STATE_READY)) finishBlend()
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) || events.contains(Player.EVENT_REPEAT_MODE_CHANGED) ||
                events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) prepareNeighbor()
        }
    }

    init {
        first.addListener(activeListener)
        ticker = scope.launch {
            while (!released) {
                delay(if (active.isPlaying || outgoing != null) 50 else 500)
                if (outgoing != null) {
                    val currentSettings = settings()
                    if (!active.isPlaying || currentSettings.seconds == 0 || currentSettings.sleepAtEnd ||
                        (currentSettings.sleepDeadline > 0 && System.currentTimeMillis() >= currentSettings.sleepDeadline)) finishBlend()
                    else {
                        fadeFraction = ((SystemClock.elapsedRealtime() - blendStart).toFloat() / blendDuration).coerceIn(0f, 1f)
                        applyVolumes()
                        if (fadeFraction >= 1f) finishBlend()
                    }
                } else maybeStartBlend()
            }
        }
    }

    fun consumeAutomaticTransition(index: Int, id: String?): Boolean {
        if (automaticTarget != (index to id)) return false
        automaticTarget = null
        return true
    }

    fun prioritizeEntry(index: Int, atEnd: Boolean) {
        if (!active.shuffleModeEnabled) return
        val order = prioritizeShuffleEntry(shuffleIndices(active), active.currentMediaItemIndex, index, atEnd)
        active.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.nanoTime()))
        preloadKey = null
        prepareNeighbor()
    }

    private fun maybeStartBlend() {
        val config = settings()
        val fadeMs = crossfadeDurationMs(config.seconds, active.duration, standby.duration)
        val next = active.nextMediaItemIndex
        if (!canStartCrossfade(active.isPlaying, active.repeatMode == Player.REPEAT_MODE_ONE,
                config.sleepAtEnd, config.sleepDeadline, System.currentTimeMillis(), active.duration, active.currentPosition,
                fadeMs, standby.playbackState == Player.STATE_READY && preloadKey?.next == next,
                next != C.INDEX_UNSET && next != active.currentMediaItemIndex)) return
        val old = active
        val incoming = standby
        if (incoming.currentMediaItemIndex != next || incoming.currentMediaItem?.mediaId != old.getMediaItemAt(next).mediaId) return
        incoming.volume = 0f
        old.setAudioAttributes(AudioAttributes.DEFAULT, false)
        incoming.setAudioAttributes(AudioAttributes.DEFAULT, true)
        incoming.play()
        if (!incoming.playWhenReady || incoming.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            incoming.pause()
            incoming.setAudioAttributes(AudioAttributes.DEFAULT, false)
            old.setAudioAttributes(AudioAttributes.DEFAULT, true)
            return
        }
        old.removeListener(activeListener)
        active = incoming
        standby = old
        outgoing = old
        blendStart = SystemClock.elapsedRealtime()
        blendDuration = minOf(fadeMs, (old.duration - old.currentPosition).coerceAtLeast(1L))
        fadeFraction = 0f
        preloadKey = null
        automaticTarget = next to incoming.currentMediaItem!!.mediaId
        incoming.addListener(activeListener)
        setPlayer(incoming)
        applyVolumes()
    }

    private fun applyVolumes() {
        val gains = crossfadeGains(fadeFraction)
        outgoing?.volume = baseVolume * gains.outgoing
        active.volume = baseVolume * if (outgoing == null) 1f else gains.incoming
    }

    private fun finishBlend() {
        val tail = outgoing ?: return
        outgoing = null
        tail.pause()
        tail.stop()
        tail.clearMediaItems()
        tail.setAudioAttributes(AudioAttributes.DEFAULT, false)
        tail.volume = 0f
        fadeFraction = 1f
        active.volume = baseVolume
        preloadKey = null
        prepareNeighbor()
    }

    private fun prepareNeighbor() {
        if (released || outgoing != null) return
        val next = active.nextMediaItemIndex
        if (next == C.INDEX_UNSET || next !in 0 until active.mediaItemCount) {
            standby.stop(); standby.clearMediaItems(); preloadKey = null
            return
        }
        if (!active.playWhenReady && preloadKey == null) return
        val items = (0 until active.mediaItemCount).map(active::getMediaItemAt)
        val order = shuffleIndices(active)
        val key = PreloadKey(items.map { it.mediaId to it.localConfiguration?.uri?.toString() }, next, order,
            active.shuffleModeEnabled, active.repeatMode)
        if (preloadKey == key && standby.playbackState != Player.STATE_IDLE) {
            items.forEachIndexed { index, item ->
                if (index < standby.mediaItemCount && standby.getMediaItemAt(index).mediaMetadata != item.mediaMetadata)
                    standby.replaceMediaItem(index, item)
            }
            return
        }
        standby.pause()
        standby.stop()
        standby.volume = 0f
        standby.setAudioAttributes(AudioAttributes.DEFAULT, false)
        standby.setMediaItems(items, next, 0)
        standby.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.nanoTime()))
        standby.shuffleModeEnabled = active.shuffleModeEnabled
        standby.repeatMode = active.repeatMode
        standby.playbackParameters = active.playbackParameters
        standby.prepare()
        preloadKey = key
    }

    private fun shuffleIndices(player: Player): List<Int> {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return emptyList()
        val order = mutableListOf<Int>()
        var index = timeline.getFirstWindowIndex(true)
        while (index != C.INDEX_UNSET && index !in order && order.size < player.mediaItemCount) {
            order += index
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
        return order.takeIf { it.size == player.mediaItemCount } ?: (0 until player.mediaItemCount).toList()
    }

    private fun beforeCommand() { automaticTarget = null; finishBlend() }

    override fun getState(): State = super.getState().buildUpon().setVolume(baseVolume).build()
    override fun handleSetVolume(volume: Float, volumeOperation: Int): ListenableFuture<*> {
        baseVolume = volume.coerceIn(0f, 1f); applyVolumes()
        return Futures.immediateVoidFuture()
    }
    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (!playWhenReady) beforeCommand()
        return super.handleSetPlayWhenReady(playWhenReady)
    }
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        beforeCommand(); return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
    }
    override fun handleSetMediaItems(items: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        beforeCommand(); return super.handleSetMediaItems(items, startIndex, startPositionMs)
    }
    override fun handleAddMediaItems(index: Int, items: List<MediaItem>): ListenableFuture<*> {
        beforeCommand(); return super.handleAddMediaItems(index, items)
    }
    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        beforeCommand(); return super.handleMoveMediaItems(fromIndex, toIndex, newIndex)
    }
    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, items: List<MediaItem>): ListenableFuture<*> {
        val metadataOnly = toIndex - fromIndex == items.size && items.indices.all { offset ->
            val index = fromIndex + offset
            index in 0 until active.mediaItemCount && active.getMediaItemAt(index).let { previous ->
                items[offset].buildUpon().setMediaMetadata(previous.mediaMetadata).build() == previous
            }
        }
        if (!metadataOnly) beforeCommand()
        return super.handleReplaceMediaItems(fromIndex, toIndex, items)
    }
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        beforeCommand(); return super.handleRemoveMediaItems(fromIndex, toIndex)
    }
    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        beforeCommand(); return super.handleSetRepeatMode(repeatMode)
    }
    override fun handleSetShuffleModeEnabled(enabled: Boolean): ListenableFuture<*> {
        beforeCommand(); return super.handleSetShuffleModeEnabled(enabled)
    }
    override fun handleStop(): ListenableFuture<*> {
        beforeCommand(); standby.stop(); preloadKey = null
        return super.handleStop()
    }
    override fun handleRelease(): ListenableFuture<*> {
        released = true
        ticker.cancel()
        active.removeListener(activeListener)
        outgoing = null
        standby.release()
        return super.handleRelease()
    }
}
