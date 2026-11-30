package ru.fcensor.android.ui

import android.database.ContentObserver
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

internal val LocalPlaybackController = staticCompositionLocalOf<MediaController?> { null }

/** Bounds are read from the attached layout, so a resize cannot leave a cached destination rect. */
internal class PlayerCoverAnchor {
    private data class Entry(val owner: Any, val readBounds: () -> Rect?)
    private var entry by mutableStateOf<Entry?>(null)
    fun record(owner: Any, readBounds: () -> Rect?) { entry = Entry(owner, readBounds) }
    fun clear(owner: Any) { if (entry?.owner === owner) entry = null }
    fun bounds(): Rect? = entry?.readBounds?.invoke()
}

@Stable
internal class PlayerPresentationState(private val scope: CoroutineScope) {
    internal val expansion = Animatable(0f)
    var miniBounds by mutableStateOf<Rect?>(null)
    internal val fullCover = PlayerCoverAnchor()
    var rootBounds by mutableStateOf(Rect.Zero)
    var reduceMotion by mutableStateOf(false)
    var density by mutableFloatStateOf(1f)
    var targetExpanded by mutableStateOf(false)
    var transitioning by mutableStateOf(false)
    var dragOffsetPx by mutableFloatStateOf(0f)
    internal var frozenMini by mutableStateOf<Rect?>(null)
    internal var frozenFull by mutableStateOf<Rect?>(null)
    private var bitmapUrl by mutableStateOf<String?>(null)
    private var bitmap by mutableStateOf<Bitmap?>(null)
    private var dragAnimation: Job? = null
    val progress get() = expansion.value.coerceIn(0f, 1f)
    val fullVisible get() = targetExpanded || transitioning || progress > 0f
    val hasSharedCover get() = !reduceMotion && transitioning && frozenMini != null && frozenFull != null
    val inlineCoverAlpha get() = if (hasSharedCover) 0f else 1f

    fun rememberArtwork(url: String?, loaded: Bitmap?) {
        if (loaded != null) { bitmapUrl = url; bitmap = loaded }
    }
    fun artwork(url: String?): Bitmap? = bitmap.takeIf { bitmapUrl == url }

    fun fullCoverPositioned(owner: Any, coordinates: LayoutCoordinates) {
        fullCover.record(owner) { if (coordinates.isAttached) coordinates.boundsInRoot() else null }
    }

    fun returnDrag() {
        dragAnimation?.cancel()
        if (reduceMotion) { dragOffsetPx = 0f; return }
        dragAnimation = scope.launch {
            animate(dragOffsetPx, 0f, animationSpec = spring(dampingRatio = .92f, stiffness = 650f)) { value, _ -> dragOffsetPx = value }
        }
    }

    fun dismissScrollConnection(onDismiss: () -> Unit, canStart: () -> Boolean): NestedScrollConnection = object : NestedScrollConnection {
        private var dragging = false

        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || !targetExpanded || transitioning) return Offset.Zero
            val consumed = playerDismissScrollConsumption(dragOffsetPx, available.y, canStart())
            if (consumed == 0f) return Offset.Zero
            if (!dragging) { dragAnimation?.cancel(); dragging = true }
            dragOffsetPx = (dragOffsetPx + consumed).coerceIn(0f, 280f * density)
            return Offset(0f, consumed)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (!dragging) return Velocity.Zero
            dragging = false
            if (dragOffsetPx <= 0f) return Velocity.Zero
            if (shouldDismissPlayer(dragOffsetPx, available.y, density)) onDismiss() else returnDrag()
            return Velocity(0f, available.y)
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (dragging) { dragging = false; returnDrag() }
            return Velocity.Zero
        }
    }

    fun dismissGesture(onDismiss: () -> Unit, canStart: () -> Boolean = { true }): Modifier = Modifier.pointerInput(targetExpanded, transitioning, reduceMotion) {
        if (!targetExpanded || transitioning) return@pointerInput
        val velocity = VelocityTracker()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var initialDrag = 0f
            val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                // Leaving an upward drag unconsumed lets the containing scroll view claim it.
                if (overSlop > 0f && canStart()) { initialDrag = overSlop; change.consume() }
            } ?: return@awaitEachGesture
            dragAnimation?.cancel()
            velocity.resetTracking()
            velocity.addPosition(down.uptimeMillis, down.position)
            velocity.addPosition(start.uptimeMillis, start.position)
            dragOffsetPx = (dragOffsetPx + initialDrag).coerceIn(0f, 280f * density)
            var dismissing = false
            try {
                val released = verticalDrag(start.id) { change ->
                    velocity.addPosition(change.uptimeMillis, change.position)
                    dragOffsetPx = (dragOffsetPx + change.positionChange().y).coerceIn(0f, 280f * density)
                    change.consume()
                }
                if (released && shouldDismissPlayer(dragOffsetPx, velocity.calculateVelocity().y, density)) {
                    dismissing = true
                    onDismiss()
                }
            } finally {
                if (!dismissing) returnDrag()
            }
        }
    }
}

@Composable
internal fun rememberPlayerPresentation(expanded: Boolean): PlayerPresentationState {
    val scope = rememberCoroutineScope()
    val state = remember(scope) { PlayerPresentationState(scope) }
    val reduce = rememberReducedMotion()
    val density = LocalDensity.current.density
    SideEffect { state.targetExpanded = expanded; state.reduceMotion = reduce; state.density = density }
    LaunchedEffect(expanded, reduce) {
        if (!expanded && state.progress == 0f) { state.transitioning = false; state.returnDrag(); return@LaunchedEffect }
        if (reduce) {
            state.transitioning = false
            state.expansion.snapTo(if (expanded) 1f else 0f)
            state.returnDrag()
            return@LaunchedEffect
        }
        val fullBounds = if (expanded) {
            // A frame callback runs before layout; the second waits until the first layout has
            // completed, including a changed root size or a newly inserted status banner.
            withFrameNanos { }
            withFrameNanos { }
            withTimeoutOrNull(250) { snapshotFlow { state.fullCover.bounds() }.filterNotNull().first() }
        } else state.fullCover.bounds()
        state.frozenMini = state.miniBounds
        state.frozenFull = fullBounds
        state.transitioning = true
        if (!expanded) state.returnDrag()
        try {
            state.expansion.animateTo(if (expanded) 1f else 0f,
                animationSpec = spring(dampingRatio = .9f, stiffness = 430f))
        } finally {
            state.transitioning = false
        }
    }
    return state
}

@Composable
internal fun SharedPlayerArtwork(state: PlayerPresentationState, url: String?) {
    if (!state.hasSharedCover) return
    val rect = interpolateCoverBounds(state.frozenMini!!, state.frozenFull!!, state.progress)
    val density = LocalDensity.current
    val radius = 11f + 15f * state.progress.coerceIn(0f, 1f)
    val loaded = state.artwork(url)
    Box(Modifier.absoluteOffset { IntOffset((rect.left - state.rootBounds.left).roundToInt(), (rect.top - state.rootBounds.top).roundToInt()) }
        .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
        .clip(RoundedCornerShape(radius.dp)).background(Panel)) {
        if (loaded != null) Image(loaded.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Artwork(url, Modifier.fillMaxSize())
    }
}

// The full player is drawn above the scaffold. Consume touches in the covered scaffold before its
// invisible buttons see them, including during the first and last frame of the transition.
internal fun Modifier.blockCoveredPlayerInput(covered: Boolean): Modifier = pointerInput(covered) {
    if (!covered) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

@Composable
internal fun PlayerMarqueeText(text: String, modifier: Modifier = Modifier, reduceMotion: Boolean = false,
    color: Color = Color.White, fontSize: TextUnit = 22.sp, fontWeight: FontWeight = FontWeight.Bold) {
    Text(text, modifier.then(if (reduceMotion) Modifier else Modifier.basicMarquee(iterations = Int.MAX_VALUE,
        repeatDelayMillis = 1_500, initialDelayMillis = 1_200, velocity = 22.dp)), color = color,
        fontSize = fontSize, fontWeight = fontWeight, maxLines = 1, softWrap = false, overflow = if (reduceMotion) TextOverflow.Ellipsis else TextOverflow.Clip)
}

@Composable
internal fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun disabled() = runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f }.getOrDefault(false)
    var reduced by remember(resolver) { mutableStateOf(disabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { reduced = disabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

internal fun interpolateCoverBounds(mini: Rect, full: Rect, progress: Float): Rect {
    val p = progress.coerceIn(0f, 1f)
    return Rect(mini.left + (full.left - mini.left) * p, mini.top + (full.top - mini.top) * p,
        mini.right + (full.right - mini.right) * p, mini.bottom + (full.bottom - mini.bottom) * p)
}

internal fun shouldDismissPlayer(offsetPx: Float, velocityPx: Float, density: Float): Boolean =
    density > 0 && offsetPx.isFinite() && velocityPx.isFinite() &&
        (offsetPx >= 110f * density || (offsetPx >= 28f * density && velocityPx >= 850f * density))

/** Take a downward drag at the top; hand an upward remainder back to the content scroll. */
internal fun playerDismissScrollConsumption(offsetPx: Float, availableY: Float, atTop: Boolean): Float = when {
    !offsetPx.isFinite() || !availableY.isFinite() -> 0f
    availableY > 0f && (offsetPx > 0f || atTop) -> availableY
    availableY < 0f && offsetPx > 0f -> maxOf(availableY, -offsetPx)
    else -> 0f
}
