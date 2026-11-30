package ru.fcensor.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import ru.fcensor.android.data.PlaybackHealthPhase
import ru.fcensor.android.data.PlaybackHealthStore

@Composable
internal fun PlaybackStatusBanner(controller: MediaController, modifier: Modifier = Modifier) {
    val health by PlaybackHealthStore.state.collectAsState()
    val playback = rememberPlaybackSnapshot(controller)
    val key = playback.currentKey
    if (health.phase == PlaybackHealthPhase.HIDDEN || key == null || health.mediaId != key.id ||
        health.index != key.index || health.uri != key.uri) return
    Surface(modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(health.message, fontSize = 12.sp, lineHeight = 17.sp)
            }
            if (health.canRetry) TextButton(onClick = { PlaybackHealthStore.retry(key.id, key.index, key.uri) }) {
                Text("Повторить", fontSize = 12.sp)
            } else if (health.phase == PlaybackHealthPhase.BUFFERING || health.phase == PlaybackHealthPhase.RETRYING) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            }
        }
    }
}
