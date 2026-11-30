package ru.fcensor.android.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.session.MediaController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import ru.fcensor.android.FckCensorApplication
import ru.fcensor.android.model.*
import ru.fcensor.android.player.QueueStore
import ru.fcensor.android.player.OfflineDownloadService
import ru.fcensor.android.player.QueuedTrack
import ru.fcensor.android.player.TrackMediaItem
import ru.fcensor.android.player.CrossfadePlayer
import ru.fcensor.android.player.moveQueueEntry

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class AppState(private val context: Context) {
    private val app = FckCensorApplication.instance
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private var searchGeneration = 0L
    private var activeSearchQuery = ""
    private val browseCache = AccountBrowseCache<String, BrowsePage>(20)
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playbackPlayer: Player? = null
    private var playbackListener: Player.Listener? = null
    private var playbackTimer: Job? = null
    private var waveStartJob: Deferred<Unit>? = null
    private var waveRefillJob: Job? = null
    private var waveRetryAllowed = true
    private var feedbackJob: Job? = null
    private var waveGeneration = 0L
    private var reportedWaveTrackId: String? = null
    private var listenedMs = 0L
    private var handledQueueEnd = false
    private var lastRefillAttemptMs = 0L
    private var startingAfterQueue = false
    private var editingQueue = false
    private var metadataGeneration = 0L
    private var metadataHydrationJob: Job? = null
    private val pendingMetadataIds = linkedSetOf<String>()
    private val metadataAttempts = mutableMapOf<String, Long>()
    private val knownTrackMetadata = linkedMapOf<String, YandexTrack>()

    private sealed interface BrowsePage
    private data class ArtistDetailsPage(val value: Pair<Artist, List<YandexTrack>>) : BrowsePage
    private data class ArtistAlbumsPage(val value: Pair<List<MusicAlbum>, Boolean>) : BrowsePage
    private data class AlbumTracksPage(val value: Pair<MusicAlbum, List<YandexTrack>>) : BrowsePage

    var connected by mutableStateOf(app.tokenStore.read() != null)
        private set
    var accountId by mutableStateOf(prefs.getString("account_id", null))
        private set
    var liked by mutableStateOf(loadTracks("liked_tracks"))
        private set
    var disliked by mutableStateOf(loadStringSet("disliked_tracks"))
        private set
    var playlists by mutableStateOf(emptyList<MusicPlaylist>())
        private set
    var artists by mutableStateOf(emptyList<Artist>())
        private set
    var results by mutableStateOf(emptyList<YandexTrack>())
        private set
    var stations by mutableStateOf(emptyList<WaveStation>())
        private set
    var recentSearches by mutableStateOf(loadSearches())
        private set
    var favorites by mutableStateOf(loadStringSet("favorites"))
        private set
    var loading by mutableStateOf(false)
        private set
    var searching by mutableStateOf(false)
        private set
    var searchNotice by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var catalogCount by mutableStateOf(app.catalog.all().size)
        private set
    var catalogRevision by mutableStateOf(0L)
        private set
    var catalogNotice by mutableStateOf<String?>(null)
        private set
    var catalogLoading by mutableStateOf(false)
        private set
    var waveStation by mutableStateOf<WaveStation?>(null)
        private set
    var waveBatchId by mutableStateOf<String?>(null)
        private set
    var waveNotice by mutableStateOf<String?>(null)
        private set
    var waveLoading by mutableStateOf(false)
        private set
    var queue by mutableStateOf(QueueStore.restore(context)?.tracks.orEmpty())
        private set
    var offlineDownloads by mutableStateOf(emptyList<OfflineDownloadEntry>())
        private set
    var downloadsPaused by mutableStateOf(false)
        private set
    var wifiOnlyDownloads by mutableStateOf(prefs.getBoolean("offline_wifi_only", true))
        private set
    var offlineStorageLimit by mutableStateOf(prefs.getLong("offline_limit_bytes", 1024L * 1024 * 1024))
        private set
    private var waveSession = WaveSession.restore(prefs.getString("wave_session", null),
        accountId.takeIf { connected }, queue.mapTo(mutableSetOf()) { it.track.id }).also { waveStation = it?.station }
    var audioQuality by mutableStateOf(prefs.getString("audio_quality", "automatic") ?: "automatic")
    var waveAfterQueue by mutableStateOf(prefs.getBoolean("wave_after_queue", false))
    var sleepAtEnd by mutableStateOf(prefs.getBoolean("sleep_at_end", false))
    var sleepDeadline by mutableStateOf(prefs.getLong("sleep_deadline", 0L))
    var haptics by mutableStateOf(prefs.getBoolean("haptics", true))
    var crossfadeSeconds by mutableStateOf(prefs.getInt("crossfade_seconds", 0))
        private set

    suspend fun initialize() = coroutineScope {
        launch { refreshCatalog(false) }
        launch {
            if (connected) refreshAccount(false)
            if (connected) loadStations()
        }
        launch { refreshDownloads() }
        requestTrackMetadata(queue.map(QueuedTrack::track))
    }

    /** Replacement audio stays playable while missing labels are resolved separately. */
    fun displayTrack(track: YandexTrack, choice: TrackVersionChoice = choiceFor(track.id)): YandexTrack = catalogRevision.let {
        val known = knownTrackMetadata[track.id]?.let { mergeTrackMetadata(track, it) } ?: track
        displayTrackWithReplacement(known, if (choice == TrackVersionChoice.ORIGINAL) null else app.catalog.find(track.id))
    }

    fun requestTrackMetadata(tracks: List<YandexTrack>) {
        if (!connected) return
        val now = android.os.SystemClock.elapsedRealtime()
        tracks.forEach { track ->
            if (track.id.all(Char::isDigit) && hasMissingTrackMetadata(displayTrack(track)) &&
                now - (metadataAttempts[track.id] ?: -600_000L) >= 60_000L) pendingMetadataIds += track.id
        }
        if (pendingMetadataIds.isEmpty() || metadataHydrationJob?.isActive == true) return
        val account = accountId
        val generation = metadataGeneration
        metadataHydrationJob = playbackScope.launch {
            delay(120) // Collect visible rows and queue entries into one request.
            app.catalog.awaitLoaded()
            while (pendingMetadataIds.isNotEmpty() && connected && accountId == account && generation == metadataGeneration) {
                val ids = pendingMetadataIds.take(50)
                pendingMetadataIds.removeAll(ids.toSet())
                ids.forEach { metadataAttempts[it] = android.os.SystemClock.elapsedRealtime() }
                try {
                    val found = withContext(Dispatchers.IO) { app.musicApi.tracks(ids) }
                    if (generation != metadataGeneration || accountId != account || !connected) return@launch
                    storeTrackMetadata(found)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Labels are optional; never block audio or hide local results. */ }
            }
        }
    }

    private fun cancelMetadataRequests() {
        metadataGeneration++
        metadataHydrationJob?.cancel(); metadataHydrationJob = null
        pendingMetadataIds.clear()
        metadataAttempts.clear()
    }

    private fun rememberApiMetadata(tracks: List<YandexTrack>) {
        if (tracks.isEmpty()) return
        val generation = metadataGeneration
        playbackScope.launch { if (generation == metadataGeneration) storeTrackMetadata(tracks) }
    }

    private suspend fun storeTrackMetadata(tracks: List<YandexTrack>) {
        if (tracks.isEmpty()) return
        tracks.forEach { track ->
            knownTrackMetadata[track.id] = knownTrackMetadata[track.id]?.let { mergeTrackMetadata(it, track) } ?: track
        }
        while (knownTrackMetadata.size > 1_000) knownTrackMetadata.remove(knownTrackMetadata.keys.first())
        val changed = try { app.catalog.enrichMetadata(tracks) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        catalogRevision++
        liked = liked.map { displayTrack(it) }
        results = results.map { displayTrack(it) }
        offlineDownloads = offlineDownloads.map { it.copy(track = displayTrack(it.track, it.version)) }
        val updated = queue.map { it.copy(track = displayTrack(it.track, it.version)) }
        if (updated != queue) {
            queue = updated
            playbackPlayer?.let { active ->
                updated.forEachIndexed { index, queued ->
                    if (index < active.mediaItemCount && active.getMediaItemAt(index).mediaId == queued.track.id) {
                        val item = active.getMediaItemAt(index)
                        val metadata = TrackMediaItem.create(queued).mediaMetadata
                        if (item.mediaMetadata != metadata) active.replaceMediaItem(index, item.buildUpon().setMediaMetadata(metadata).build())
                    }
                }
                QueueStore.save(context, updated, active.currentMediaItemIndex.coerceAtLeast(0), active.currentPosition)
            } ?: QueueStore.restore(context)?.let { QueueStore.save(context, updated, it.index, it.positionMs) }
        }
        prefs.edit().putString("liked_tracks", encodeTracks(liked))
            .putString("history_tracks", encodeTracks(loadTracks("history_tracks").map { displayTrack(it) })).apply()
        if (changed) refreshVisibleLocalSearch()
    }

    suspend fun refreshCatalog(force: Boolean) {
        catalogLoading = true
        try {
            app.catalog.awaitLoaded()
            catalogCount = app.catalog.all().size
            catalogLoading = catalogCount == 0
            refreshVisibleLocalSearch()
            catalogCount = app.catalog.refresh(force)
            catalogNotice = null
            catalogRevision++
            refreshVisibleLocalSearch()
            rememberApiMetadata(liked + queue.map(QueuedTrack::track))
            requestTrackMetadata(queue.map(QueuedTrack::track))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { catalogNotice = error.message ?: "Не удалось обновить базу замен." }
        finally { catalogLoading = false }
    }

    private suspend fun refreshVisibleLocalSearch() {
        val generation = searchGeneration
        val query = activeSearchQuery
        if (query.isBlank()) return
        val local = withContext(Dispatchers.Default) { app.catalog.search(query) }
        if (generation != searchGeneration) return
        results = mergeTracks(results, local.tracks)
        artists = mergeArtists(artists, local.artists)
        if (local.tracks.isNotEmpty() && !connected) searchNotice = "Результаты из базы замен. Для поиска в Яндексе подключи аккаунт."
    }

    suspend fun applyWaveSettings(mood: String, diversity: String = "default", language: String = "any") {
        withContext(Dispatchers.IO) { app.musicApi.setWaveSettings("user:onyourwave", mood, diversity, language) }
    }

    suspend fun connect(token: String) {
        loading = true
        try {
            val snapshot = withContext(Dispatchers.IO) { app.musicApi.account(token.trim()) }
            clearWave()
            cancelMetadataRequests()
            val switched = accountId != null && accountId != snapshot.uid
            if (switched) cancelPendingDownloads()
            app.tokenStore.save(token)
            browseCache.reset("account:${snapshot.uid}")
            accountId = snapshot.uid
            liked = snapshot.liked
            rememberApiMetadata(snapshot.liked)
            connected = true
            prefs.edit().putString("account_id", snapshot.uid).putLong("account_epoch", System.currentTimeMillis())
                .putString("liked_tracks", encodeTracks(snapshot.liked)).apply()
            if (switched) {
                disliked = emptySet()
                playlists = emptyList()
                prefs.edit().remove("disliked_tracks").remove("recent_searches").apply()
                recentSearches = emptyList()
            }
            refreshAccount(true)
            loadStations()
            message = "Аккаунт подключён. Загружено треков: ${liked.size}."
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            message = error.message ?: "Не удалось подключить аккаунт. Проверьте токен и интернет."
        } finally { loading = false }
    }

    suspend fun refreshAccount(force: Boolean = true) {
        if (!connected) return
        val uid = accountId ?: return
        loading = true
        try {
            val snapshot = withContext(Dispatchers.IO) { app.musicApi.account() }
            if (accountId != uid || snapshot.uid != uid) return
            liked = snapshot.liked
            rememberApiMetadata(snapshot.liked)
            prefs.edit().putString("liked_tracks", encodeTracks(liked)).apply()
            withContext(Dispatchers.IO) {
                runCatching { app.musicApi.dislikes(uid) }.getOrDefault(disliked) to
                    runCatching { app.musicApi.playlists(uid) }.getOrDefault(playlists)
            }.let { (foundDislikes, foundPlaylists) ->
                disliked = foundDislikes
                playlists = foundPlaylists
                prefs.edit().putString("disliked_tracks", JSONArray(foundDislikes.toList()).toString()).apply()
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (force) message = error.message ?: "Не удалось обновить коллекцию."
        } finally { loading = false }
    }

    suspend fun search(query: String) {
        val clean = query.trim()
        val generation = ++searchGeneration
        activeSearchQuery = clean
        searchNotice = null
        if (clean.isEmpty()) { results = emptyList(); artists = emptyList(); searching = false; return }
        searching = true
        try {
            val cached = withContext(Dispatchers.IO) { readSearchCache(clean) }
            if (generation != searchGeneration) return
            results = cached.first
            artists = mergeArtists(emptyList(), cached.second)
            app.catalog.awaitLoaded()
            val local = withContext(Dispatchers.Default) { app.catalog.search(clean) }
            if (generation != searchGeneration) return
            results = mergeTracks(local.tracks, cached.first)
            artists = mergeArtists(local.artists, cached.second)
            if (!connected) {
                searchNotice = if (catalogLoading && catalogCount == 0) "База замен загружается. Найденные песни появятся здесь автоматически."
                    else "Поиск в базе замен. Для поиска в Яндекс Музыке подключи аккаунт."
                return
            }
            val searchAccountId = accountId
            val response = withTimeout(8_000) { app.musicApi.searchAsync(clean) }
            val latestLocal = withContext(Dispatchers.Default) { app.catalog.search(clean) }
            if (generation != searchGeneration || !connected || accountId != searchAccountId) return
            rememberApiMetadata(response.tracks)
            results = mergeTracks(response.tracks, latestLocal.tracks, cached.first)
            artists = mergeArtists(response.artists, latestLocal.artists + cached.second)
            val foundTracks = results
            val foundArtists = artists
            withContext(Dispatchers.IO) { saveSearchCache(clean, foundTracks, foundArtists) }
        } catch (_: TimeoutCancellationException) {
            if (generation == searchGeneration) searchNotice = "Яндекс не ответил за 8 секунд. Результаты из базы замен и кеша сохранены — попробуй ещё раз."
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (generation != searchGeneration) return
            searchNotice = if (results.isNotEmpty() || artists.isNotEmpty()) "Часть результатов загружена из сохранённой базы. ${error.message.orEmpty()}"
                else error.message ?: "Поиск не сработал. Проверьте интернет и повторите."
        } finally { if (generation == searchGeneration) searching = false }
    }

    private fun mergeTracks(vararg groups: List<YandexTrack>): List<YandexTrack> {
        val merged = linkedMapOf<String, YandexTrack>()
        groups.forEach { tracks -> tracks.forEach { track ->
            merged[track.id] = merged[track.id]?.let { mergeTrackMetadata(it, track) } ?: track
        } }
        return merged.values.map { displayTrack(it) }
    }

    private fun mergeArtists(remote: List<Artist>, local: List<Artist>): List<Artist> {
        return mergeArtistResults(remote, local, activeSearchQuery)
    }

    private fun searchCacheKey(query: String): String = "search_cache_" + normalizeMusicName(query).hashCode().toUInt().toString(16)

    private fun saveSearchCache(query: String, tracks: List<YandexTrack>, artists: List<Artist>) {
        val key = searchCacheKey(query)
        val artistArray = JSONArray().also { array -> artists.take(40).forEach { array.put(encodeArtistCacheEntry(it)) } }
        val previousKeys = runCatching {
            val values = JSONArray(prefs.getString("search_cache_keys", "[]"))
            (0 until values.length()).map(values::optString)
        }.getOrDefault(emptyList())
        val keys = listOf(key) + previousKeys.filterNot { it == key }
        val editor = prefs.edit().putString(key + "_tracks", encodeTracks(tracks.take(200)))
            .putString(key + "_artists", artistArray.toString()).putString("search_cache_keys", JSONArray(keys.take(12)).toString())
        keys.drop(12).forEach { old -> editor.remove(old + "_tracks").remove(old + "_artists") }
        editor.apply()
    }

    private fun readSearchCache(query: String): Pair<List<YandexTrack>, List<Artist>> {
        val key = searchCacheKey(query)
        val tracks = loadTracks(key + "_tracks")
        val artists = runCatching {
            val array = JSONArray(prefs.getString(key + "_artists", "[]"))
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                decodeArtistCacheEntry(o)
            }
        }.getOrDefault(emptyList())
        return tracks to artists
    }

    suspend fun loadStations() {
        try { stations = withContext(Dispatchers.IO) { app.musicApi.waveStations() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { message = error.message ?: "Не удалось загрузить сценарии волны." }
    }

    suspend fun startWave(station: WaveStation, controller: Player, after: String? = null, seed: YandexTrack? = null, automatic: Boolean = false) {
        clearWave()
        startingAfterQueue = automatic
        val generation = waveGeneration
        val account = accountId ?: run { message = "Сначала подключите аккаунт Яндекс Музыки."; return }
        val active = playbackPlayer ?: controller
        val work = playbackScope.async {
            loading = true
            try {
                val batch = withContext(Dispatchers.IO) { app.musicApi.wave(station.id, after) }
                if (generation != waveGeneration || account != accountId || !connected) return@async
                if (automatic && (!waveAfterQueue || !active.playWhenReady ||
                    !shouldStartQueueWave(active.repeatMode, sleepAtEnd, sleepDeadline))) return@async
                rememberApiMetadata(batch.tracks)
                val session = WaveSession(station, account)
                seed?.let { session.includeSeed(it.id) }
                val fresh = session.accept(batch, disliked)
                val tracks = if (seed == null) fresh else listOf(seed) + fresh
                if (tracks.isEmpty()) throw ApiException("Яндекс пока не вернул подходящие песни. Попробуйте другую волну.")
                waveSession = session
                waveStation = station
                waveBatchId = batch.batchId
                queue = tracks.map(::queuedTrack)
                reportedWaveTrackId = null
                listenedMs = 0
                handledQueueEnd = false
                sendWaveFeedback(session, "radioStarted", batchId = batch.batchId)
                QueueStore.save(context, queue, 0, 0)
                saveWaveSession()
                active.shuffleModeEnabled = false
                active.setMediaItems(queue.map(TrackMediaItem::create))
                active.prepare()
                active.play()
                message = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (generation == waveGeneration) message = error.message ?: "Не удалось включить волну." }
            finally { if (generation == waveGeneration) { loading = false; waveStartJob = null; startingAfterQueue = false } }
        }
        waveStartJob = work
        work.await()
    }

    private fun clearWave() {
        waveGeneration++
        waveStartJob?.cancel(); waveStartJob = null
        waveRefillJob?.cancel(); waveRefillJob = null
        feedbackJob?.cancel(); feedbackJob = null
        waveSession = null
        waveStation = null
        waveBatchId = null
        waveNotice = null
        waveLoading = false
        waveRetryAllowed = true
        reportedWaveTrackId = null
        listenedMs = 0
        startingAfterQueue = false
        loading = false
        prefs.edit().remove("wave_session").apply()
    }

    private fun saveWaveSession() {
        prefs.edit().putString("wave_session", waveSession?.encode()).apply()
    }

    private fun sendWaveFeedback(session: WaveSession, type: String, trackId: String? = null,
                                 playedSeconds: Double = 0.0, batchId: String? = trackId?.let(session::batchFor)) {
        if (trackId != null && batchId == null) return
        val preceding = feedbackJob
        feedbackJob = playbackScope.launch {
            preceding?.join()
            if (waveSession !== session || accountId != session.accountId) return@launch
            try { withContext(Dispatchers.IO) {
                app.musicApi.waveFeedback(session.station.id, batchId.orEmpty(), type, trackId, playedSeconds)
            } } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Listening feedback is best effort and never stops audio. */ }
        }
    }

    private fun reportWaveStart(active: Player) {
        val session = waveSession ?: return
        val id = active.currentMediaItem?.mediaId ?: return
        if (!active.playWhenReady || reportedWaveTrackId == id) return
        session.transition(id)
        reportedWaveTrackId = id
        listenedMs = 0
        sendWaveFeedback(session, "trackStarted", id)
        saveWaveSession()
    }

    private fun appendWave(active: Player, manual: Boolean = false) {
        val session = waveSession ?: return
        if (!connected || (!waveRetryAllowed && !manual) || waveRefillJob?.isActive == true || waveStartJob?.isActive == true ||
            active.mediaItemCount - active.currentMediaItemIndex > 3) return
        lastRefillAttemptMs = android.os.SystemClock.elapsedRealtime()
        val cursor = session.cursor ?: active.currentMediaItem?.mediaId ?: return
        val events = feedbackJob
        waveRefillJob = playbackScope.launch {
            waveLoading = true
            try {
                events?.join()
                if (waveSession !== session || playbackPlayer !== active) return@launch
                val batch = withContext(Dispatchers.IO) { app.musicApi.wave(session.station.id, cursor) }
                if (waveSession !== session || accountId != session.accountId || playbackPlayer !== active) return@launch
                rememberApiMetadata(batch.tracks)
                val fresh = session.accept(batch, disliked)
                if (fresh.isEmpty()) { waveNotice = "Яндекс пока не вернул новых песен. Волна повторит запрос."; return@launch }
                val ended = active.playbackState == Player.STATE_ENDED
                val index = active.currentMediaItemIndex
                queue = queue + fresh.map(::queuedTrack)
                waveBatchId = batch.batchId
                active.addMediaItems(fresh.map(::queuedTrack).map(TrackMediaItem::create))
                android.util.Log.i("FckWave", "Refill added=${fresh.size} queue=${queue.size}")
                QueueStore.save(context, queue, index.coerceAtLeast(0), active.currentPosition)
                saveWaveSession()
                if (ended && index + 1 < active.mediaItemCount) {
                    active.seekTo(index + 1, 0)
                    active.prepare()
                }
                waveNotice = null
                waveRetryAllowed = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val status = (error as? ApiException)?.status
                if (status != null && status in 400..499 && status != 408 && status != 429) waveRetryAllowed = false
                android.util.Log.w("FckWave", "Refill failed status=${(error as? ApiException)?.status ?: 0}")
                if (waveSession === session) waveNotice = "Не удалось продолжить волну. ${error.message ?: "Проверьте интернет."}"
            } finally {
                if (waveSession === session) waveLoading = false
            }
        }
    }

    fun retryWave() {
        if (waveRefillJob?.isActive == true) return
        playbackPlayer?.let { appendWave(it, manual = true) }
    }

    /** Owned by the playback service; closing the activity never cancels radio or timers. */
    fun attachPlaybackPlayer(active: Player) {
        if (playbackPlayer === active) return
        playbackPlayer?.let(::detachPlaybackPlayer)
        playbackPlayer = active
        requestTrackMetadata(queue.map(QueuedTrack::track))
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val actualReason = if ((active as? CrossfadePlayer)?.consumeAutomaticTransition(active.currentMediaItemIndex, mediaItem?.mediaId) == true)
                    Player.MEDIA_ITEM_TRANSITION_REASON_AUTO else reason
                if (waveSession == null && waveStartJob?.isActive == true &&
                    (actualReason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK || actualReason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)) clearWave()
                val session = waveSession
                reportedWaveTrackId?.let { previous ->
                    if (session != null) sendWaveFeedback(session,
                        if (actualReason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || actualReason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) "trackFinished" else "skip",
                        previous, listenedMs / 1000.0)
                }
                reportedWaveTrackId = null
                listenedMs = 0
                handledQueueEnd = false
                val automatic = actualReason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || actualReason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                if (sleepAtEnd && automatic) { active.pause(); updateSleepAtEnd(false) }
                mediaItem?.mediaId?.let { id ->
                    waveSession?.transition(id)
                    queue.getOrNull(active.currentMediaItemIndex)?.track?.takeIf { it.id == id }?.let(::rememberPlayed)
                }
                persistQueue(active.currentMediaItemIndex, active.currentPosition)
                saveWaveSession()
                reportWaveStart(active)
                if (active.playWhenReady) appendWave(active)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && waveSession == null && waveStartJob?.isActive == true) clearWave()
                persistQueue(active.currentMediaItemIndex, active.currentPosition)
                if (playWhenReady) { reportWaveStart(active); appendWave(active) }
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && waveSession == null && waveStartJob?.isActive == true) clearWave()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState != Player.STATE_ENDED || editingQueue) return
                reportedWaveTrackId?.let { id ->
                    waveSession?.let { sendWaveFeedback(it, "trackFinished", id, listenedMs / 1000.0) }
                    reportedWaveTrackId = null
                }
                if (sleepAtEnd) { active.pause(); updateSleepAtEnd(false); return }
                if (waveSession != null) { if (active.playWhenReady) appendWave(active); return }
                if (handledQueueEnd || !connected || !waveAfterQueue || !active.playWhenReady ||
                    !shouldStartQueueWave(active.repeatMode, sleepAtEnd, sleepDeadline)) return
                val last = queue.getOrNull(active.currentMediaItemIndex)?.track ?: return
                handledQueueEnd = true
                playbackScope.launch { startWave(WaveStation("track:${last.id}", "Волна по треку · ${last.title}", "track"), active, after = last.id, automatic = true) }
            }
        }
        playbackListener = listener
        active.addListener(listener)
        playbackTimer = playbackScope.launch {
            var lastTick = android.os.SystemClock.elapsedRealtime()
            var saveTicks = 0
            while (true) {
                delay(1_000)
                val now = android.os.SystemClock.elapsedRealtime()
                if (active.isPlaying) listenedMs += (now - lastTick).coerceIn(0L, 2_000L)
                lastTick = now
                if (sleepDeadline > 0 && System.currentTimeMillis() >= sleepDeadline) {
                    active.pause()
                    updateSleepDeadline(0)
                }
                if (++saveTicks >= 5) {
                    persistQueue(active.currentMediaItemIndex, active.currentPosition)
                    saveTicks = 0
                }
                if (active.playWhenReady && now - lastRefillAttemptMs >= 15_000) appendWave(active)
            }
        }
    }

    fun detachPlaybackPlayer(active: Player) {
        if (playbackPlayer !== active) return
        persistQueue(active.currentMediaItemIndex, active.currentPosition)
        playbackListener?.let(active::removeListener)
        playbackListener = null
        playbackTimer?.cancel(); playbackTimer = null
        waveRefillJob?.cancel(); waveRefillJob = null
        waveStartJob?.cancel(); waveStartJob = null
        feedbackJob?.cancel(); feedbackJob = null
        reportedWaveTrackId = null
        playbackPlayer = null
    }

    suspend fun toggleReaction(track: YandexTrack, isDislike: Boolean) {
        val uid = accountId ?: run { message = "Сначала подключите аккаунт Яндекс Музыки."; return }
        val wasSet = if (isDislike) track.id in disliked else liked.any { it.id == track.id }
        try {
            val ok = withContext(Dispatchers.IO) { app.musicApi.react(uid, track.id, isDislike, wasSet) }
            if (!ok) throw ApiException("Яндекс не подтвердил реакцию. Попробуйте ещё раз.")
            if (isDislike) {
                disliked = if (wasSet) disliked - track.id else disliked + track.id
                if (!wasSet) liked = liked.filterNot { it.id == track.id }
            } else {
                liked = if (wasSet) liked.filterNot { it.id == track.id } else listOf(track) + liked.filterNot { it.id == track.id }
                if (!wasSet) disliked = disliked - track.id
            }
            prefs.edit().putString("liked_tracks", encodeTracks(liked))
                .putString("disliked_tracks", JSONArray(disliked.toList()).toString()).apply()
        } catch (error: Exception) { message = error.message ?: "Не удалось синхронизировать реакцию." }
    }

    fun toggleFavorite(id: String) {
        favorites = if (id in favorites) favorites - id else favorites + id
        prefs.edit().putString("favorites", JSONArray(favorites.toList()).toString()).apply()
    }

    fun versionFor(id: String): TrackVersionChoice =
        runCatching { TrackVersionChoice.valueOf(prefs.getString("version_$id", "AUTOMATIC") ?: "AUTOMATIC") }
            .getOrDefault(TrackVersionChoice.AUTOMATIC)

    fun setVersion(id: String, choice: TrackVersionChoice) { prefs.edit().putString("version_$id", choice.name).apply() }
    fun choiceFor(id: String): TrackVersionChoice = versionFor(id)

    fun startQueue(tracks: List<YandexTrack>, index: Int, controller: MediaController) {
        if (tracks.isEmpty()) return
        val queued = tracks.map(::queuedTrack)
        clearWave()
        handledQueueEnd = false
        queue = queued
        controller.shuffleModeEnabled = false
        controller.setMediaItems(queued.map(TrackMediaItem::create), index.coerceIn(0, queued.lastIndex), 0)
        controller.prepare()
        controller.play()
        QueueStore.save(context, queued, index.coerceIn(0, queued.lastIndex), 0)
        requestTrackMetadata(tracks)
    }

    fun chooseCurrentVersion(index: Int, choice: TrackVersionChoice, controller: MediaController) {
        val existing = queue.getOrNull(index) ?: return
        setVersion(existing.track.id, choice)
        val updated = queue.toMutableList()
        updated[index] = queuedTrack(existing.track, choice)
        queue = updated
        val wasPlaying = controller.isPlaying
        val position = controller.currentPosition
        controller.replaceMediaItem(index, TrackMediaItem.create(updated[index]))
        if (index == controller.currentMediaItemIndex) {
            controller.seekTo(index, position)
            if (wasPlaying) controller.play()
        }
        QueueStore.save(context, updated, controller.currentMediaItemIndex.coerceAtLeast(0), position)
    }

    fun moveQueueItem(from: Int, to: Int, controller: MediaController) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val active = playbackPlayer ?: controller
        if (active.mediaItemCount != queue.size) return
        queue = moveQueueEntry(queue, from, to)
        editingQueue = true
        try { active.moveMediaItem(from, to) } finally { editingQueue = false }
        saveEditedQueue(active)
    }

    fun removeQueueItem(index: Int, controller: MediaController) {
        if (index !in queue.indices) return
        val active = playbackPlayer ?: controller
        if (active.mediaItemCount != queue.size) return
        val removingCurrent = index == active.currentMediaItemIndex
        queue = queue.toMutableList().apply { removeAt(index) }
        if (queue.isEmpty()) clearWave()
        editingQueue = true
        try {
            active.removeMediaItem(index)
            if (queue.isEmpty()) active.pause()
            else if (removingCurrent && active.playbackState == Player.STATE_ENDED) {
                active.seekTo(index.coerceAtMost(queue.lastIndex), 0)
                active.prepare()
            }
        } finally { editingQueue = false }
        saveEditedQueue(active)
    }

    fun enqueueNext(track: YandexTrack, controller: MediaController) = enqueueTrack(track, controller, false)
    fun enqueueLast(track: YandexTrack, controller: MediaController) = enqueueTrack(track, controller, true)

    fun playQueueItemNext(index: Int, controller: MediaController) {
        val active = playbackPlayer ?: controller
        val current = active.currentMediaItemIndex
        if (index !in queue.indices || current !in queue.indices || index == current) return
        val target = if (index < current) current else current + 1
        moveQueueItem(index, target, controller)
        (active as? CrossfadePlayer)?.prioritizeEntry(target, atEnd = false)
        saveEditedQueue(active)
    }

    fun playQueueItemLast(index: Int, controller: MediaController) {
        if (index !in queue.indices) return
        val active = playbackPlayer ?: controller
        moveQueueItem(index, queue.lastIndex, controller)
        (active as? CrossfadePlayer)?.prioritizeEntry(queue.lastIndex, atEnd = true)
        saveEditedQueue(active)
    }

    private fun enqueueTrack(track: YandexTrack, controller: MediaController, atEnd: Boolean) {
        val active = playbackPlayer ?: controller
        if (active.mediaItemCount != queue.size) return
        val index = if (atEnd) queue.size else (active.currentMediaItemIndex + 1).coerceIn(0, queue.size)
        val queued = queuedTrack(track)
        waveSession?.includeSeed(track.id)
        queue = queue.toMutableList().apply { add(index, queued) }
        editingQueue = true
        try {
            active.addMediaItem(index, TrackMediaItem.create(queued))
            (active as? CrossfadePlayer)?.prioritizeEntry(index, atEnd)
        } finally { editingQueue = false }
        handledQueueEnd = false
        saveEditedQueue(active)
        requestTrackMetadata(listOf(track))
        android.widget.Toast.makeText(context, if (atEnd) "Песня добавлена в конец очереди." else "Песня будет следующей.",
            android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun saveEditedQueue(active: Player) {
        QueueStore.save(context, queue, active.currentMediaItemIndex.coerceAtLeast(0), active.currentPosition)
        saveWaveSession()
    }

    fun persistQueue(index: Int, positionMs: Long) {
        if (queue.isNotEmpty()) QueueStore.savePosition(context, index.coerceIn(0, queue.lastIndex), positionMs)
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    suspend fun refreshDownloads() = withContext(Dispatchers.Main.immediate) {
        val cursor = app.downloadManager.downloadIndex.getDownloads()
        val found = mutableListOf<OfflineDownloadEntry>()
        try {
            while (cursor.moveToNext()) {
                val item = cursor.download
                val request = item.request
                val metadata = runCatching { JSONObject(String(request.data, Charsets.UTF_8)) }.getOrDefault(JSONObject())
                val trackId = metadata.optString("trackId").ifBlank { request.id.substringBefore('@') }
                val track = YandexTrack(trackId, metadata.optString("title", "Трек $trackId"), metadata.optString("artist"),
                    metadata.optString("cover").takeIf(String::isNotBlank), metadata.optLong("durationMs").takeIf { it > 0 },
                    metadata.optString("artistId").takeIf(String::isNotBlank), metadata.optString("albumId").takeIf(String::isNotBlank),
                    metadata.optBoolean("isLocal"), metadata.optString("albumTitle").takeIf(String::isNotBlank),
                    metadata.optInt("albumYear").takeIf { it > 0 }, metadata.optInt("albumPosition").takeIf { it > 0 })
                val version = runCatching { TrackVersionChoice.valueOf(metadata.optString("version", "AUTOMATIC")) }
                    .getOrDefault(TrackVersionChoice.AUTOMATIC)
                found += OfflineDownloadEntry(request.id, track, version, item.state, item.percentDownloaded,
                    item.bytesDownloaded, request.uri.toString(), request.data)
            }
        } finally { cursor.close() }
        offlineDownloads = found.map { it.copy(track = displayTrack(it.track, it.version)) }
            .sortedWith(compareBy({ it.state != Download.STATE_COMPLETED }, { it.track.title.lowercase() }))
        requestTrackMetadata(offlineDownloads.map(OfflineDownloadEntry::track))
        downloadsPaused = app.downloadManager.downloadsPaused
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun downloadOffline(track: YandexTrack, choice: TrackVersionChoice = choiceFor(track.id)) {
        val replacement = app.catalog.find(track.id)
        if (choice == TrackVersionChoice.ORIGINAL && !connected) {
            message = "Для оригинальной версии сначала подключите аккаунт Яндекс Музыки."
            return
        }
        if (replacement == null && !connected) {
            message = "Этой песне требуется подключение к Яндекс Музыке."
            return
        }
        val effectiveVersion = if (choice == TrackVersionChoice.AUTOMATIC) TrackVersionChoice.AUTOMATIC else choice
        val queued = QueuedTrack(track, effectiveVersion)
        val uri = TrackMediaItem.uri(queued)
        val id = "${track.id}@${effectiveVersion.name}"
        val existing = runCatching { app.downloadManager.downloadIndex.getDownload(id) }.getOrNull()
        if (existing?.state == Download.STATE_COMPLETED) { message = "Песня уже сохранена для офлайн-прослушивания."; return }
        val estimate = estimatedOfflineBytes(track.durationMs)
        if (projectedOfflineUsage(excludingId = id, incomingBytes = estimate) > offlineStorageLimit) {
            message = "Не хватает места в выбранном лимите. Удалите загрузки или увеличьте его в настройках."
            return
        }
        val data = JSONObject().put("trackId", track.id).put("title", track.title).put("artist", track.artist)
            .put("cover", track.cover).put("durationMs", track.durationMs).put("artistId", track.artistId)
            .put("albumId", track.albumId).put("albumTitle", track.albumTitle).put("albumYear", track.albumYear)
            .put("albumPosition", track.albumPosition).put("isLocal", track.isLocal).put("version", effectiveVersion.name)
            .toString().toByteArray(Charsets.UTF_8)
        try {
            val request = DownloadRequest.Builder(id, uri).setMimeType("audio/mpeg").setData(data).build()
            DownloadService.sendAddDownload(context, OfflineDownloadService::class.java, request, true)
            message = "Песня добавлена в фоновые загрузки."
        } catch (error: Exception) { message = error.message ?: "Не удалось начать загрузку." }
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun pauseDownloads() {
        DownloadService.sendPauseDownloads(context, OfflineDownloadService::class.java, false)
        downloadsPaused = true
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun resumeDownloads() {
        DownloadService.sendResumeDownloads(context, OfflineDownloadService::class.java, false)
        downloadsPaused = false
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun retryDownload(item: OfflineDownloadEntry) {
        runCatching {
            val request = DownloadRequest.Builder(item.id, android.net.Uri.parse(item.uri))
                .setMimeType("audio/mpeg").setData(item.requestData).build()
            DownloadService.sendAddDownload(context, OfflineDownloadService::class.java, request, true)
        }.onFailure { message = it.message ?: "Не удалось повторить загрузку." }
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun removeDownload(item: OfflineDownloadEntry) {
        DownloadService.sendRemoveDownload(context, OfflineDownloadService::class.java, item.id, false)
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun updateWifiOnlyDownloads(value: Boolean) {
        wifiOnlyDownloads = value
        prefs.edit().putBoolean("offline_wifi_only", value).apply()
        val requirement = if (value) Requirements.NETWORK_UNMETERED else Requirements.NETWORK
        DownloadService.sendSetRequirements(context, OfflineDownloadService::class.java, Requirements(requirement), false)
    }

    fun updateOfflineStorageLimit(value: Long) {
        offlineStorageLimit = value.coerceIn(128L * 1024 * 1024, 8L * 1024 * 1024 * 1024)
        prefs.edit().putLong("offline_limit_bytes", offlineStorageLimit).apply()
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun projectedOfflineUsage(excludingId: String? = null, incomingBytes: Long = 0): Long {
        val reservations = mutableListOf<OfflineStorageReservation>()
        val cursor = runCatching { app.downloadManager.downloadIndex.getDownloads() }.getOrNull()
            ?: return app.offlineCache.cacheSpace + incomingBytes.coerceAtLeast(0)
        try {
            while (cursor.moveToNext()) {
                val download = cursor.download
                if (download.request.id == excludingId) continue
                val metadata = runCatching { JSONObject(String(download.request.data, Charsets.UTF_8)) }.getOrDefault(JSONObject())
                val estimate = estimatedOfflineBytes(metadata.optLong("durationMs").takeIf { it > 0 })
                reservations += OfflineStorageReservation(download.bytesDownloaded, estimate, download.state == Download.STATE_COMPLETED)
            }
        } finally { cursor.close() }
        return projectedOfflineBytes(app.offlineCache.cacheSpace, reservations, incomingBytes)
    }

    private fun estimatedOfflineBytes(durationMs: Long?): Long = estimateOfflineDownloadBytes(durationMs)

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun cancelPendingDownloads() {
        runCatching {
            val cursor = app.downloadManager.downloadIndex.getDownloads()
            try {
                while (cursor.moveToNext()) {
                    val download = cursor.download
                    if (download.state != Download.STATE_COMPLETED) {
                        DownloadService.sendRemoveDownload(context, OfflineDownloadService::class.java, download.request.id, false)
                    }
                }
            } finally { cursor.close() }
        }
    }

    fun startOffline(entry: OfflineDownloadEntry, controller: MediaController) {
        val queued = listOf(QueuedTrack(entry.track, entry.version))
        clearWave()
        handledQueueEnd = false
        queue = queued
        controller.setMediaItems(queued.map(TrackMediaItem::create), 0, 0)
        controller.prepare()
        controller.play()
        QueueStore.save(context, queued, 0, 0)
    }

    private fun queuedTrack(track: YandexTrack, choice: TrackVersionChoice = choiceFor(track.id)): QueuedTrack {
        return QueuedTrack(displayTrack(track, choice), choice)
    }

    fun rememberSearch(query: String) {
        val clean = query.trim().take(100)
        if (clean.isEmpty()) return
        recentSearches = (listOf(clean) + recentSearches.filterNot { it.equals(clean, true) }).take(20)
        prefs.edit().putString("recent_searches", JSONArray(recentSearches).toString()).apply()
    }

    fun removeSearch(query: String) {
        recentSearches = recentSearches.filterNot { it == query }
        prefs.edit().putString("recent_searches", JSONArray(recentSearches).toString()).apply()
    }

    fun clearSearches() { recentSearches = emptyList(); prefs.edit().remove("recent_searches").apply() }

    fun rememberPlayed(track: YandexTrack) {
        val history = loadTracks("history_tracks").filterNot { it.id == track.id }
        val updated = (listOf(track) + history).take(100)
        prefs.edit().putString("history_tracks", encodeTracks(updated)).apply()
    }

    fun history(): List<YandexTrack> = loadTracks("history_tracks")
    fun saveSetting(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    fun setQuality(value: String) { audioQuality = value; prefs.edit().putString("audio_quality", value).apply() }
    fun updateWaveAfterQueue(value: Boolean) {
        waveAfterQueue = value
        saveSetting("wave_after_queue", value)
        if (!value && startingAfterQueue) clearWave()
    }
    fun updateSleepAtEnd(value: Boolean) { sleepAtEnd = value; saveSetting("sleep_at_end", value) }
    fun updateHaptics(value: Boolean) { haptics = value; saveSetting("haptics", value) }
    fun setCrossfade(value: Int) { crossfadeSeconds = value.coerceIn(0, 12); prefs.edit().putInt("crossfade_seconds", crossfadeSeconds).apply() }
    fun updateSleepDeadline(value: Long) { sleepDeadline = value; prefs.edit().putLong("sleep_deadline", value).apply() }

    fun disconnect() {
        clearWave()
        cancelMetadataRequests()
        cancelPendingDownloads()
        browseCache.reset("disconnected")
        app.tokenStore.delete()
        connected = false
        accountId = null
        liked = emptyList(); disliked = emptySet(); playlists = emptyList()
        prefs.edit().remove("account_id").remove("liked_tracks").remove("disliked_tracks").apply()
    }

    suspend fun artistDetails(id: String): Pair<Artist, List<YandexTrack>> = cachedBrowsePage("artist:$id") {
        ArtistDetailsPage(app.musicApi.artistDetails(id))
    }.value.also { rememberApiMetadata(it.second) }

    suspend fun artistAlbums(id: String, page: Int): Pair<List<MusicAlbum>, Boolean> = cachedBrowsePage("artist-albums:$id:$page") {
        ArtistAlbumsPage(app.musicApi.artistAlbums(id, page))
    }.value

    suspend fun albumTracks(id: String): Pair<MusicAlbum, List<YandexTrack>> = cachedBrowsePage("album:$id") {
        AlbumTracksPage(app.musicApi.albumTracks(id))
    }.value.also { rememberApiMetadata(it.second) }

    private fun browseAccountKey(): String = if (connected) "account:${accountId.orEmpty()}" else "disconnected"

    private suspend inline fun <reified T : BrowsePage> cachedBrowsePage(key: String, crossinline load: () -> T): T {
        currentCoroutineContext().ensureActive()
        val account = browseAccountKey()
        val request = browseCache.capture(account)
        (browseCache.get(request, key) as? T)?.let { return it }
        val result = withContext(Dispatchers.IO) { load() }
        currentCoroutineContext().ensureActive()
        if (browseAccountKey() != account || !browseCache.put(request, key, result)) {
            throw CancellationException("Аккаунт изменился во время загрузки страницы.")
        }
        return result
    }
    suspend fun playlistTracks(playlist: MusicPlaylist) = withContext(Dispatchers.IO) { app.musicApi.playlistTracks(playlist) }
        .also { rememberApiMetadata(it) }
    fun localTracks(ids: List<String>) = app.catalog.localTracks(ids)
    fun localTracksForArtist(artist: Artist): List<YandexTrack> {
        val matched = app.catalog.search(artist.name).artists.filter { candidate ->
            candidate.id == artist.id || (isSyntheticArtistId(artist.id) && normalizeMusicName(candidate.name) == normalizeMusicName(artist.name))
        }
        return app.catalog.localTracks((artist.localTrackIds + matched.flatMap(Artist::localTrackIds)).distinct())
    }
    fun localTracksForAlbum(album: MusicAlbum): List<YandexTrack> {
        val ids = album.localTrackIds + app.catalog.all().asSequence().filter { it.albumId == album.id }.map(ReplacementTrack::id).toList()
        return app.catalog.localTracks(ids.distinct()).sortedWith(compareBy<YandexTrack> { it.albumPosition ?: Int.MAX_VALUE }.thenBy(YandexTrack::id))
    }
    fun localAlbumsFor(artist: Artist) = app.catalog.localAlbumsFor(artist)
    fun localArtistForTrack(id: String) = app.catalog.localArtistForTrack(id)
    fun lyricsUrlForTrack(id: String) = app.catalog.find(id)?.lyricsUrl
    fun hasReplacementForTrack(id: String) = app.catalog.find(id) != null

    suspend fun submitCensorReport(track: YandexTrack, comment: String, sourceUrl: String, wrongReplacement: Boolean): Boolean =
        withContext(Dispatchers.IO) { CensorshipReportService(context).submit(track, comment, sourceUrl, wrongReplacement) }

    private fun loadStringSet(key: String): Set<String> = runCatching {
        val array = JSONArray(prefs.getString(key, "[]"))
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.toSet()
    }.getOrDefault(emptySet())

    private fun loadSearches(): List<String> = runCatching {
        val array = JSONArray(prefs.getString("recent_searches", "[]"))
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.take(20)
    }.getOrDefault(emptyList())

    private fun loadTracks(key: String): List<YandexTrack> = runCatching {
        val array = JSONArray(prefs.getString(key, "[]"))
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            decodeTrackCacheEntry(o)
        }
    }.getOrDefault(emptyList())

    private fun encodeTracks(tracks: List<YandexTrack>): String = JSONArray().also { array -> tracks.forEach { t ->
        array.put(encodeTrackCacheEntry(t))
    } }.toString()
}

/** Account epochs also reject responses from an earlier connection of the same account. */
internal class AccountBrowseCache<K, V>(private val capacity: Int) {
    data class Request(val account: String, val epoch: Long)
    private var account: String? = null
    private var epoch = 0L
    private val entries = java.util.LinkedHashMap<K, V>(capacity, 0.75f, true)

    init { require(capacity > 0) }

    @Synchronized fun reset(account: String) {
        this.account = account
        epoch++
        entries.clear()
    }

    @Synchronized fun capture(account: String): Request {
        if (this.account != account) reset(account)
        return Request(account, epoch)
    }

    @Synchronized fun get(request: Request, key: K): V? = if (isCurrent(request)) entries[key] else null

    @Synchronized fun put(request: Request, key: K, value: V): Boolean {
        if (!isCurrent(request)) return false
        entries[key] = value
        while (entries.size > capacity) entries.remove(entries.keys.first())
        return true
    }

    private fun isCurrent(request: Request): Boolean = request.account == account && request.epoch == epoch
}

internal fun mergeArtistResults(remote: List<Artist>, local: List<Artist>, query: String = ""): List<Artist> {
    val merged = mutableListOf<Artist>()
    for (candidate in remote + local) {
        val name = normalizeMusicName(candidate.name)
        var index = merged.indexOfFirst { it.id == candidate.id }
        if (index < 0 && name.isNotEmpty()) {
            val sameName = merged.indices.filter { normalizeMusicName(merged[it].name) == name }
            val syntheticMatches = sameName.filter { isSyntheticArtistId(merged[it].id) }
            index = if (isSyntheticArtistId(candidate.id)) {
                val knownMatches = sameName.filterNot { isSyntheticArtistId(merged[it].id) }
                // A name with several real IDs is ambiguous; keep a separate local card.
                if (knownMatches.size == 1) knownMatches.single() else syntheticMatches.firstOrNull() ?: -1
            } else syntheticMatches.singleOrNull() ?: -1
        }
        if (index < 0) merged += candidate
        else {
            val existing = merged[index]
            val upgradesIdentity = isSyntheticArtistId(existing.id) && !isSyntheticArtistId(candidate.id)
            val identity = if (upgradesIdentity) candidate else existing
            merged[index] = identity.copy(
                name = identity.name.takeUnless { it.isBlank() || it == "Исполнитель" } ?: candidate.name,
                cover = if (upgradesIdentity) candidate.cover ?: existing.cover else existing.cover ?: candidate.cover,
                localTrackIds = (existing.localTrackIds + candidate.localTrackIds).distinct(),
                isLocal = existing.isLocal || candidate.isLocal,
                genres = (existing.genres + candidate.genres).distinctBy(::normalizeMusicName),
                trackCount = existing.trackCount ?: candidate.trackCount,
                albumCount = existing.albumCount ?: candidate.albumCount
            )
        }
    }
    val needle = normalizeMusicName(query)
    if (needle.isBlank()) return merged
    return merged.withIndex().sortedWith(compareBy<IndexedValue<Artist>> { entry ->
        val artist = entry.value
        when {
            normalizeMusicName(artist.name) != needle -> 2
            !isSyntheticArtistId(artist.id) && artist.localTrackIds.isNotEmpty() -> 0
            else -> 1
        }
    }.thenBy { it.index }).map(IndexedValue<Artist>::value)
}

internal fun encodeArtistCacheEntry(artist: Artist): JSONObject = JSONObject()
    .put("id", artist.id).put("name", artist.name).put("cover", artist.cover)
    .put("localTrackIds", JSONArray(artist.localTrackIds)).put("isLocal", artist.isLocal)
    .put("genres", JSONArray(artist.genres)).put("trackCount", artist.trackCount).put("albumCount", artist.albumCount)

internal fun decodeArtistCacheEntry(value: JSONObject): Artist? {
    val id = value.idString("id") ?: return null
    val localIds = value.optJSONArray("localTrackIds") ?: JSONArray()
    val genres = value.optJSONArray("genres") ?: JSONArray()
    fun count(key: String): Int? = value.optInt(key, -1).takeIf { value.has(key) && !value.isNull(key) && it >= 0 }
    return Artist(id, value.optStringOrNull("name") ?: "Исполнитель", coverUrl(value.optStringOrNull("cover")),
        (0 until localIds.length()).map(localIds::optString).filter(String::isNotBlank).distinct(), value.optBoolean("isLocal"),
        (0 until genres.length()).map(genres::optString).filter { it.isNotBlank() && it != "null" }.distinct(),
        count("trackCount"), count("albumCount"))
}

internal fun encodeTrackCacheEntry(track: YandexTrack): JSONObject = JSONObject()
    .put("id", track.id).put("title", track.title).put("artist", track.artist).put("cover", track.cover)
    .put("duration", track.durationMs).put("artistId", track.artistId).put("albumId", track.albumId).put("isLocal", track.isLocal)
    .put("albumTitle", track.albumTitle).put("albumYear", track.albumYear).put("albumPosition", track.albumPosition)

internal fun decodeTrackCacheEntry(value: JSONObject): YandexTrack? {
    val id = value.idString("id") ?: return null
    return YandexTrack(id, value.optStringOrNull("title") ?: "Трек $id", value.optStringOrNull("artist").orEmpty(),
        coverUrl(value.optStringOrNull("cover")), value.optLong("duration").takeIf { it > 0 }, value.optStringOrNull("artistId"),
        value.optStringOrNull("albumId"), value.optBoolean("isLocal"), value.optStringOrNull("albumTitle"),
        value.optInt("albumYear").takeIf { it > 0 }, value.optInt("albumPosition").takeIf { it > 0 })
}
