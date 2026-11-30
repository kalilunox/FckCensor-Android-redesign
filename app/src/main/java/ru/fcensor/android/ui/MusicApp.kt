package ru.fcensor.android.ui

import android.net.Uri
import android.graphics.Bitmap
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.fcensor.android.FckCensorApplication
import ru.fcensor.android.data.AppState
import ru.fcensor.android.lyrics.LyricsDocument
import ru.fcensor.android.lyrics.LyricsLine
import ru.fcensor.android.lyrics.LyricsService
import ru.fcensor.android.model.*
import kotlin.math.roundToInt
import java.util.UUID

internal val Screen = Color.Black
internal val Panel = Color(0xFF18181B)
internal val Muted = Color(0xFFA7A7AE)
internal val Accent = Color(0xFFFF453A)

private sealed class BrowserPage(val key: String = UUID.randomUUID().toString()) {
    class ArtistPage(val artist: Artist) : BrowserPage()
    class AlbumPage(val album: MusicAlbum) : BrowserPage()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicApp(controller: MediaController) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Accent, onPrimary = Color.White, secondary = Color(0xFFFF6961),
        primaryContainer = Color(0xFF431A1D), onPrimaryContainer = Color(0xFFFFDAD6),
        secondaryContainer = Color(0xFF3A181B), onSecondaryContainer = Color.White,
        background = Screen, surface = Panel, onBackground = Color(0xFFF5F3FA),
        surfaceVariant = Color(0xFF27272A), onSurface = Color(0xFFF5F3FA), onSurfaceVariant = Muted,
        outline = Color(0xFF4A4A50), outlineVariant = Color(0xFF303035)
    )) {
        Surface(Modifier.fillMaxSize(), color = Screen, contentColor = MaterialTheme.colorScheme.onSurface) {
            CompositionLocalProvider(LocalPlaybackController provides controller) { MusicContent(controller) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicContent(controller: MediaController) {
    val context = LocalContext.current
    val state = remember { FckCensorApplication.instance.appState }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var tab by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf(false) }
    val presentation = rememberPlayerPresentation(expanded)
    val fullPresentationVisible = expanded || presentation.fullVisible
    var showSettings by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    val browserPages = remember { mutableStateListOf<BrowserPage>() }
    val browserState = rememberSaveableStateHolder()
    val page = browserPages.lastOrNull()
    fun openArtist(artist: Artist) {
        if ((browserPages.lastOrNull() as? BrowserPage.ArtistPage)?.artist?.id != artist.id) browserPages += BrowserPage.ArtistPage(artist)
    }
    fun openAlbum(album: MusicAlbum) { browserPages += BrowserPage.AlbumPage(album) }
    fun closePage() {
        if (browserPages.isNotEmpty()) browserState.removeState(browserPages.removeAt(browserPages.lastIndex).key)
    }
    fun closeBrowser() { browserPages.forEach { browserState.removeState(it.key) }; browserPages.clear() }
    var query by remember { mutableStateOf("") }
    val playback = rememberPlaybackSnapshot(controller)
    var pendingDownload by remember { mutableStateOf<YandexTrack?>(null) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pendingDownload?.let { track ->
            state.downloadOffline(track)
            if (!granted) state.message = "Загрузка начнётся, но Android может скрыть уведомление о её ходе."
        }
        pendingDownload = null
    }
    val requestDownload: (YandexTrack) -> Unit = { track ->
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingDownload = track
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else state.downloadOffline(track)
    }
    val current = playback.item
    val currentQueued = state.queue.getOrNull(playback.currentKey?.index ?: -1)
    val currentTrack = currentQueued?.let { state.displayTrack(it.track, it.version) }
        ?: current?.toTrack()?.let { state.displayTrack(it) }

    LaunchedEffect(Unit) { state.initialize() }
    LaunchedEffect(current) { if (current == null) expanded = false }
    LaunchedEffect(state.connected) {
        while (state.connected) {
            delay(5 * 60 * 1000L)
            state.refreshAccount(false)
        }
    }
    LaunchedEffect(query, state.connected, state.accountId) {
        if (query.trim().length < 2) state.search("")
        else { delay(250); state.search(query) }
    }
    BackHandler(expanded || browserPages.isNotEmpty()) {
        if (expanded) expanded = false else closePage()
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { presentation.rootBounds = it.boundsInRoot() }) {
        Scaffold(modifier = Modifier.blockCoveredPlayerInput(fullPresentationVisible)
            .then(if (fullPresentationVisible) Modifier.clearAndSetSemantics { } else Modifier), containerColor = Screen, bottomBar = {
            NavigationBar(containerColor = Color(0xFF111113), tonalElevation = 0.dp) {
                val navColors = NavigationBarItemDefaults.colors(selectedIconColor = Color.White, selectedTextColor = Color.White,
                    unselectedIconColor = Muted, unselectedTextColor = Muted, indicatorColor = Color.Transparent)
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0; closeBrowser() }, icon = { Icon(Icons.Default.GraphicEq, null) }, label = { Text("Волна") }, colors = navColors)
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1; closeBrowser() }, icon = { Icon(Icons.Default.LibraryMusic, null) }, label = { Text("Коллекция") }, colors = navColors)
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2; closeBrowser() }, icon = { Icon(Icons.Default.Search, null) }, label = { Text("Поиск") }, colors = navColors)
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (page == null) Header(title = listOf("Моя волна", "Коллекция", "Поиск")[tab], onQueue = { showQueue = true }, onSettings = { showSettings = true })
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (page != null) key(page.key) {
                        browserState.SaveableStateProvider(page.key) {
                            when (page) {
                                is BrowserPage.AlbumPage -> AlbumBrowserScreen(state, controller, page.album, onBack = { closePage() }, onArtist = { openArtist(it) })
                                is BrowserPage.ArtistPage -> ArtistBrowserScreen(state, controller, page.artist, onBack = { closePage() }, onAlbum = { openAlbum(it) })
                            }
                        }
                    } else browserState.SaveableStateProvider("tab:$tab") {
                        when (tab) {
                            0 -> WaveScreen(state, controller, playback.showPause && state.waveStation != null, onSettings = { showSettings = true }, onOpenArtist = { openArtist(it) })
                            1 -> CollectionScreen(state, controller, onOpenArtist = { openArtist(it) })
                            else -> SearchScreen(state, controller, query, { query = it }, onOpenArtist = { openArtist(it) })
                        }
                    }
                }
                if (current != null) {
                    if (!fullPresentationVisible) {
                        PlaybackStatusBanner(controller, Modifier.padding(horizontal = 10.dp))
                        WaveNoticeBanner(state, Modifier.padding(horizontal = 10.dp))
                    }
                    Box(Modifier.alpha(if (fullPresentationVisible) 0f else 1f)) {
                        MiniPlayer(state, controller, currentTrack, playback, presentation, onExpand = { expanded = true })
                    }
                }
            }
        }

        if (fullPresentationVisible) {
            FullPlayer(state, controller, currentTrack, playback, presentation, onClose = { expanded = false }, onQueue = { showQueue = true }, onDownload = requestDownload, onArtist = { track ->
                scope.launch {
                    state.localArtistForTrack(track.id)?.let { openArtist(it); expanded = false; return@launch }
                    runCatching {
                        val id = withContext(Dispatchers.IO) { FckCensorApplication.instance.musicApi.artistReference(track.id, track.artistId) }
                        openArtist(Artist(id, track.artist))
                        expanded = false
                    }.onFailure { state.message = it.message }
                }
            })
        }
        SharedPlayerArtwork(presentation, currentTrack?.cover)
    }

    if (showSettings) SettingsDialog(state, onDismiss = { showSettings = false })
    if (showQueue) QueueEditorSheet(state, controller, onDismiss = { showQueue = false })

    state.message?.let { message ->
        AlertDialog(onDismissRequest = { state.message = null }, title = { Text("F_ckCensor") }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { state.message = null }) { Text("Понятно") } })
    }
}

@Composable
private fun Header(title: String, onQueue: () -> Unit, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 22.dp, top = 14.dp, end = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
        }
        IconButton(onClick = onQueue) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Очередь", tint = Color.White) }
        IconButton(onClick = onSettings) { Icon(Icons.Default.AccountCircle, "Аккаунт и настройки", tint = Color.White) }
    }
}

@Composable
private fun WaveScreen(state: AppState, controller: MediaController, wavePlaying: Boolean, onSettings: () -> Unit, onOpenArtist: (Artist) -> Unit) {
    val scope = rememberCoroutineScope()
    var mood by remember { mutableStateOf("all") }
    val moodOptions = listOf("all" to "Любое", "active" to "Бодрое", "fun" to "Весёлое", "calm" to "Спокойное", "sad" to "Грустное")
    val activities = remember(state.stations) {
        state.stations.filter(WaveStation::isActivity).distinctBy { it.title.trim().lowercase().replace(Regex("\\s+"), " ") }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        WaveHero(state.waveStation?.title ?: "Моя волна", wavePlaying, state.loading, onPlay = { scope.launch {
                    if (!state.connected) onSettings()
                    else if (state.waveStation != null && controller.currentMediaItem != null) togglePlayback(controller)
                    else {
                        runCatching { state.applyWaveSettings(mood) }.onFailure { state.message = it.message }
                        state.startWave(WaveStation.personal, controller)
                    }
                } })

        Text("Под настроение", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            moodOptions.forEach { (key, label) -> FilterChip(selected = mood == key, onClick = { mood = key }, label = { Text(label) }) }
        }

        if (!state.connected) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Подключи Яндекс Музыку", fontWeight = FontWeight.SemiBold)
                    Text("Токен нужен для поиска, волны и личной коллекции. Он хранится только на этом устройстве.", color = Muted, fontSize = 13.sp)
                    TextButton(onClick = onSettings) { Text("Подключить аккаунт") }
                }
            }
        } else {
            if (activities.isNotEmpty()) {
                Text("Для твоих дел", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    activities.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { station ->
                                Card(onClick = { scope.launch { state.startWave(station, controller) } },
                                    colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp), modifier = Modifier.weight(1f).height(86.dp)) {
                                    Row(Modifier.fillMaxSize().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.AutoAwesome, null, tint = Accent)
                                        Spacer(Modifier.width(10.dp))
                                        Text(station.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            val moods = state.stations.filter { it.isMood && !it.isActivity }
            if (moods.isNotEmpty()) {
                Text("Другие сценарии", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                moods.forEach { station ->
                    TextButton(onClick = { scope.launch { state.startWave(station, controller) } }) {
                        Icon(Icons.Default.Waves, null); Spacer(Modifier.width(8.dp)); Text(station.title)
                    }
                }
            }
            Card(onClick = { if (state.liked.isNotEmpty()) state.startQueue(state.liked, 0, controller) }, colors = CardDefaults.cardColors(containerColor = Panel),
                shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF6E83), modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(14.dp)); Column(Modifier.weight(1f)) { Text("Мне нравится", fontWeight = FontWeight.SemiBold); Text("${state.liked.size} треков", color = Muted, fontSize = 12.sp) }
                    Icon(Icons.Default.ChevronRight, null, tint = Muted)
                }
            }
        }
        Text("Замены проверяются автоматически. Оригинальная версия доступна в меню трека.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 18.dp))
    }
}

@Composable
private fun CollectionScreen(state: AppState, controller: MediaController, onOpenArtist: (Artist) -> Unit) {
    val scope = rememberCoroutineScope()
    var showHistory by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    val tracks = if (showHistory) state.history() else state.liked
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !showHistory && !showDownloads, onClick = { showHistory = false; showDownloads = false }, label = { Text("Мне нравится") })
            FilterChip(selected = showHistory, onClick = { showHistory = true; showDownloads = false }, label = { Text("История") })
            FilterChip(selected = showDownloads, onClick = { showDownloads = true; showHistory = false }, label = { Text("Загрузки") })
        }
        when {
            showDownloads -> OfflineDownloadsScreen(state, controller)
            !state.connected && !showHistory -> EmptyState(Icons.Default.AccountCircle, "Подключи аккаунт", "После подключения здесь появятся лайки и плейлисты.")
            tracks.isEmpty() && (showHistory || state.playlists.isEmpty()) -> EmptyState(if (showHistory) Icons.Default.History else Icons.Default.FavoriteBorder,
                if (showHistory) "История пока пуста" else "Пока нет треков", "Найди песню или включи волну.")
            else -> LazyColumn(contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 20.dp)) {
                items(tracks, key = { (if (showHistory) "history-" else "like-") + it.id }) { track ->
                    TrackRow(state, track, onClick = { state.startQueue(tracks, tracks.indexOf(track), controller) }, onArtist = onOpenArtist)
                }
                if (!showHistory && state.playlists.isNotEmpty()) {
                    item { Text("Плейлисты", Modifier.padding(start = 6.dp, top = 20.dp, bottom = 8.dp), fontSize = 18.sp, fontWeight = FontWeight.SemiBold) }
                    items(state.playlists, key = { it.id }) { playlist ->
                        Row(Modifier.fillMaxWidth().clickable {
                            scope.launch {
                                runCatching { state.playlistTracks(playlist) }.onSuccess { state.startQueue(it, 0, controller) }
                                    .onFailure { state.message = it.message }
                            }
                        }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Artwork(playlist.cover, Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)))
                            Spacer(Modifier.width(12.dp)); Column { Text(playlist.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("${playlist.count} треков", color = Muted, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(state: AppState, controller: MediaController, query: String, onQuery: (String) -> Unit, onOpenArtist: (Artist) -> Unit) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var allArtists by rememberSaveable(query) { mutableStateOf(false) }
    val localTracks = state.results.filter(YandexTrack::isLocal)
    val remoteTracks = state.results.filterNot(YandexTrack::isLocal)
    Column(Modifier.fillMaxSize()) {
        TextField(value = query, onValueChange = onQuery, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            placeholder = { Text("Трек или исполнитель", maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = true, shape = RoundedCornerShape(14.dp),
            colors = TextFieldDefaults.colors(focusedContainerColor = Color.White.copy(alpha = .08f), unfocusedContainerColor = Color.White.copy(alpha = .08f),
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard?.hide()
                if (query.trim().length >= 2) { state.rememberSearch(query); scope.launch { state.search(query) } }
            }),
            leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, "Очистить") }
            })
        if (query.trim().length < 2) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, top = 8.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Недавно искали", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                if (state.recentSearches.isNotEmpty()) TextButton(onClick = state::clearSearches) { Text("Очистить") }
            }
            LazyColumn {
                item { Text("Ищи музыку в Яндексе и базе замен. Здесь находятся и песни, удалённые из каталога Яндекса.",
                    Modifier.padding(horizontal = 20.dp, vertical = 14.dp), color = Muted, fontSize = 14.sp) }
                items(state.recentSearches) { recent ->
                    Row(Modifier.fillMaxWidth().clickable { onQuery(recent) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.History, null, tint = Muted); Spacer(Modifier.width(12.dp)); Text(recent, Modifier.weight(1f))
                        IconButton(onClick = { state.removeSearch(recent) }) { Icon(Icons.Default.Close, "Убрать", tint = Muted) }
                    }
                }
            }
        } else {
            if (state.searching) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
                Text(if (state.catalogLoading) "Подготавливаем базу песен…" else if (state.results.isNotEmpty() || state.artists.isNotEmpty()) "Дополняем результаты из Яндекса…" else "Ищем песни и исполнителей…",
                    color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
                state.searchNotice?.let { notice -> item {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Text(notice, color = Muted, fontSize = 12.sp)
                        if (!state.searching && state.connected) TextButton(onClick = { scope.launch { state.search(query) } }) { Text("Повторить поиск в Яндексе") }
                    }
                } }
                if (state.artists.isNotEmpty()) {
                    item { SearchSectionTitle("Исполнители") }
                    items(if (allArtists) state.artists else state.artists.take(3), key = { "artist-" + it.id }) { artist ->
                        Row(Modifier.fillMaxWidth().clickable {
                            state.rememberSearch(query)
                            keyboard?.hide()
                            onOpenArtist(artist)
                        }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Artwork(artist.cover, Modifier.size(64.dp).clip(CircleShape), artistPlaceholder = true)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(artist.name, color = Color.White, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(artistSearchSubtitle(artist), color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = Muted, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (state.artists.size > 3) item {
                        TextButton(onClick = { allArtists = !allArtists }, modifier = Modifier.padding(start = 12.dp)) {
                            Text(if (allArtists) "Свернуть исполнителей" else "Все исполнители (${state.artists.size})")
                            Icon(if (allArtists) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(18.dp))
                        }
                    }
                }
                if (localTracks.isNotEmpty()) {
                    item { SearchSectionTitle("Из базы замен") }
                    items(localTracks, key = { "local-" + it.id }) { track ->
                        Box(Modifier.padding(horizontal = 14.dp)) {
                            TrackRow(state, track, onClick = { keyboard?.hide(); state.rememberSearch(query); state.startQueue(localTracks, localTracks.indexOf(track), controller) }, onArtist = onOpenArtist)
                        }
                    }
                }
                if (remoteTracks.isNotEmpty()) {
                    item { SearchSectionTitle("Треки") }
                    items(remoteTracks, key = { "track-" + it.id }) { track ->
                        Box(Modifier.padding(horizontal = 14.dp)) {
                        TrackRow(state, track, onClick = {
                            keyboard?.hide()
                            state.rememberSearch(query)
                            state.startQueue(remoteTracks, remoteTracks.indexOf(track), controller)
                        }, onArtist = onOpenArtist)
                        }
                    }
                }
                if (state.artists.isEmpty() && state.results.isEmpty() && !state.searching) item { EmptyState(Icons.Default.SearchOff, "Ничего не найдено", "Попробуй изменить запрос.") }
            }
        }
    }
}

@Composable
private fun SearchSectionTitle(title: String) {
    Text(title, Modifier.padding(start = 20.dp, top = 20.dp, bottom = 10.dp), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
}

private fun artistSearchSubtitle(artist: Artist): String {
    val facts = mutableListOf<String>()
    if (artist.localTrackIds.isNotEmpty()) facts += "База замен · ${artist.localTrackIds.size} ${musicCount(artist.localTrackIds.size, "песня", "песни", "песен") }"
    else facts += "Исполнитель"
    if (artist.genres.isNotEmpty()) facts += artist.genres.take(2).joinToString(", ") { genreTitle(it) }
    artist.albumCount?.takeIf { it > 0 }?.let { facts += "$it ${musicCount(it, "альбом", "альбома", "альбомов")}" }
        ?: artist.trackCount?.takeIf { it > 0 }?.let { facts += "$it ${musicCount(it, "трек", "трека", "треков")}" }
    return facts.joinToString(" · ")
}

private fun genreTitle(value: String): String = when (value.lowercase()) {
    "russianrap", "rusrap" -> "Русский рэп"
    "rap", "hiphop" -> "Хип-хоп"
    "pop" -> "Поп"
    "russianpop" -> "Русский поп"
    "rock" -> "Рок"
    "rusrock", "russianrock" -> "Русский рок"
    "electronics", "electronic" -> "Электроника"
    "dance" -> "Танцевальная"
    "alternative" -> "Альтернатива"
    "indie" -> "Инди"
    "metal" -> "Метал"
    "classical" -> "Классика"
    "jazz" -> "Джаз"
    "blues" -> "Блюз"
    "rnb", "r-n-b" -> "R&B"
    else -> value.replace('-', ' ')
}

private fun musicCount(count: Int, one: String, few: String, many: String): String = when {
    count % 100 in 11..14 -> many
    count % 10 == 1 -> one
    count % 10 in 2..4 -> few
    else -> many
}

@Composable
internal fun TrackRow(state: AppState, track: YandexTrack, onClick: () -> Unit, onArtist: (Artist) -> Unit) {
    val scope = rememberCoroutineScope()
    val queueController = LocalPlaybackController.current
    var showQueueMenu by remember(track.id) { mutableStateOf(false) }
    val liked = state.liked.any { it.id == track.id }
    val replacement = if (state.versionFor(track.id) == TrackVersionChoice.ORIGINAL) null else FckCensorApplication.instance.catalog.find(track.id)
    val display = state.displayTrack(track)
    val title = display.title
    val artist = display.displayArtist
    LaunchedEffect(track.id, state.connected, state.accountId, state.catalogRevision) { state.requestTrackMetadata(listOf(track)) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(display.cover, Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)))
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Color.White, fontSize = 15.sp, lineHeight = 20.sp, maxLines = if (track.isLocal) 2 else 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 12.sp, lineHeight = 16.sp,
                modifier = Modifier.clickable(enabled = display.artistId != null || track.isLocal) {
                    onArtist(state.localArtistForTrack(track.id) ?: Artist(display.artistId ?: "local:${normalizeMusicName(artist)}", artist, display.cover))
                })
            if (track.isLocal) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Default.AutoAwesome, null, tint = Accent, modifier = Modifier.size(11.dp))
                Text("Из базы замен", color = Accent, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
        if (!track.isLocal && replacement != null) Icon(Icons.Default.AutoAwesome, "Без цензуры", tint = Accent, modifier = Modifier.size(15.dp))
        if (track.id in state.disliked) Icon(Icons.Default.ThumbDown, null, tint = Muted, modifier = Modifier.size(16.dp))
        IconButton(onClick = { scope.launch { state.toggleReaction(track, false) } }) {
            Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Нравится", tint = if (liked) Accent else Muted)
        }
        if (queueController != null) Box {
            IconButton(onClick = { showQueueMenu = true }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.MoreVert, "Добавить в очередь: $title", tint = Muted)
            }
            DropdownMenu(expanded = showQueueMenu, onDismissRequest = { showQueueMenu = false }) {
                DropdownMenuItem(text = { Text("Воспроизвести следующим") }, onClick = {
                    showQueueMenu = false; state.enqueueNext(track, queueController)
                })
                DropdownMenuItem(text = { Text("Добавить в конец очереди") }, onClick = {
                    showQueueMenu = false; state.enqueueLast(track, queueController)
                })
            }
        }
    }
}

@Composable
private fun MiniPlayer(state: AppState, controller: MediaController, track: YandexTrack?, playback: PlaybackSnapshot, presentation: PlayerPresentationState,
                       onExpand: () -> Unit) {
    if (track == null) return
    val fraction = (playback.positionMs.toFloat() / playback.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    Card(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp).shadow(10.dp, RoundedCornerShape(18.dp)),
        shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF222225))) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(onClick = onExpand).padding(horizontal = 8.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                TrackCarousel(
                    currentKey = playback.currentKey ?: track.id,
                    previousKey = playback.previousKey, nextKey = playback.nextKey,
                    gestureResetKey = listOf(playback.playWhenReady, playback.timelineRevision, playback.shuffle, playback.repeatMode),
                    enabled = !presentation.fullVisible,
                    reduceMotion = presentation.reduceMotion,
                    modifier = Modifier.weight(1f).height(64.dp),
                    onPrevious = { seekToNeighbor(controller, playback.currentKey, playback.previousKey, -1) },
                    onNext = { seekToNeighbor(controller, playback.currentKey, playback.nextKey, 1) }
                ) { relative ->
                    val displayed = carouselTrack(state, controller, playback, relative) ?: track
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(displayed.cover, Modifier.size(48.dp).clip(RoundedCornerShape(11.dp))
                            .then(if (relative == 0) Modifier.onGloballyPositioned { presentation.miniBounds = it.boundsInRoot() }.alpha(presentation.inlineCoverAlpha) else Modifier),
                            onBitmapReady = if (relative == 0) { loaded -> presentation.rememberArtwork(displayed.cover, loaded) } else null)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f).padding(end = 6.dp)) {
                            PlayerMarqueeText(displayed.title, reduceMotion = presentation.reduceMotion, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(displayed.displayArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 11.sp)
                        }
                    }
                }
                IconButton(enabled = playback.nextKey != null, onClick = { seekToNeighbor(controller, playback.currentKey, playback.nextKey, 1) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.SkipNext, "Следующий трек", tint = if (playback.nextKey != null) Color.White else Muted.copy(alpha = .4f), modifier = Modifier.size(28.dp))
                }
                FilledIconButton(onClick = { togglePlayback(controller) }, modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color.Black)) {
                    Icon(if (playback.showPause) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (playback.showPause) "Пауза" else "Играть", modifier = Modifier.size(28.dp))
                }
            }
            if (playback.playbackState == Player.STATE_BUFFERING) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Accent)
            else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(2.dp), color = Accent, trackColor = Color.Transparent)
        }
    }
}

private fun carouselTrack(state: AppState, controller: MediaController, playback: PlaybackSnapshot, relative: Int): YandexTrack? {
    val key = when (relative) { -1 -> playback.previousKey; 1 -> playback.nextKey; else -> playback.currentKey } ?: return null
    if (controller.itemKey(key.index) != key) return null
    val queued = state.queue.getOrNull(key.index)
    return if (queued != null) state.displayTrack(queued.track, queued.version)
        else state.displayTrack(controller.getMediaItemAt(key.index).toTrack())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FullPlayer(state: AppState, controller: MediaController, track: YandexTrack?, playback: PlaybackSnapshot, presentation: PlayerPresentationState,
                       onClose: () -> Unit, onQueue: () -> Unit, onDownload: (YandexTrack) -> Unit,
                       onArtist: (YandexTrack) -> Unit) {
    if (track == null) return
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val contentScroll = rememberScrollState()
    val dismissScroll = remember(presentation, contentScroll) {
        presentation.dismissScrollConnection(onClose) { contentScroll.value == 0 }
    }
    val fullCoverOwner = remember(presentation) { Any() }
    DisposableEffect(presentation, fullCoverOwner) {
        onDispose { presentation.fullCover.clear(fullCoverOwner) }
    }
    var seek by remember(playback.currentKey) { mutableFloatStateOf(0f) }
    var seeking by remember(playback.currentKey) { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var showLyrics by remember(track.id) { mutableStateOf(false) }
    var showReport by remember(track.id) { mutableStateOf(false) }
    val index = playback.currentKey?.index ?: -1
    val choice = state.versionFor(track.id)
    val duration = (playback.durationMs.takeIf { it > 0 } ?: track.durationMs ?: 0).coerceAtLeast(0)
    val currentPosition = (if (seeking) seek.toLong() else playback.positionMs).coerceIn(0, duration.coerceAtLeast(1))
    Surface(Modifier.fillMaxSize().graphicsLayer {
        alpha = presentation.progress.coerceIn(0f, 1f)
        translationY = presentation.dragOffsetPx * .65f
        val dragScale = if (presentation.reduceMotion) 1f else 1f - (presentation.dragOffsetPx / 4_000f).coerceIn(0f, .04f)
        scaleX = dragScale; scaleY = dragScale
    }.semantics { paneTitle = "Сейчас играет"; dismiss("Свернуть плеер") { onClose(); true } }, color = Screen, contentColor = Color.White) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF343145), Screen, Color.Black))).safeDrawingPadding()) {
        val coverSize = minOf(maxWidth - 48.dp, maxHeight * .40f).coerceAtLeast(120.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).then(presentation.dismissGesture(onClose)), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Default.ExpandMore, "Свернуть плеер", tint = Color.White) }
                Text(state.waveStation?.title ?: "Сейчас играет", Modifier.weight(1f), color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { showActions = true }) { Icon(Icons.Default.MoreVert, "Действия с треком", tint = Color.White) }
            }
            PlaybackStatusBanner(controller)
            WaveNoticeBanner(state)
            Column(Modifier.weight(1f).fillMaxWidth().nestedScroll(dismissScroll).verticalScroll(contentScroll), horizontalAlignment = Alignment.CenterHorizontally) {
                TrackCarousel(
                    currentKey = playback.currentKey ?: track.id,
                    previousKey = playback.previousKey, nextKey = playback.nextKey,
                    gestureResetKey = listOf(playback.playWhenReady, playback.timelineRevision, playback.shuffle, playback.repeatMode),
                    enabled = !presentation.transitioning,
                    reduceMotion = presentation.reduceMotion,
                    modifier = Modifier.size(coverSize),
                    onPrevious = { seekToNeighbor(controller, playback.currentKey, playback.previousKey, -1) },
                    onNext = { seekToNeighbor(controller, playback.currentKey, playback.nextKey, 1) }
                ) { relative ->
                    val displayed = carouselTrack(state, controller, playback, relative) ?: track
                    Artwork(displayed.cover, Modifier.fillMaxSize().clip(RoundedCornerShape(26.dp))
                        .then(if (relative == 0) Modifier.onGloballyPositioned { presentation.fullCoverPositioned(fullCoverOwner, it) }.alpha(presentation.inlineCoverAlpha) else Modifier),
                        onBitmapReady = if (relative == 0) { loaded -> presentation.rememberArtwork(displayed.cover, loaded) } else null)
                }
                PlayerMarqueeText(track.title, Modifier.fillMaxWidth().padding(top = 10.dp), reduceMotion = presentation.reduceMotion)
                Text(track.displayArtist, Modifier.fillMaxWidth().clickable { onArtist(track) }.padding(top = 4.dp, bottom = 8.dp), color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { controller.seekTo((controller.currentPosition - 10_000).coerceAtLeast(0)) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Replay10, "Назад на 10 секунд", tint = Color.White)
                }
                Slider(value = currentPosition.toFloat(), onValueChange = { seek = it; seeking = true }, modifier = Modifier.weight(1f).semantics {
                    contentDescription = "Позиция воспроизведения"
                    stateDescription = "${timeLabel(currentPosition)} из ${timeLabel(duration)}"
                },
                    onValueChangeFinished = { controller.seekTo(seek.toLong()); seeking = false }, valueRange = 0f..duration.coerceAtLeast(1).toFloat(), enabled = duration > 0,
                    thumb = { Box(Modifier.size(14.dp).background(if (duration > 0) Color.White else Muted, CircleShape)) },
                    track = { sliderState ->
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = .2f))) {
                            Box(Modifier.fillMaxWidth(sliderState.coercedValueAsFraction).fillMaxHeight().background(Accent))
                        }
                    })
                IconButton(enabled = duration > 0, onClick = { controller.seekTo((controller.currentPosition + 10_000).coerceAtMost(duration)) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Forward10, "Вперёд на 10 секунд", tint = Color.White)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(timeLabel(currentPosition), color = Muted, fontSize = 12.sp)
                Text("-${timeLabel((duration - currentPosition).coerceAtLeast(0))}", color = Muted, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = { controller.shuffleModeEnabled = !controller.shuffleModeEnabled; if (state.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }) {
                    Icon(Icons.Default.Shuffle, if (playback.shuffle) "Перемешивание включено" else "Перемешивание выключено", tint = if (playback.shuffle) Accent else Muted)
                }
                IconButton(enabled = playback.previousKey != null, onClick = { seekToNeighbor(controller, playback.currentKey, playback.previousKey, -1) }, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Default.SkipPrevious, "Предыдущий трек", tint = if (playback.previousKey != null) Color.White else Muted.copy(alpha = .4f), modifier = Modifier.size(36.dp))
                }
                FilledIconButton(onClick = { togglePlayback(controller) }, modifier = Modifier.size(68.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color.Black)) {
                    Icon(if (playback.showPause) Icons.Default.Pause else Icons.Default.PlayArrow, if (playback.showPause) "Пауза" else "Играть", modifier = Modifier.size(38.dp))
                }
                IconButton(enabled = playback.nextKey != null, onClick = { seekToNeighbor(controller, playback.currentKey, playback.nextKey, 1) }, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Default.SkipNext, "Следующий трек", tint = if (playback.nextKey != null) Color.White else Muted.copy(alpha = .4f), modifier = Modifier.size(36.dp))
                }
                IconButton(onClick = {
                    controller.repeatMode = when (controller.repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
                }) {
                    Icon(if (playback.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        "Повтор: " + when (playback.repeatMode) { Player.REPEAT_MODE_ONE -> "один трек"; Player.REPEAT_MODE_ALL -> "вся очередь"; else -> "выключен" },
                        tint = if (playback.repeatMode == Player.REPEAT_MODE_OFF) Muted else Accent)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { scope.launch { state.toggleReaction(track, false) } }) {
                    Icon(if (state.liked.any { it.id == track.id }) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Нравится",
                        tint = if (state.liked.any { it.id == track.id }) Color(0xFFFF6E83) else Muted)
                }
                IconButton(onClick = { scope.launch { state.toggleReaction(track, true) } }) {
                    Icon(Icons.Default.ThumbDown, "Не рекомендовать", tint = if (track.id in state.disliked) Accent else Muted)
                }
                IconButton(onClick = onQueue) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Очередь", tint = Muted) }
                IconButton(onClick = { state.updateSleepDeadline(System.currentTimeMillis() + 30 * 60 * 1000L) }) { Icon(Icons.Default.Timer, "Таймер сна", tint = if (state.sleepDeadline > 0) Accent else Muted) }
                IconButton(onClick = { onDownload(track) }) { Icon(Icons.Default.Download, "Скачать для офлайн-прослушивания", tint = Muted) }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = {
                val id = track.id
                val seed = WaveStation("track:$id", "Волна по треку · ${track.title}", "track")
                scope.launch { state.startWave(seed, controller, seed = track) }
            }) { Icon(Icons.Default.Waves, null); Spacer(Modifier.width(6.dp)); Text("Волна по треку") }
            TextButton(onClick = { showLyrics = true }) { Icon(Icons.Default.Lyrics, null); Spacer(Modifier.width(6.dp)); Text("Текст песни") }
            }
            if (state.sleepDeadline > 0) Text("Таймер сна · ${((state.sleepDeadline - System.currentTimeMillis()).coerceAtLeast(0) / 60_000) + 1} мин", color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
        }
    }
    }
    if (showActions) AlertDialog(onDismissRequest = { showActions = false }, title = { Text("Версия трека") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TrackVersionChoice.entries.forEach { version ->
                TextButton(onClick = { state.chooseCurrentVersion(index, version, controller); showActions = false }) {
                    Text((if (choice == version) "✓  " else "    ") + when (version) {
                        TrackVersionChoice.AUTOMATIC -> "Автоматически"
                        TrackVersionChoice.ORIGINAL -> "Оригинал Яндекса"
                        TrackVersionChoice.REPLACEMENT -> "Версия без цензуры"
                    })
                }
            }
            TextButton(onClick = { onArtist(track); showActions = false }) { Text("Страница исполнителя") }
            TextButton(onClick = { state.enqueueNext(track, controller); showActions = false }) { Text("Воспроизвести следующим") }
            TextButton(onClick = { state.enqueueLast(track, controller); showActions = false }) { Text("Добавить в конец очереди") }
            TextButton(onClick = { showActions = false; showReport = true }) {
                Text(if (choice != TrackVersionChoice.ORIGINAL && state.hasReplacementForTrack(track.id)) "Сообщить о цензуре в замене" else "Предложить замену")
            }
        } }, confirmButton = { TextButton(onClick = { showActions = false }) { Text("Готово") } })
    if (showReport) {
        val wrongReplacement = choice != TrackVersionChoice.ORIGINAL && state.hasReplacementForTrack(track.id)
        CensorshipReportDialog(state, track, wrongReplacement) { showReport = false }
    }
    if (showLyrics) LyricsSheet(state, controller, track, playback.positionMs, onDismiss = { showLyrics = false })
}

@Composable
private fun CensorshipReportDialog(state: AppState, track: YandexTrack, wrongReplacement: Boolean, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var comment by remember(track.id) { mutableStateOf("") }
    var source by remember(track.id) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        title = { Text(if (wrongReplacement) "В замене есть цензура" else "Предложить замену") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(track.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(track.displayArtist, color = Muted, fontSize = 13.sp)
                Text(
                    if (wrongReplacement) "Укажи, где в текущей версии осталась цензура."
                    else "Опиши, где цензура, и при желании добавь ссылку на версию без цензуры. Модераторы проверят сообщение.",
                    color = Muted, fontSize = 13.sp
                )
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it.take(500) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Где слышна цензура") },
                    placeholder = { Text("Например: 0:45 запикано слово") },
                    minLines = 2,
                    maxLines = 4
                )
                if (!wrongReplacement) OutlinedTextField(
                    value = source,
                    onValueChange = { source = it.take(500) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Ссылка на версию без цензуры (необязательно)") },
                    placeholder = { Text("https://…") },
                    singleLine = true
                )
                error?.let { Text(it, color = Color(0xFFFF8B8B), fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !sending, onClick = {
                scope.launch {
                    sending = true
                    error = null
                    runCatching { state.submitCensorReport(track, comment, source, wrongReplacement) }
                        .onSuccess {
                            state.message = if (wrongReplacement) "Спасибо! Сообщение о замене отправлено модераторам."
                                else "Спасибо! Предложение отправлено на проверку."
                            onDismiss()
                        }
                        .onFailure { error = it.message ?: "Не удалось отправить форму." }
                    sending = false
                }
            }) {
                if (sending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Отправить")
            }
        },
        dismissButton = { TextButton(enabled = !sending, onClick = onDismiss) { Text("Отмена") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricsSheet(state: AppState, controller: MediaController, track: YandexTrack, tick: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var document by remember(track.id) { mutableStateOf<LyricsDocument?>(null) }
    var error by remember(track.id) { mutableStateOf<String?>(null) }
    var busy by remember(track.id) { mutableStateOf(false) }
    var original by remember(track.id) { mutableStateOf(false) }
    var follow by remember(track.id) { mutableStateOf(true) }
    val replacement = state.versionFor(track.id) != TrackVersionChoice.ORIGINAL && state.hasReplacementForTrack(track.id)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(track.id, original) {
        document = null; error = null; busy = true
        runCatching { LyricsService(context).load(track, replacement, original, state.lyricsUrlForTrack(track.id)) }
            .onSuccess { document = it }
            .onFailure { error = it.message ?: "Текст этой песни пока недоступен." }
        busy = false
    }
    val activeLine = document?.lines?.lastOrNull { it.timeMs?.let { time -> time <= tick } == true }?.id
    LaunchedEffect(activeLine, follow) {
        if (follow && activeLine != null) runCatching { listState.animateScrollToItem(activeLine) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Panel) {
        Column(Modifier.fillMaxWidth().heightIn(max = 720.dp).padding(horizontal = 20.dp)) {
            Text("Текст песни", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(track.title, Modifier.padding(top = 4.dp), color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (replacement && !original) {
                TextButton(onClick = { original = true }) { Text("Открыть текст оригинала без синхронизации") }
            }
            document?.let { doc ->
                if (doc.lines.any { it.timeMs != null }) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Следить за строками", Modifier.weight(1f), color = Muted, fontSize = 13.sp)
                    Switch(follow, onCheckedChange = { follow = it })
                }
                if (doc.originalForReplacement) Text("Это текст оригинала, он может отличаться от звучащей версии.", color = Muted, fontSize = 12.sp)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp), color = Accent)
            error?.let { Text(it, Modifier.padding(vertical = 14.dp), color = Muted) }
            document?.let { doc ->
                LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 12.dp)) {
                    items(doc.lines, key = LyricsLine::id) { line ->
                        val isActive = line.id == activeLine
                        Text(line.text.ifBlank { "♪" }, Modifier.fillMaxWidth().clickable(enabled = line.timeMs != null) {
                            line.timeMs?.let { controller.seekTo(it) }
                        }.padding(vertical = 9.dp), fontSize = if (isActive) 22.sp else 18.sp,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                            color = if (isActive || line.timeMs == null) Color.White else Muted)
                    }
                    doc.attribution?.let { source -> item { Text(source, Modifier.padding(top = 12.dp), color = Muted, fontSize = 12.sp) } }
                }
            } ?: Spacer(Modifier.height(24.dp))
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun SettingsDialog(state: AppState, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Аккаунт и настройки") }, text = {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.connected) {
                Text("Яндекс Музыка подключена", color = Accent, fontWeight = FontWeight.SemiBold)
                Text("Лайков: ${state.liked.size} · плейлистов: ${state.playlists.size}", color = Muted, fontSize = 13.sp)
                TextButton(onClick = { state.disconnect() }) { Text("Отключить аккаунт") }
            } else {
                Text("Введи токен своего аккаунта. Он не отправляется в чат и хранится в защищённом хранилище Android.", color = Muted, fontSize = 13.sp)
                OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text("Токен Яндекс Музыки") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = { scope.launch { state.connect(token); if (state.connected) onDismiss() } }, enabled = token.isNotBlank() && !state.loading, modifier = Modifier.fillMaxWidth()) {
                    if (state.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Подключить и загрузить")
                }
            }
            HorizontalDivider()
            Text("Качество звука", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("automatic" to "Авто", "economy" to "Экономия", "high" to "Высокое").forEach { (value, title) ->
                    FilterChip(selected = state.audioQuality == value, onClick = { state.setQuality(value) }, label = { Text(title) })
                }
            }
            SettingToggle("Волна после очереди", state.waveAfterQueue, state::updateWaveAfterQueue)
            SettingToggle("Тактильный отклик", state.haptics, state::updateHaptics)
            SettingToggle("Остановить в конце трека", state.sleepAtEnd, state::updateSleepAtEnd)
            Text("Плавный переход: ${state.crossfadeSeconds} сек.", color = Muted)
            Slider(value = state.crossfadeSeconds.toFloat(), onValueChange = { state.setCrossfade(it.roundToInt()) }, valueRange = 0f..12f, steps = 11)
            Text("База замен: ${state.catalogCount} треков", color = Muted, fontSize = 12.sp)
            TextButton(onClick = { scope.launch { state.refreshCatalog(true) } }) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Обновить базу замен") }
            state.catalogNotice?.let { Text(it, color = Muted, fontSize = 12.sp) }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } })
}

@Composable
private fun SettingToggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f)); Switch(checked, onCheckedChange = onChange)
    }
}

@Composable
private fun EmptyState(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(34.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = Accent, modifier = Modifier.size(40.dp))
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = Muted, fontSize = 13.sp)
    }
}

@Composable
internal fun Artwork(url: String?, modifier: Modifier = Modifier, artistPlaceholder: Boolean = false, onBitmapReady: ((Bitmap?) -> Unit)? = null) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    val bitmapCallback by rememberUpdatedState(onBitmapReady)
    val opacity by animateFloatAsState(if (bitmap == null) 0f else 1f, animationSpec = tween(180), label = "Появление обложки")
    LaunchedEffect(url) {
        bitmap = if (url.isNullOrBlank()) null else ArtworkCache.load(context, url)
        bitmapCallback?.invoke(bitmap)
    }
    Box(modifier.background(Brush.linearGradient(listOf(Color(0xFF51242B), Color(0xFF29233D)))), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap!!.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(opacity))
        else Icon(if (artistPlaceholder) Icons.Default.Person else Icons.Default.GraphicEq, null, tint = Color.White.copy(alpha = 0.65f), modifier = Modifier.size(28.dp))
    }
}

private fun MediaItem.toTrack(): YandexTrack {
    val metadata = mediaMetadata
    return YandexTrack(mediaId, metadata.title?.toString() ?: "Трек", metadata.artist?.toString().orEmpty(),
        metadata.artworkUri?.toString())
}

private fun timeLabel(milliseconds: Long): String {
    val seconds = (milliseconds / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
