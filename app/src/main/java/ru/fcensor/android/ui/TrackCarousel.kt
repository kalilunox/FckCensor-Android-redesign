package ru.fcensor.android.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/**
 * A three-card viewport. The caller supplies actual queue neighbours, including shuffle order.
 * Keys must distinguish queue occurrences (index + media URI), rather than only track IDs.
 * [gestureResetKey] should change when playback pauses or the queue/order changes.
 * This component only requests a queue selection; it never starts or pauses playback.
 */
@Composable
internal fun TrackCarousel(
    currentKey: Any,
    previousKey: Any?,
    nextKey: Any?,
    modifier: Modifier = Modifier,
    gestureResetKey: Any? = null,
    enabled: Boolean = true,
    reduceMotion: Boolean = false,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    content: @Composable (relativePosition: Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current.density
    var widthPx by remember { mutableIntStateOf(0) }
    var offsetPx by remember { mutableFloatStateOf(0f) }
    var committing by remember { mutableStateOf(false) }
    var foreground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var animationJob by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    val identity = CarouselIdentity(currentKey, previousKey, nextKey, gestureResetKey, widthPx)
    val latestIdentity by rememberUpdatedState(identity)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestPrevious by rememberUpdatedState(onPrevious)
    val latestNext by rememberUpdatedState(onNext)

    fun resetGesture() {
        generation++
        animationJob?.cancel()
        animationJob = null
        offsetPx = 0f
        committing = false
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> foreground = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                    foreground = false
                    resetGesture()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            resetGesture()
        }
    }

    LaunchedEffect(identity, enabled, foreground, reduceMotion) { resetGesture() }

    fun settle(direction: Int) {
        animationJob?.cancel()
        val expected = latestIdentity
        val expectedGeneration = ++generation
        val allowed = latestEnabled && foreground && expected.widthPx > 0 &&
            ((direction == -1 && expected.previousKey != null) || (direction == 1 && expected.nextKey != null))
        val target = if (allowed) -direction * expected.widthPx.toFloat() else 0f
        committing = allowed
        animationJob = scope.launch {
            try {
                if (reduceMotion) offsetPx = target else animate(
                    initialValue = offsetPx,
                    targetValue = target,
                    animationSpec = if (allowed) tween(160, easing = FastOutSlowInEasing)
                    else spring(dampingRatio = 0.9f, stiffness = 550f)
                ) { value, _ -> offsetPx = value }
                if (!allowed || expectedGeneration != generation || expected != latestIdentity || !foreground || !latestEnabled) return@launch
                if (direction < 0) latestPrevious() else latestNext()

                // Keep the selected neighbour centred until the controller publishes its new item.
                // A no-op or rejected selection must still unlock the carousel.
                delay(650)
                if (expectedGeneration == generation && expected == latestIdentity) {
                    if (reduceMotion) offsetPx = 0f else animate(offsetPx, 0f, animationSpec = spring(dampingRatio = 0.9f, stiffness = 550f)) { value, _ -> offsetPx = value }
                }
            } finally {
                if (expectedGeneration == generation) committing = false
            }
        }
    }

    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { widthPx = it.width }
            .semantics {
                customActions = buildList {
                    if (previousKey != null) add(CustomAccessibilityAction("Предыдущая песня") {
                        if (enabled && foreground && !committing) { settle(-1); true } else false
                    })
                    if (nextKey != null) add(CustomAccessibilityAction("Следующая песня") {
                        if (enabled && foreground && !committing) { settle(1); true } else false
                    })
                }
            }
            .pointerInput(identity, enabled, foreground, reduceMotion) {
                if (!enabled || !foreground || widthPx <= 0) return@pointerInput
                val velocityTracker = VelocityTracker()
                var dragDistance = 0f
                var accepted = false
                detectHorizontalDragGestures(
                    onDragStart = {
                        accepted = !committing
                        if (accepted) {
                            animationJob?.cancel()
                            generation++
                            dragDistance = offsetPx
                            velocityTracker.resetTracking()
                        }
                    },
                    onHorizontalDrag = { change, amount ->
                        if (accepted) {
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            dragDistance += amount
                            offsetPx = when {
                                dragDistance > 0 && previousKey == null -> (dragDistance * 0.22f).coerceAtMost(widthPx * 0.18f)
                                dragDistance < 0 && nextKey == null -> (dragDistance * 0.22f).coerceAtLeast(-widthPx * 0.18f)
                                else -> dragDistance.coerceIn(-widthPx.toFloat(), widthPx.toFloat())
                            }
                        }
                    },
                    onDragCancel = { if (accepted) settle(0); accepted = false },
                    onDragEnd = {
                        if (accepted) {
                            settle(carouselReleaseTarget(offsetPx, velocityTracker.calculateVelocity().x,
                                widthPx.toFloat(), density, previousKey != null, nextKey != null))
                        }
                        accepted = false
                    }
                )
            }
    ) {
        for (relative in -1..1) {
            val itemKey = when (relative) { -1 -> previousKey; 1 -> nextKey; else -> currentKey }
            if (itemKey != null) key(relative, itemKey) {
                Box(
                    Modifier.fillMaxWidth()
                        .graphicsLayer { translationX = relative * widthPx + offsetPx }
                        .then(if (relative == 0) Modifier else Modifier.clearAndSetSemantics { })
                ) { content(relative) }
            }
        }
    }
}

private data class CarouselIdentity(
    val currentKey: Any,
    val previousKey: Any?,
    val nextKey: Any?,
    val resetKey: Any?,
    val widthPx: Int
)

/** Returns -1 for previous, +1 for next, or 0 for a cancelled/rebounded gesture. */
internal fun carouselReleaseTarget(
    offsetPx: Float,
    velocityPxPerSecond: Float,
    widthPx: Float,
    density: Float,
    hasPrevious: Boolean,
    hasNext: Boolean
): Int {
    if (!offsetPx.isFinite() || !velocityPxPerSecond.isFinite() || !widthPx.isFinite() ||
        !density.isFinite() || widthPx <= 0f || density <= 0f) return 0
    val distanceThreshold = min(widthPx * 0.25f, 80f * density)
    val fastEnough = abs(velocityPxPerSecond) >= 750f * density
    // A fast return of the finger cancels the gesture even after crossing the distance threshold.
    if (fastEnough && sign(velocityPxPerSecond) != sign(offsetPx)) return 0
    val committed = abs(offsetPx) >= distanceThreshold ||
        (fastEnough && abs(offsetPx) >= min(12f * density, widthPx * 0.15f))
    if (!committed) return 0
    return when {
        offsetPx > 0f && hasPrevious -> -1
        offsetPx < 0f && hasNext -> 1
        else -> 0
    }
}
