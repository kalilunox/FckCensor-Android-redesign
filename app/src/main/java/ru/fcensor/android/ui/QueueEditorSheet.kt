package ru.fcensor.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import ru.fcensor.android.data.AppState
import ru.fcensor.android.model.YandexTrack
import ru.fcensor.android.player.QueuedTrack
import kotlin.math.abs
import kotlin.math.roundToInt

private data class QueueDrag(
    val source: Int,
    val target: Int,
    val expectedQueue: List<QueuedTrack>,
    val entry: QueuedTrack,
    val pointerY: Float,
    val touchOffset: Float,
    val rowHeight: Int
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueEditorSheet(state: AppState, controller: MediaController, onDismiss: () -> Unit) {
    val queue = state.queue
    val playback = rememberPlaybackSnapshot(controller)
    val listState = rememberLazyListState()
    val density = LocalDensity.current.density
    var drag by remember { mutableStateOf<QueueDrag?>(null) }
    var menuIndex by remember { mutableStateOf<Int?>(null) }

    fun isCurrent(index: Int, expected: List<QueuedTrack>): Boolean = state.queue === expected && index in state.queue.indices
    fun move(from: Int, to: Int, expected: List<QueuedTrack>) {
        if (isCurrent(from, expected) && to in expected.indices && from != to) state.moveQueueItem(from, to, controller)
    }
    fun updateTarget() {
        val current = drag ?: return
        val centre = current.pointerY - current.touchOffset + current.rowHeight / 2f
        val rows = listState.layoutInfo.visibleItemsInfo.map { QueueRowGeometry(it.index, it.offset, it.size) }
        drag = current.copy(target = queueDropTarget(centre, rows, current.expectedQueue.size) ?: current.target)
    }

    LaunchedEffect(queue) {
        if (drag?.expectedQueue?.let { it !== queue } == true) drag = null
        menuIndex = null
    }
    // The dragged row is drawn above the list, so it remains under the finger during edge scrolling.
    LaunchedEffect(drag?.source) {
        while (drag != null) {
            withFrameNanos { }
            val current = drag ?: break
            val info = listState.layoutInfo
            val edge = 56f * density
            val delta = when {
                current.pointerY < info.viewportStartOffset + edge -> -12f * density
                current.pointerY > info.viewportEndOffset - edge -> 12f * density
                else -> 0f
            }
            if (delta != 0f) { listState.scrollBy(delta); updateTarget() }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Panel) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("Очередь", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("${queue.size} песен · удерживай значок справа, чтобы переместить", color = Muted, fontSize = 12.sp)
                }
                TextButton(onClick = onDismiss) { Text("Готово", color = Accent) }
            }
            if (queue.isEmpty()) Text("Очередь пуста", Modifier.padding(20.dp), color = Muted)
            // Keep the detector outside lazy rows: the original row may scroll out of composition.
            Box(Modifier.fillMaxWidth().heightIn(max = 530.dp).clipToBounds().pointerInput(queue) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { point ->
                        if (point.x >= size.width - 48f * density) {
                            val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { point.y >= it.offset && point.y < it.offset + it.size }
                            val entry = row?.let { queue.getOrNull(it.index) }
                            if (row != null && entry != null && isCurrent(row.index, queue)) {
                                menuIndex = null
                                drag = QueueDrag(row.index, row.index, queue, entry, point.y, point.y - row.offset, row.size)
                            }
                        }
                    },
                    onDrag = { change, amount ->
                        drag?.let { moving ->
                            change.consume()
                            drag = moving.copy(pointerY = moving.pointerY + amount.y)
                            updateTarget()
                        }
                    },
                    onDragCancel = { drag = null },
                    onDragEnd = { drag?.let { move(it.source, it.target, it.expectedQueue) }; drag = null }
                )
            }) {
                LazyColumn(state = listState, userScrollEnabled = drag == null, contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp)) {
                    itemsIndexed(queue, key = { index, _ -> "queue-occurrence-$index" }) { index, entry ->
                        val moving = drag
                        if (moving?.source == index) {
                            Spacer(Modifier.fillMaxWidth().height(with(LocalDensity.current) { moving.rowHeight.toDp() }))
                        } else {
                            val shift = when {
                                moving == null -> 0f
                                moving.source < moving.target && index in moving.source + 1..moving.target -> -moving.rowHeight.toFloat()
                                moving.source > moving.target && index in moving.target until moving.source -> moving.rowHeight.toFloat()
                                else -> 0f
                            }
                            Row(Modifier.fillMaxWidth().height(76.dp).graphicsLayer { translationY = shift }
                                .semantics {
                                    customActions = buildList {
                                        if (index > 0) add(CustomAccessibilityAction("Переместить выше") { move(index, index - 1, queue); true })
                                        if (index < queue.lastIndex) add(CustomAccessibilityAction("Переместить ниже") { move(index, index + 1, queue); true })
                                        add(CustomAccessibilityAction("Удалить из очереди") {
                                            if (isCurrent(index, queue)) state.removeQueueItem(index, controller)
                                            true
                                        })
                                    }
                                }, verticalAlignment = Alignment.CenterVertically) {
                                val display = state.displayTrack(entry.track, entry.version)
                                QueueTrackLabels(display, index == playback.currentKey?.index, Modifier.weight(1f).clickable {
                                    if (isCurrent(index, queue)) { controller.seekTo(index, 0); controller.play() }
                                })
                                Box {
                                    IconButton(onClick = { menuIndex = index }) { Icon(Icons.Default.MoreVert, "Действия с позицией ${index + 1}", tint = Muted) }
                                    DropdownMenu(expanded = menuIndex == index, onDismissRequest = { menuIndex = null }) {
                                        DropdownMenuItem(text = { Text("Следующим") }, enabled = index != playback.currentKey?.index,
                                            onClick = {
                                                menuIndex = null
                                                if (isCurrent(index, queue)) state.playQueueItemNext(index, controller)
                                            })
                                        DropdownMenuItem(text = { Text("В конец очереди") }, enabled = playback.shuffle || index < queue.lastIndex,
                                            onClick = {
                                                menuIndex = null
                                                if (isCurrent(index, queue)) state.playQueueItemLast(index, controller)
                                            })
                                        DropdownMenuItem(text = { Text("Переместить выше") }, enabled = index > 0,
                                            onClick = { menuIndex = null; move(index, index - 1, queue) })
                                        DropdownMenuItem(text = { Text("Переместить ниже") }, enabled = index < queue.lastIndex,
                                            onClick = { menuIndex = null; move(index, index + 1, queue) })
                                        DropdownMenuItem(text = { Text("Удалить из очереди", color = Accent) }, onClick = {
                                            menuIndex = null
                                            if (isCurrent(index, queue)) state.removeQueueItem(index, controller)
                                        })
                                    }
                                }
                                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.DragHandle, "Перетащить позицию ${index + 1}", tint = Muted)
                                }
                            }
                        }
                    }
                }
                drag?.let { moving ->
                    QueueTrackLabels(state.displayTrack(moving.entry.track, moving.entry.version),
                        moving.source == playback.currentKey?.index,
                        Modifier.fillMaxWidth().offset { IntOffset(0, (moving.pointerY - moving.touchOffset).roundToInt()) }
                            .height(with(LocalDensity.current) { moving.rowHeight.toDp() }).shadow(8.dp, RoundedCornerShape(12.dp))
                            .background(Color(0xFF353538), RoundedCornerShape(12.dp)).padding(horizontal = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun QueueTrackLabels(track: YandexTrack, current: Boolean, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Artwork(track.cover, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(track.title, color = if (current) Accent else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.displayArtist, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (current) Icon(Icons.Default.Equalizer, "Сейчас играет", tint = Accent, modifier = Modifier.size(20.dp))
    }
}

internal data class QueueRowGeometry(val index: Int, val offset: Int, val size: Int)

internal fun queueDropTarget(centreY: Float, rows: List<QueueRowGeometry>, queueSize: Int): Int? {
    if (!centreY.isFinite() || queueSize <= 0) return null
    return rows.filter { it.index in 0 until queueSize }.minByOrNull { abs(it.offset + it.size / 2f - centreY) }?.index
}
