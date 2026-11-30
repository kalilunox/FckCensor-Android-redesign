package ru.fcensor.android.ui

import androidx.annotation.OptIn as Media3OptIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.MediaController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.fcensor.android.data.*
import ru.fcensor.android.model.OfflineDownloadEntry
import ru.fcensor.android.model.TrackVersionChoice

private data class PendingOfflineCleanup(val entries: List<OfflineDownloadEntry>, val scope: OfflineCleanupScope, val single: Boolean = false)

@Composable
@Media3OptIn(markerClass = [UnstableApi::class])
internal fun OfflineDownloadsScreen(state: AppState, controller: MediaController) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(OfflineDownloadsSnapshot()) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var showCleanupMenu by remember { mutableStateOf(false) }
    var cleanup by remember { mutableStateOf<PendingOfflineCleanup?>(null) }
    var pendingActions by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(state) {
        while (isActive) {
            try {
                state.refreshDownloads()
                snapshot = state.offlineDownloadsSnapshot()
                loadError = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { loadError = "Не удалось обновить список загрузок." }
            delay(1_000)
        }
    }

    fun performAction(id: String, action: () -> Unit) {
        if (id in pendingActions) return
        pendingActions = pendingActions + id
        scope.launch {
            try {
                action()
                delay(250)
                state.refreshDownloads()
                snapshot = state.offlineDownloadsSnapshot()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { state.message = "Не удалось обновить загрузку. Попробуй ещё раз." }
            finally { pendingActions = pendingActions - id }
        }
    }

    val entries = state.offlineDownloads
    fun effectiveState(entry: OfflineDownloadEntry): Int = snapshot.downloads[entry.id]?.state ?: entry.state
    val completed = entries.filter { effectiveState(it) == Download.STATE_COMPLETED }
    val unfinished = entries.filter { matchesOfflineCleanup(effectiveState(it), OfflineCleanupScope.UNFINISHED) }
    val canPauseAll = entries.any { effectiveState(it) !in setOf(Download.STATE_COMPLETED, Download.STATE_FAILED, Download.STATE_REMOVING) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Офлайн", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("Сохранено: ${completed.size} · в очереди: ${unfinished.size}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    IconButton(onClick = { showCleanupMenu = true }, enabled = entries.isNotEmpty()) { Icon(Icons.Default.MoreVert, "Очистка загрузок") }
                    DropdownMenu(expanded = showCleanupMenu, onDismissRequest = { showCleanupMenu = false }) {
                        DropdownMenuItem(text = { Text("Удалить сохранённые (${completed.size})") }, enabled = completed.isNotEmpty(), onClick = {
                            cleanup = PendingOfflineCleanup(completed, OfflineCleanupScope.COMPLETED); showCleanupMenu = false
                        })
                        DropdownMenuItem(text = { Text("Отменить незавершённые (${unfinished.size})") }, enabled = unfinished.isNotEmpty(), onClick = {
                            cleanup = PendingOfflineCleanup(unfinished, OfflineCleanupScope.UNFINISHED); showCleanupMenu = false
                        })
                        DropdownMenuItem(text = { Text("Удалить всё", color = MaterialTheme.colorScheme.error) }, onClick = {
                            cleanup = PendingOfflineCleanup(entries, OfflineCleanupScope.ALL); showCleanupMenu = false
                        })
                    }
                }
            }
        }
        item {
            OfflineStorageCard(snapshot, state.offlineStorageLimit, state.wifiOnlyDownloads,
                onWifiOnly = { value ->
                    try { state.updateWifiOnlyDownloads(value) }
                    catch (_: Exception) { state.message = "Не удалось изменить настройки сети для загрузок." }
                }, onLimit = state::updateOfflineStorageLimit)
        }
        if (canPauseAll) item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    try {
                        if (snapshot.globallyPaused) state.resumeDownloads() else state.pauseDownloads()
                        snapshot = state.offlineDownloadsSnapshot()
                    }
                    catch (_: Exception) { state.message = "Не удалось изменить состояние загрузок." }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(if (snapshot.globallyPaused) Icons.Default.PlayArrow else Icons.Default.Pause, null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp)); Text(if (snapshot.globallyPaused) "Снять общую паузу" else "Приостановить все загрузки")
                }
            }
        }
        if (snapshot.globallyPaused && canPauseAll) item {
            Text("Включена общая пауза. Песни, поставленные на паузу отдельно, останутся на паузе после её отключения.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        loadError?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) } }
        if (entries.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.Download, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Пока ничего не скачано", fontWeight = FontWeight.SemiBold)
                Text("Открой большой плеер и нажми кнопку загрузки.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        items(entries, key = OfflineDownloadEntry::id) { entry ->
            val runtime = snapshot.downloads[entry.id]
                ?: OfflineDownloadRuntime(entry.state, Download.STOP_REASON_NONE, entry.percent, entry.bytesDownloaded)
            val phase = offlineDownloadPhase(runtime.state, runtime.stopReason, snapshot.globallyPaused, snapshot.notMetRequirements)
            OfflineDownloadCard(entry, runtime, phase, snapshot.globallyPaused, entry.id in pendingActions,
                onPlay = { state.startOffline(entry, controller) },
                onPause = { performAction(entry.id) { state.pauseDownload(entry) } },
                onResume = { performAction(entry.id) { state.resumeDownload(entry) } },
                onRetry = { performAction(entry.id) { state.retryDownload(entry) } },
                onRemove = { cleanup = PendingOfflineCleanup(listOf(entry),
                    if (phase == OfflineDownloadPhase.COMPLETED) OfflineCleanupScope.COMPLETED else OfflineCleanupScope.UNFINISHED,
                    single = true) })
        }
    }

    cleanup?.let { pending ->
        val isCompleted = pending.scope == OfflineCleanupScope.COMPLETED
        val title = if (pending.single) {
            if (isCompleted) "Удалить сохранённую песню?" else "Отменить загрузку?"
        } else when (pending.scope) {
            OfflineCleanupScope.COMPLETED -> "Удалить сохранённые песни?"
            OfflineCleanupScope.UNFINISHED -> "Отменить незавершённые загрузки?"
            OfflineCleanupScope.ALL -> "Удалить все загрузки?"
        }
        AlertDialog(onDismissRequest = { cleanup = null }, title = { Text(title) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (pending.single) Text(pending.entries.single().track.title, fontWeight = FontWeight.SemiBold)
                else Text("Выбрано загрузок: ${pending.entries.size}.")
                Text(if (pending.scope == OfflineCleanupScope.UNFINISHED || (pending.single && !isCompleted))
                    "Передачи остановятся, их загруженные части будут удалены."
                else "Скачанные аудиофайлы будут удалены с устройства. Чтобы снова слушать их без сети, понадобится скачать их заново.")
            }
        }, confirmButton = {
            TextButton(onClick = {
                state.removeOfflineDownloads(pending.entries, pending.scope)
                cleanup = null
                scope.launch {
                    try {
                        delay(250)
                        state.refreshDownloads()
                        snapshot = state.offlineDownloadsSnapshot()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { loadError = "Не удалось обновить список загрузок." }
                }
            }) { Text(if (pending.scope == OfflineCleanupScope.UNFINISHED)
                if (pending.single) "Отменить загрузку" else "Отменить загрузки"
            else "Удалить", color = MaterialTheme.colorScheme.error) }
        }, dismissButton = { TextButton(onClick = { cleanup = null }) { Text("Оставить") } })
    }
}

@Composable
private fun OfflineStorageCard(snapshot: OfflineDownloadsSnapshot, limit: Long, wifiOnly: Boolean, onWifiOnly: (Boolean) -> Unit, onLimit: (Long) -> Unit) {
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Занято ${offlineBytes(snapshot.usedBytes)} из ${offlineBytes(limit)}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            LinearProgressIndicator(progress = { (snapshot.usedBytes.toFloat() / limit.coerceAtLeast(1)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            if (snapshot.projectedBytes > snapshot.usedBytes + 1_048_576) Text("С учётом очереди: ${offlineBytes(snapshot.projectedBytes)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            if (snapshot.usedBytes > limit) Text("Лимит превышен. Удали сохранённые песни или увеличь его.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf(512L to "512 МБ", 1024L to "1 ГБ", 2048L to "2 ГБ", 4096L to "4 ГБ").forEach { (megabytes, title) ->
                    val bytes = megabytes * 1024 * 1024
                    FilterChip(selected = limit == bytes, onClick = { onLimit(bytes) }, label = { Text(title) })
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Только безлимитная сеть", fontSize = 14.sp)
                    Text("Wi-Fi или сеть без тарификации", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                }
                Switch(wifiOnly, onCheckedChange = onWifiOnly)
            }
        }
    }
}

@Composable
private fun OfflineDownloadCard(entry: OfflineDownloadEntry, runtime: OfflineDownloadRuntime, phase: OfflineDownloadPhase,
                                globallyPaused: Boolean, busy: Boolean, onPlay: () -> Unit, onPause: () -> Unit,
                                onResume: () -> Unit, onRetry: () -> Unit, onRemove: () -> Unit) {
    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, end = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Artwork(entry.track.cover, Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(entry.track.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(entry.track.displayArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
                IconButton(onClick = onRemove, enabled = phase != OfflineDownloadPhase.REMOVING) {
                    Icon(if (phase == OfflineDownloadPhase.COMPLETED) Icons.Default.DeleteOutline else Icons.Default.Close,
                        if (phase == OfflineDownloadPhase.COMPLETED) "Удалить сохранённую песню" else "Отменить загрузку")
                }
            }
            Text(offlineStatusLabel(phase, runtime.percent, runtime.bytesDownloaded), fontSize = 12.sp,
                color = when (phase) {
                    OfflineDownloadPhase.COMPLETED -> MaterialTheme.colorScheme.primary
                    OfflineDownloadPhase.FAILED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                })
            if (phase == OfflineDownloadPhase.DOWNLOADING) {
                if (runtime.percent >= 0) LinearProgressIndicator(progress = { (runtime.percent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(when (entry.version) {
                    TrackVersionChoice.AUTOMATIC -> "Автовыбор версии"
                    TrackVersionChoice.ORIGINAL -> "Яндекс Музыка"
                    TrackVersionChoice.REPLACEMENT -> "Без цензуры"
                }, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                when (phase) {
                    OfflineDownloadPhase.COMPLETED -> FilledTonalButton(onClick = onPlay, enabled = !busy, contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(19.dp)); Spacer(Modifier.width(4.dp)); Text("Слушать")
                    }
                    OfflineDownloadPhase.FAILED -> TextButton(onClick = onRetry, enabled = !busy) {
                        Icon(Icons.Default.Refresh, null, Modifier.size(19.dp)); Spacer(Modifier.width(4.dp)); Text("Повторить")
                    }
                    OfflineDownloadPhase.PAUSED_TRACK -> TextButton(onClick = onResume, enabled = !busy && !globallyPaused) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(19.dp)); Spacer(Modifier.width(4.dp)); Text("Продолжить")
                    }
                    OfflineDownloadPhase.PAUSED_ALL, OfflineDownloadPhase.REMOVING, OfflineDownloadPhase.RESTARTING -> Unit
                    else -> TextButton(onClick = onPause, enabled = !busy) {
                        Icon(Icons.Default.Pause, null, Modifier.size(19.dp)); Spacer(Modifier.width(4.dp)); Text("Пауза")
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.padding(8.dp).size(16.dp), strokeWidth = 2.dp)
            }
        }
    }
}

private fun offlineStatusLabel(phase: OfflineDownloadPhase, percent: Float, bytes: Long): String = when (phase) {
    OfflineDownloadPhase.COMPLETED -> "Сохранено · ${offlineBytes(bytes)}"
    OfflineDownloadPhase.FAILED -> "Не удалось загрузить. Можно повторить."
    OfflineDownloadPhase.REMOVING -> "Удаляем загрузку…"
    OfflineDownloadPhase.RESTARTING -> "Подготавливаем повторную загрузку…"
    OfflineDownloadPhase.PAUSED_TRACK -> "Эта загрузка приостановлена"
    OfflineDownloadPhase.PAUSED_ALL -> "Все загрузки приостановлены"
    OfflineDownloadPhase.WAIT_NETWORK -> "Ожидает подключения к интернету"
    OfflineDownloadPhase.WAIT_UNMETERED -> "Ожидает Wi-Fi или другую безлимитную сеть"
    OfflineDownloadPhase.WAIT_STORAGE -> "Недостаточно свободного места на устройстве"
    OfflineDownloadPhase.WAIT_CHARGING -> "Ожидает подключения зарядки"
    OfflineDownloadPhase.WAIT_IDLE -> "Ожидает готовности устройства"
    OfflineDownloadPhase.WAIT_SLOT -> "В очереди · загружаются другие песни"
    OfflineDownloadPhase.DOWNLOADING -> if (percent >= 0) "Загрузка · ${percent.toInt()}% · ${offlineBytes(bytes)}" else "Загрузка · ${offlineBytes(bytes)}"
}

private fun offlineBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f ГБ".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.0f МБ".format(bytes / (1024.0 * 1024))
    else -> "${bytes.coerceAtLeast(0) / 1024} КБ"
}
