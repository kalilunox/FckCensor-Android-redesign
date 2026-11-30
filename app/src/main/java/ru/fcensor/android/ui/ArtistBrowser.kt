package ru.fcensor.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircleFilled
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import ru.fcensor.android.data.AppState
import ru.fcensor.android.model.Artist
import ru.fcensor.android.model.MusicAlbum
import ru.fcensor.android.model.WaveStation
import ru.fcensor.android.model.YandexTrack
import ru.fcensor.android.model.normalizeMusicName
import java.util.Locale

@Composable
internal fun ArtistBrowserScreen(
    state: AppState,
    controller: MediaController,
    artist: Artist,
    onBack: () -> Unit,
    onAlbum: (MusicAlbum) -> Unit
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val localTracks = remember(artist, state.catalogCount, state.catalogLoading, state.catalogRevision) {
        state.localTracksForArtist(artist).distinctBy(YandexTrack::id)
    }
    val localAlbums = remember(artist, state.catalogCount, state.catalogLoading, state.catalogRevision) { state.localAlbumsFor(artist) }
    var details by remember(artist.id) { mutableStateOf<Artist?>(null) }
    var remoteTracks by remember(artist.id) { mutableStateOf(emptyList<YandexTrack>()) }
    var remoteAlbums by remember(artist.id) { mutableStateOf(emptyList<MusicAlbum>()) }
    var nextPage by remember(artist.id) { mutableIntStateOf(0) }
    var moreAlbums by remember(artist.id) { mutableStateOf(false) }
    var loadingArtist by remember(artist.id) { mutableStateOf(false) }
    var loadingAlbums by remember(artist.id) { mutableStateOf(false) }
    var startingWave by remember(artist.id) { mutableStateOf(false) }
    var artistError by remember(artist.id) { mutableStateOf<String?>(null) }
    var albumsError by remember(artist.id) { mutableStateOf<String?>(null) }
    var requestGeneration by remember(artist.id) { mutableLongStateOf(0L) }
    var reload by remember(artist.id) { mutableIntStateOf(0) }
    val remoteId = artist.id.takeIf { it.isNotBlank() && it.all(Char::isDigit) }

    suspend fun loadAlbums() {
        if (remoteId == null || !state.connected || loadingAlbums) return
        val generation = requestGeneration
        val account = state.accountId
        val page = nextPage
        loadingAlbums = true
        albumsError = null
        try {
            val result = withTimeout(15_000) { state.artistAlbums(remoteId, page) }
            if (requestGeneration != generation || state.accountId != account || !state.connected) return
            remoteAlbums = (remoteAlbums + result.first).distinctBy(MusicAlbum::id)
            nextPage = page + 1
            moreAlbums = result.second
        } catch (timeout: TimeoutCancellationException) {
            if (requestGeneration == generation && state.accountId == account && state.connected) {
                albumsError = "Яндекс не ответил вовремя. Можно повторить загрузку альбомов."
                moreAlbums = false
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (requestGeneration == generation && state.accountId == account && state.connected) {
                albumsError = browserError("Не удалось загрузить альбомы из Яндекс Музыки.", error)
                moreAlbums = false
            }
        } finally {
            if (requestGeneration == generation && state.accountId == account) loadingAlbums = false
        }
    }

    LaunchedEffect(artist.id, state.accountId, state.connected, reload) {
        val generation = ++requestGeneration
        val account = state.accountId
        details = null
        remoteTracks = emptyList()
        remoteAlbums = emptyList()
        nextPage = 0
        moreAlbums = false
        artistError = null
        albumsError = null
        loadingArtist = false
        loadingAlbums = false
        if (remoteId == null || !state.connected) return@LaunchedEffect

        coroutineScope {
            launch {
                loadingArtist = true
                try {
                    val result = withTimeout(15_000) { state.artistDetails(remoteId) }
                    ensureActive()
                    if (requestGeneration != generation || state.accountId != account || !state.connected) return@launch
                    details = result.first
                    remoteTracks = result.second.distinctBy(YandexTrack::id)
                } catch (timeout: TimeoutCancellationException) {
                    if (requestGeneration == generation && state.accountId == account && state.connected) {
                        artistError = "Яндекс не ответил вовремя. Песни из базы замен остаются доступны."
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    if (requestGeneration == generation && state.accountId == account && state.connected) {
                        artistError = browserError("Не удалось загрузить страницу из Яндекс Музыки.", error)
                    }
                } finally {
                    if (requestGeneration == generation && state.accountId == account) loadingArtist = false
                }
            }
            launch { loadAlbums() }
        }
    }

    val localIds = remember(localTracks) { localTracks.mapTo(hashSetOf(), YandexTrack::id) }
    val popularTracks = remember(remoteTracks, localIds) { remoteTracks.filterNot { it.id in localIds } }
    val visibleAlbums = remember(remoteAlbums, localAlbums) {
        mergeBrowserAlbums(remoteAlbums, localAlbums)
            .sortedWith(compareByDescending<MusicAlbum> { it.year ?: 0 }
                .thenBy { it.title.lowercase(Locale.ROOT) }.thenBy(MusicAlbum::id))
    }
    val albumRows = remember(visibleAlbums) { visibleAlbums.chunked(2) }
    val name = details?.name ?: artist.name
    val cover = details?.cover ?: artist.cover ?: localTracks.firstOrNull { it.cover != null }?.cover

    Column(Modifier.fillMaxSize().background(Screen)) {
        BrowserNavigationBar(artist.name, onBack)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "artist-header") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Artwork(cover, Modifier.size(230.dp).clip(RoundedCornerShape(18.dp)), artistPlaceholder = true)
                    }
                    Text(name, color = Color.White, fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
                    if (remoteId != null && state.connected) {
                        Button(
                            onClick = {
                                scope.launch {
                                    startingWave = true
                                    try { state.startWave(WaveStation("artist:$remoteId", "Волна по артисту · $name", "artist"), controller) }
                                    finally { startingWave = false }
                                }
                            },
                            enabled = !startingWave,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.White)
                        ) {
                            if (startingWave) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                            else Icon(Icons.Default.Waves, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Волна по исполнителю", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            if (localTracks.isNotEmpty()) {
                item(key = "local-tracks-title") {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        BrowserSectionTitle("Из базы замен", Modifier.weight(1f))
                        IconButton(onClick = { state.startQueue(localTracks, 0, controller) }) {
                            Icon(Icons.Default.PlayCircleFilled, "Слушать песни из базы замен", tint = Accent, modifier = Modifier.size(32.dp))
                        }
                    }
                }
                items(localTracks, key = { "local-track-${it.id}" }) { track ->
                    TrackRow(state, track, onClick = { state.startQueue(localTracks, localTracks.indexOf(track), controller) }, onArtist = {})
                }
            }
            if (popularTracks.isNotEmpty()) {
                item(key = "popular-title") { BrowserSectionTitle("Популярные треки", Modifier.padding(top = 8.dp)) }
                items(popularTracks, key = { "popular-track-${it.id}" }) { track ->
                    TrackRow(state, track, onClick = { state.startQueue(popularTracks, popularTracks.indexOf(track), controller) }, onArtist = {})
                }
            }
            if (loadingArtist) item(key = "loading-artist") { BrowserLoading("Загружаем страницу исполнителя") }
            artistError?.let { error ->
                item(key = "artist-error") { BrowserError(error, "Повторить загрузку страницы") { reload++ } }
            }
            if (visibleAlbums.isNotEmpty() || loadingAlbums || moreAlbums || albumsError != null) {
                item(key = "albums-title") { BrowserSectionTitle("Альбомы и синглы", Modifier.padding(top = 8.dp)) }
                items(albumRows, key = { row -> "album-row-" + row.joinToString(":", transform = MusicAlbum::id) }) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        row.forEach { album -> AlbumBrowserTile(album, Modifier.weight(1f), onClick = { onAlbum(album) }) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (loadingAlbums) item(key = "loading-albums") { BrowserLoading("Загружаем альбомы") }
                albumsError?.let { error ->
                    item(key = "albums-error") { BrowserError(error, "Повторить загрузку альбомов") { scope.launch { loadAlbums() } } }
                }
                if (moreAlbums && !loadingAlbums && albumsError == null) item(key = "more-albums") {
                    TextButton(onClick = { scope.launch { loadAlbums() } }, modifier = Modifier.fillMaxWidth()) { Text("Ещё альбомы", color = Accent) }
                }
            }
            if (localTracks.isEmpty() && popularTracks.isEmpty() && !loadingArtist) {
                item(key = "empty-artist") {
                    Text(
                        when {
                            state.catalogLoading -> "Загружаем базу замен…"
                            !state.connected && remoteId != null -> "В базе пока нет песен этого исполнителя. Подключи Яндекс Музыку, чтобы открыть его каталог."
                            else -> "У этого исполнителя пока нет доступных песен."
                        }, color = Muted, fontSize = 14.sp
                    )
                }
            }
        }
    }
}

@Composable
internal fun AlbumBrowserScreen(
    state: AppState,
    controller: MediaController,
    album: MusicAlbum,
    onBack: () -> Unit,
    onArtist: (Artist) -> Unit
) {
    val listState = rememberLazyListState()
    val localTracks = remember(album, state.catalogCount, state.catalogLoading, state.catalogRevision) { state.localTracksForAlbum(album).distinctBy(YandexTrack::id) }
    var loadedAlbum by remember(album.id) { mutableStateOf<MusicAlbum?>(null) }
    var remoteTracks by remember(album.id) { mutableStateOf(emptyList<YandexTrack>()) }
    var loading by remember(album.id) { mutableStateOf(false) }
    var error by remember(album.id) { mutableStateOf<String?>(null) }
    var requestGeneration by remember(album.id) { mutableLongStateOf(0) }
    var reload by remember(album.id) { mutableIntStateOf(0) }

    LaunchedEffect(album.id, state.accountId, state.connected, reload) {
        val generation = ++requestGeneration
        val account = state.accountId
        loadedAlbum = null
        remoteTracks = emptyList()
        error = null
        loading = false
        if (!state.connected || album.id.isBlank() || !album.id.all(Char::isDigit)) return@LaunchedEffect
        loading = true
        try {
            val result = withTimeout(15_000) { state.albumTracks(album.id) }
            ensureActive()
            if (requestGeneration != generation || state.accountId != account || !state.connected) return@LaunchedEffect
            loadedAlbum = result.first
            remoteTracks = result.second.distinctBy(YandexTrack::id)
        } catch (timeout: TimeoutCancellationException) {
            if (requestGeneration == generation && state.accountId == account && state.connected) {
                error = "Яндекс не ответил вовремя. Песни из базы замен остаются доступны."
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (requestGeneration == generation && state.accountId == account && state.connected) {
                error = browserError("Не удалось загрузить альбом из Яндекс Музыки.", failure)
            }
        } finally {
            if (requestGeneration == generation && state.accountId == account) loading = false
        }
    }

    val initialWithLocalMetadata = remember(album, localTracks) {
        val localMetadata = localTracks.firstOrNull()?.let { first ->
            MusicAlbum(
                id = album.id,
                title = localTracks.firstNotNullOfOrNull(YandexTrack::albumTitle).orEmpty(),
                artist = first.artist,
                artistId = first.artistId,
                cover = localTracks.firstNotNullOfOrNull(YandexTrack::cover),
                year = localTracks.firstNotNullOfOrNull(YandexTrack::albumYear),
                localTrackIds = localTracks.map(YandexTrack::id),
                isLocal = true
            )
        }
        mergeBrowserAlbum(album, localMetadata)
    }
    val actualAlbum = remember(loadedAlbum, initialWithLocalMetadata) {
        mergeBrowserAlbum(loadedAlbum ?: initialWithLocalMetadata, initialWithLocalMetadata)
    }
    val localIds = remember(localTracks) { localTracks.mapTo(hashSetOf(), YandexTrack::id) }
    val visibleRemoteTracks = remember(remoteTracks, localIds) { remoteTracks.filterNot { it.id in localIds } }
    val queue = remember(remoteTracks, localTracks) { albumPlaybackQueue(remoteTracks, localTracks) }
    val cover = actualAlbum.cover ?: localTracks.firstOrNull { it.cover != null }?.cover
    val artistName = actualAlbum.artist.ifBlank { localTracks.firstOrNull()?.artist.orEmpty() }
    val artistReference = remember(actualAlbum, localTracks, artistName) {
        artistName.takeIf(String::isNotBlank)?.let { name ->
            Artist(actualAlbum.artistId ?: localTracks.firstOrNull()?.artistId ?: "local:${normalizeMusicName(name)}", name,
                cover = cover, localTrackIds = localTracks.map(YandexTrack::id), isLocal = localTracks.isNotEmpty())
        }
    }

    Column(Modifier.fillMaxSize().background(Screen)) {
        BrowserNavigationBar("Альбом", onBack)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "album-header") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Artwork(cover, Modifier.size(250.dp).clip(RoundedCornerShape(18.dp)))
                    }
                    Text(actualAlbum.title, color = Color.White, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
                    if (artistReference != null) Text(artistName,
                        Modifier.fillMaxWidth().clickable { onArtist(artistReference) }.padding(vertical = 2.dp),
                        color = Muted, fontSize = 17.sp)
                    actualAlbum.year?.let { Text(it.toString(), color = Muted, fontSize = 14.sp) }
                    if (queue.isNotEmpty()) {
                        Button(onClick = { state.startQueue(queue, 0, controller) }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.White)) {
                            Icon(Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Слушать альбом", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            if (loading) item(key = "loading-album") { BrowserLoading("Загружаем альбом") }
            if (localTracks.isNotEmpty()) {
                item(key = "local-title") { BrowserSectionTitle("Из базы замен", Modifier.padding(top = 8.dp)) }
                items(localTracks, key = { "local-track-${it.id}" }) { track ->
                    TrackRow(state, track, onClick = { state.startQueue(queue, queue.indexOfFirst { it.id == track.id }, controller) }, onArtist = onArtist)
                }
            }
            if (visibleRemoteTracks.isNotEmpty()) {
                if (localTracks.isNotEmpty()) item(key = "remote-title") { BrowserSectionTitle("Треки альбома", Modifier.padding(top = 8.dp)) }
                items(visibleRemoteTracks, key = { "remote-track-${it.id}" }) { track ->
                    TrackRow(state, track, onClick = { state.startQueue(queue, queue.indexOfFirst { it.id == track.id }, controller) }, onArtist = onArtist)
                }
            }
            error?.let { failure -> item(key = "album-error") { BrowserError(failure, "Повторить загрузку альбома") { reload++ } } }
            if (queue.isEmpty() && !loading) item(key = "empty-album") {
                Text(when {
                    state.catalogLoading -> "Загружаем базу замен…"
                    !state.connected -> "Для этого альбома пока нет песен в базе замен. Подключи Яндекс Музыку, чтобы загрузить треки."
                    else -> "В этом альбоме пока нет доступных песен."
                }, color = Muted, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun BrowserNavigationBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад", tint = Accent) }
        Text(title, Modifier.weight(1f), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onBack) { Text("Готово", color = Accent) }
    }
}

@Composable
private fun BrowserSectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun AlbumBrowserTile(album: MusicAlbum, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Artwork(album.cover, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)))
        Text(album.title, color = Color.White, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(album.year?.toString() ?: album.artist, color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BrowserLoading(label: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Accent, strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(label, color = Muted, fontSize = 13.sp)
    }
}

@Composable
private fun BrowserError(message: String, retryLabel: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(message, color = Muted, fontSize = 13.sp)
        TextButton(onClick = onRetry) { Text(retryLabel, color = Accent) }
    }
}

private fun browserError(fallback: String, error: Exception): String =
    error.message?.trim()?.takeIf(String::isNotBlank)?.let { "$fallback $it" } ?: fallback

/** Remote metadata stays primary; restored fields and track IDs fill incomplete server records. */
internal fun mergeBrowserAlbum(primary: MusicAlbum, fallback: MusicAlbum?): MusicAlbum {
    if (fallback == null || primary.id != fallback.id) return primary
    fun meaningfulTitle(value: String): String? = value.trim().takeIf {
        it.isNotEmpty() && !it.equals("Альбом", ignoreCase = true)
    }
    return primary.copy(
        title = meaningfulTitle(primary.title) ?: meaningfulTitle(fallback.title) ?: primary.title.ifBlank { "Альбом" },
        artist = primary.artist.takeIf(String::isNotBlank) ?: fallback.artist,
        artistId = primary.artistId?.takeIf(String::isNotBlank) ?: fallback.artistId,
        cover = primary.cover?.takeIf(String::isNotBlank) ?: fallback.cover,
        year = primary.year?.takeIf { it > 0 } ?: fallback.year?.takeIf { it > 0 },
        localTrackIds = (primary.localTrackIds + fallback.localTrackIds).distinct(),
        isLocal = primary.isLocal || fallback.isLocal
    )
}

internal fun mergeBrowserAlbums(remote: List<MusicAlbum>, local: List<MusicAlbum>): List<MusicAlbum> {
    val merged = linkedMapOf<String, MusicAlbum>()
    for (album in remote + local) {
        merged[album.id] = merged[album.id]?.let { mergeBrowserAlbum(it, album) } ?: album
    }
    return merged.values.toList()
}

/** Keeps restored album tracks in the play-all queue and inserts them by known album position. */
private fun albumPlaybackQueue(remote: List<YandexTrack>, local: List<YandexTrack>): List<YandexTrack> {
    if (remote.isEmpty()) return local.sortedWith(compareBy<YandexTrack> { it.albumPosition ?: Int.MAX_VALUE }.thenBy(YandexTrack::id))
    val localById = local.associateBy(YandexTrack::id)
    val ordered = remote.mapIndexed { index, track ->
        val restored = localById[track.id]
        (track.albumPosition ?: restored?.albumPosition ?: index + 1) to track
    }.toMutableList()
    val seen = remote.mapTo(hashSetOf(), YandexTrack::id)
    local.filterNot { it.id in seen }.forEach { ordered += (it.albumPosition ?: Int.MAX_VALUE) to it }
    return ordered.sortedBy { it.first }.map { it.second }.distinctBy(YandexTrack::id)
}
