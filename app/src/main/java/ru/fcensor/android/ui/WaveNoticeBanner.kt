package ru.fcensor.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.fcensor.android.data.AppState

@Composable
internal fun WaveNoticeBanner(state: AppState, modifier: Modifier = Modifier) {
    val notice = state.waveNotice ?: return
    Row(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Text(notice, Modifier.weight(1f).padding(vertical = 6.dp), color = Muted, fontSize = 12.sp)
        TextButton(onClick = state::retryWave, enabled = !state.waveLoading) {
            if (state.waveLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Accent)
            else Text("Повторить", color = Accent)
        }
    }
}
