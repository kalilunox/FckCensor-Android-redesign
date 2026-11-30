package ru.fcensor.android.test

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn as Media3OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import ru.fcensor.android.player.CrossfadePlayer
import ru.fcensor.android.player.CrossfadeSettings
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** Runs with `am instrument -w`, without a test framework, credentials or network fixtures. */
@Media3OptIn(markerClass = [UnstableApi::class])
class PlaybackVerification : Instrumentation() {
    private lateinit var first: ExoPlayer
    private lateinit var second: ExoPlayer
    private lateinit var player: CrossfadePlayer
    private lateinit var controller: MediaController
    private lateinit var session: MediaSession
    private lateinit var playerScope: CoroutineScope
    private var config = CrossfadeSettings(3, false, 0)
    private var deadline = 0L
    private val passed = mutableListOf<String>()
    private val failures = mutableListOf<String>()
    private val fixtureFiles = mutableListOf<File>()
    private var fixtureDirectory: File? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        super.onStart()
        Thread({ verify() }, "silent-playback-verification").start()
    }

    private fun verify() {
        val started = SystemClock.elapsedRealtime()
        deadline = started + 45_000
        try {
            val directory = File(targetContext.cacheDir, "playback-verification-$started")
            check(directory.mkdir()) { "Cannot create private fixture directory" }
            fixtureDirectory = directory
            val eightSecondTracks = (0..3).map { index ->
                fixture("fixture-$index", writeSilentWav(directory, "eight-$index.wav", 8))
            }
            val shortTrack = fixture("fixture-short", writeSilentWav(directory, "two.wav", 2))
            createPlayers()

            runCase("overlap, controller and automatic transition") {
                reset(eightSecondTracks.take(3), startMs = 4_200)
                awaitOverlap(expectedIndex = 1)
                val before = main { nativePositions() }
                val markerChecks = main {
                    check(player.currentMediaItemIndex == 1) { "Session player did not expose incoming index" }
                    check(controller.currentMediaItem?.mediaId == eightSecondTracks[1].mediaId) { "Controller exposed wrong incoming item" }
                    check(!player.consumeAutomaticTransition(0, eightSecondTracks[0].mediaId)) { "Wrong index consumed automatic transition" }
                    check(player.consumeAutomaticTransition(1, eightSecondTracks[1].mediaId)) { "Automatic transition marker missing" }
                    check(!player.consumeAutomaticTransition(1, eightSecondTracks[1].mediaId)) { "Automatic transition consumed twice" }
                    true
                }
                check(markerChecks)
                boundedSleep(300)
                main {
                    check(first.isPlaying && second.isPlaying) { "Real overlap disappeared before either tail ended" }
                    val after = nativePositions()
                    check(after.first - before.first >= 100 && after.second - before.second >= 100) {
                        "Both native positions must advance during overlap: $before -> $after"
                    }
                    check(first.volume == 0f && second.volume == 0f && controller.volume == 0f) { "Silent verification changed volume" }
                }
            }

            runCase("pause stops both players and does not restart") {
                // Reuses the overlap above, or makes another one if the previous case failed.
                if (!main { first.isPlaying && second.isPlaying }) {
                    reset(eightSecondTracks.take(3), startMs = 4_200)
                    awaitOverlap(expectedIndex = 1)
                }
                main { controller.pause() }
                await("both paused", 3_000) { !first.isPlaying && !second.isPlaying && !player.playWhenReady && !controller.playWhenReady }
                val paused = main { player.currentMediaItemIndex to player.currentPosition }
                boundedSleep(1_100)
                main {
                    check(!first.isPlaying && !second.isPlaying && !controller.isPlaying) { "Playback restarted after pause" }
                    check(!first.playWhenReady && !second.playWhenReady) { "A hidden player still wants to play" }
                    check(player.currentMediaItemIndex == paused.first && kotlin.math.abs(player.currentPosition - paused.second) < 150) {
                        "Paused logical item or position changed"
                    }
                }
            }

            runCase("seek cancels outgoing tail") {
                reset(eightSecondTracks.take(3), startMs = 4_200)
                awaitOverlap(expectedIndex = 1)
                val oldTail = main { if (first.currentMediaItemIndex == 0) first else second }
                main { controller.seekTo(1, 2_000) }
                await("seek and tail cancellation", 3_000) {
                    controller.currentMediaItemIndex == 1 && controller.currentPosition in 1_800..3_200 &&
                        player.isPlaying && !oldTail.isPlaying && !oldTail.playWhenReady
                }
                boundedSleep(500)
                main {
                    check(!oldTail.isPlaying && !oldTail.playWhenReady) { "Outgoing tail resumed after seek" }
                    check(controller.currentMediaItemIndex == 1 && controller.currentPosition in 2_200..4_000) { "Seek did not stay on incoming song" }
                    check(listOf(first, second).count { it.isPlaying } == 1) { "Seek left two audible engines active" }
                }
            }

            runCase("transient audio focus loss stops both overlapping players") {
                reset(eightSecondTracks.take(3), startMs = 4_200)
                awaitOverlap(expectedIndex = 1)
                val audioManager = targetContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val otherFocusOwner = AudioManager.OnAudioFocusChangeListener { }
                try {
                    @Suppress("DEPRECATION")
                    val granted = main { audioManager.requestAudioFocus(otherFocusOwner, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) }
                    check(granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Transient focus request was not granted" }
                    await("both suppressed by focus loss", 3_000) { !first.isPlaying && !second.isPlaying && !controller.isPlaying }
                    val positions = main { nativePositions() }
                    boundedSleep(400)
                    main {
                        val after = nativePositions()
                        check(!first.isPlaying && !second.isPlaying) { "A hidden player kept playing during transient focus loss" }
                        check(kotlin.math.abs(after.first - positions.first) < 150 && kotlin.math.abs(after.second - positions.second) < 150) {
                            "A native position advanced while focus was unavailable"
                        }
                    }
                } finally {
                    main {
                        controller.pause()
                        @Suppress("DEPRECATION")
                        audioManager.abandonAudioFocus(otherFocusOwner)
                    }
                }
            }

            runCase("shuffle preloads and transitions to the real neighbor") {
                reset(eightSecondTracks, startMs = 0)
                main { controller.shuffleModeEnabled = true }
                await("shuffle enabled", 3_000) { player.shuffleModeEnabled && controller.shuffleModeEnabled }
                main {
                    val active = if (first.playWhenReady) first else second
                    active.setShuffleOrder(DefaultShuffleOrder(intArrayOf(0, 2, 1, 3), 42L))
                }
                await("shuffled neighbor mirror", 3_000) {
                    val active = if (first.playWhenReady) first else second
                    val standby = if (active === first) second else first
                    player.nextMediaItemIndex == 2 && standby.currentMediaItemIndex == 2 &&
                        standby.currentMediaItem?.mediaId == eightSecondTracks[2].mediaId && standby.playbackState == Player.STATE_READY
                }
                main { controller.seekTo(0, 4_600) }
                awaitOverlap(expectedIndex = 2)
                main { check(controller.currentMediaItem?.mediaId == eightSecondTracks[2].mediaId) { "Shuffle crossfade used list order instead of shuffle order" } }
            }

            runCase("sleep at track end blocks crossfade") {
                reset(eightSecondTracks.take(2), startMs = 5_200, settings = CrossfadeSettings(3, true, 0))
                boundedSleep(1_100)
                main {
                    check(player.currentMediaItemIndex == 0 && controller.currentMediaItemIndex == 0) { "Sleep-at-end unexpectedly advanced track" }
                    check(listOf(first, second).count { it.isPlaying } == 1) { "Sleep-at-end allowed an overlap" }
                    check(player.currentPosition > 5_800) { "Sleep test did not actually play through the fade window" }
                }
            }

            runCase("short incoming duration bounds crossfade") {
                reset(listOf(eightSecondTracks[0], shortTrack, eightSecondTracks[2]), startMs = 5_200)
                boundedSleep(750)
                main {
                    check(player.currentMediaItemIndex == 0 && listOf(first, second).count { it.isPlaying } == 1) {
                        "Two-second incoming song started too early for a bounded fade"
                    }
                }
                awaitOverlap(expectedIndex = 1)
                val overlapStarted = SystemClock.elapsedRealtime()
                val tail = main { if (first.currentMediaItemIndex == 0) first else second }
                main {
                    check(tail.currentPosition >= 6_850) { "Short-track fade started before its one-second window: ${tail.currentPosition}" }
                    check(player.currentPosition < 600) { "Short incoming song was already nearly consumed at transition" }
                }
                await("short fade finishes", 2_000) { !tail.isPlaying && !tail.playWhenReady }
                check(SystemClock.elapsedRealtime() - overlapStarted <= 1_450) { "Short incoming fade exceeded its duration bound" }
                main { check(controller.currentMediaItemIndex == 1) { "Short incoming song ended before fade completed" } }
            }
        } catch (error: Throwable) {
            failures += "setup: ${describe(error)}"
        } finally {
            try {
                main {
                    if (::controller.isInitialized) controller.release()
                    if (::session.isInitialized) session.release()
                    if (::player.isInitialized) player.release()
                    else {
                        if (::first.isInitialized) first.release()
                        if (::second.isInitialized) second.release()
                    }
                    if (::playerScope.isInitialized) playerScope.cancel()
                }
            } catch (error: Throwable) { failures += "cleanup: ${describe(error)}" }
            fixtureFiles.forEach { file -> if (file.exists() && !file.delete()) failures += "fixture cleanup failed" }
            fixtureDirectory?.let { directory -> if (directory.exists() && !directory.delete()) failures += "fixture directory cleanup failed" }
            val elapsed = SystemClock.elapsedRealtime() - started
            val summary = "${passed.size} passed, ${failures.size} failed, ${elapsed}ms; generated local silent WAV only"
            finish(if (failures.isEmpty()) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
                putString("summary", summary)
                putInt("checks", passed.size + failures.size)
                putInt("passed", passed.size)
                putInt("failed", failures.size)
                putString("failures", failures.joinToString("\n"))
                putString("stream", "\n$summary\n" + passed.joinToString("\n") { "PASS $it" } +
                    if (failures.isEmpty()) "\n" else failures.joinToString("\n", "\n", "\n") { "FAIL $it" })
            })
        }
    }

    private fun createPlayers() {
        main {
            playerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            fun nativePlayer() = ExoPlayer.Builder(targetContext)
                .setLooper(Looper.getMainLooper())
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 4_000, 200, 500).build())
                .build().apply {
                    volume = 0f
                    repeatMode = Player.REPEAT_MODE_OFF
                    setAudioAttributes(AudioAttributes.DEFAULT, false)
                }
            first = nativePlayer()
            second = nativePlayer()
            player = CrossfadePlayer(first, second, playerScope) { config }
            session = MediaSession.Builder(targetContext, player).setId("silent-verification-${SystemClock.elapsedRealtime()}").build()
        }
        val future = main { MediaController.Builder(targetContext, session.token).setApplicationLooper(Looper.getMainLooper()).buildAsync() }
        controller = future.get(8, TimeUnit.SECONDS)
    }

    private fun reset(items: List<MediaItem>, startMs: Long, settings: CrossfadeSettings = CrossfadeSettings(3, false, 0)) {
        main {
            config = settings
            controller.pause()
            controller.stop()
            controller.shuffleModeEnabled = false
            controller.repeatMode = Player.REPEAT_MODE_OFF
            controller.setMediaItems(items, 0, startMs)
            controller.volume = 0f
            controller.prepare()
            controller.play()
        }
        await("ready and playing ${items[0].mediaId}", 8_000) {
            controller.currentMediaItemIndex == 0 && controller.isPlaying && player.isPlaying &&
                first.playbackState == Player.STATE_READY && second.playbackState == Player.STATE_READY
        }
    }

    private fun awaitOverlap(expectedIndex: Int) = await("overlap to index $expectedIndex", 8_000) {
        first.isPlaying && second.isPlaying && player.currentMediaItemIndex == expectedIndex && controller.currentMediaItemIndex == expectedIndex
    }

    private fun await(label: String, timeoutMs: Long, condition: () -> Boolean) {
        val until = minOf(SystemClock.elapsedRealtime() + timeoutMs.coerceAtMost(10_000), deadline)
        while (SystemClock.elapsedRealtime() < until) {
            if (main(condition)) return
            Thread.sleep(60)
        }
        val state = main {
            "logical=${player.currentMediaItemIndex}@${player.currentPosition}, " +
                "first=${first.currentMediaItemIndex}@${first.currentPosition}/${first.playbackState}/${first.isPlaying}, " +
                "second=${second.currentMediaItemIndex}@${second.currentPosition}/${second.playbackState}/${second.isPlaying}"
        }
        error("Timeout waiting for $label ($state)")
    }

    private fun boundedSleep(milliseconds: Long) {
        check(SystemClock.elapsedRealtime() + milliseconds <= deadline) { "Verification exceeded 45-second budget" }
        Thread.sleep(milliseconds)
    }

    private fun runCase(name: String, action: () -> Unit) {
        try {
            check(SystemClock.elapsedRealtime() < deadline) { "Verification exceeded 45-second budget" }
            action()
            passed += name
            sendStatus(0, Bundle().apply { putString("stream", "PASS $name\n") })
        } catch (error: Throwable) {
            failures += "$name: ${describe(error)}"
            sendStatus(0, Bundle().apply { putString("stream", "FAIL $name: ${describe(error)}\n") })
            main { if (::controller.isInitialized) controller.pause() }
        }
    }

    private fun nativePositions(): Pair<Long, Long> = first.currentPosition to second.currentPosition

    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private fun fixture(id: String, file: File): MediaItem = MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(file)).setMimeType("audio/wav").build()

    private fun writeSilentWav(directory: File, name: String, seconds: Int): File {
        val sampleRate = 8_000
        val bytesPerSecond = sampleRate * 2
        val dataBytes = seconds * bytesPerSecond
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + dataBytes)
            .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
            .putShort(1.toShort()).putShort(1.toShort()).putInt(sampleRate).putInt(bytesPerSecond)
            .putShort(2.toShort()).putShort(16.toShort())
            .put("data".toByteArray(Charsets.US_ASCII)).putInt(dataBytes).array()
        val file = File(directory, name)
        fixtureFiles += file
        FileOutputStream(file).use { output ->
            output.write(header)
            val oneSecondSilence = ByteArray(bytesPerSecond)
            repeat(seconds) { output.write(oneSecondSilence) }
        }
        return file
    }

    private fun describe(error: Throwable): String = "${error.javaClass.simpleName}: ${error.message ?: "no message"}"
}
