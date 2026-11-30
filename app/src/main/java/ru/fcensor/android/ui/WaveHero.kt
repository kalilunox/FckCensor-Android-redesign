package ru.fcensor.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin

/** Uses the same palette, waveform and hierarchy as the iPhone wave card. */
@Composable
internal fun WaveHero(title: String, playing: Boolean, busy: Boolean, onPlay: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(330.dp).clip(RoundedCornerShape(28.dp))
        .background(Brush.linearGradient(listOf(Color(0xFF291242), Color(0xFF140F26), Color.Black)))) {
        Canvas(Modifier.fillMaxSize().padding(bottom = 35.dp)) {
            val brush = Brush.linearGradient(listOf(Color(0x776E3DB0), Color(0xFFE8459D), Accent, Color(0x99FF983E)))
            for (line in 0..6) {
                val path = Path()
                for (step in 0..70) {
                    val x = size.width * step / 70f
                    val y = size.height * .45f + sin(step / 70.0 * Math.PI * 2 + line * .36).toFloat() * (42 + line * 8).dp.toPx()
                    if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, brush, style = Stroke(if (line == 3) 4.dp.toPx() else 1.5.dp.toPx()))
            }
        }
        Column(Modifier.fillMaxSize().padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(15.dp))
                Text("F_CKCENSOR", color = Color.White, fontSize = 12.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            Text(title, color = Color.White, fontSize = 34.sp, lineHeight = 39.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Твоя музыка. Без цензуры.", Modifier.weight(1f).padding(end = 10.dp), color = Color.White.copy(alpha = .7f), fontSize = 14.sp)
                FilledIconButton(onClick = onPlay, enabled = !busy, modifier = Modifier.size(58.dp), shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color.Black)) {
                    if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Color.Black, strokeWidth = 2.dp)
                    else Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (playing) "Приостановить волну" else "Включить волну", modifier = Modifier.size(30.dp))
                }
            }
        }
    }
}
