package dev.ruurd.photos.features.viewer.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The 2D finger drag that dismisses the viewer: the offset the pager follows, plus the spring that
 * returns it to rest when the release does not dismiss.
 *
 * It also holds the predictive-back state: that gesture is driven by the system's
 * `BackEventCompat` progress rather than finger deltas, so it keeps its own progress instead of
 * reusing [rawOffset].
 */
@Stable
internal class ViewerDragState(
    private val scope: CoroutineScope,
) {
    private var isActivelyDragging by mutableStateOf(false)
    private var rawOffset by mutableStateOf(Offset.Zero)
    private val settleOffset = Animatable(Offset.Zero, Offset.VectorConverter)
    private var settleJob: Job? = null

    private var predictiveBackActive by mutableStateOf(false)
    private var predictiveProgressRaw by mutableFloatStateOf(0f)
    private var predictiveGesture = 0
    private val predictiveSettle = Animatable(0f)
    private var predictiveSettleJob: Job? = null

    /** `+1f` when the gesture came from the left edge (viewer shifts right), `-1f` otherwise. */
    var predictiveShiftSign: Float = 1f
        private set

    val isDragging: Boolean get() = isActivelyDragging

    val isPredictiveBacking: Boolean get() = predictiveBackActive

    val predictiveProgress: Float
        get() = maxOf(predictiveProgressRaw, predictiveSettle.value)

    val offset: Offset
        get() = when {
            predictiveBackActive -> Offset.Zero
            isActivelyDragging -> rawOffset
            else -> settleOffset.value
        }

    val distanceY: Float get() = offset.y.coerceAtLeast(0f)

    val rawDragOffset: Offset get() = rawOffset

    /** `1f` at rest, shrinking to `0.55f` as the photo is pulled down or back is swiped. */
    val scale: Float
        get() = if (predictiveBackActive) {
            predictiveScaleFor(predictiveProgress)
        } else {
            (1f - (distanceY / 1400f)).coerceIn(0.55f, 1f)
        }

    val backdropAlpha: Float get() = if (predictiveBackActive) {
        predictiveBackdropAlphaFor(predictiveProgress)
    } else {
        (1f - (distanceY / 500f)).coerceIn(0f, 1f)
    }

    val chromeAlpha: Float get() = if (predictiveBackActive) {
        predictiveChromeAlphaFor(predictiveProgress)
    } else {
        (1f - (distanceY / 90f)).coerceIn(0f, 1f)
    }

    val predictiveScale: Float get() = predictiveScaleFor(predictiveProgress)

    val predictiveBackdropAlpha: Float get() = predictiveBackdropAlphaFor(predictiveProgress)

    fun beginPredictiveBack(shiftSign: Float) {
        predictiveGesture++
        predictiveShiftSign = shiftSign
        predictiveProgressRaw = 0f
        predictiveBackActive = true
        predictiveSettleJob?.cancel()
        predictiveSettleJob = scope.launch { predictiveSettle.snapTo(0f) }
    }

    fun updatePredictiveBack(progress: Float) {
        if (!predictiveBackActive) return
        predictiveProgressRaw = progress.coerceIn(0f, 1f)
    }

    /** Ends the gesture without animating, so [startClosing] can fly from the released frame. */
    fun endPredictiveBack() {
        predictiveGesture++
        predictiveSettleJob?.cancel()
        predictiveBackActive = false
        predictiveProgressRaw = 0f
    }

    /**
     * Springs an aborted predictive back away. The caller's own coroutine is already cancelled, so
     * this runs on [scope] instead.
     */
    fun settleBackFromPredictiveBack(onSettled: () -> Unit) {
        val gesture = predictiveGesture
        predictiveSettleJob?.cancel()
        predictiveSettleJob = scope.launch {
            predictiveSettle.snapTo(predictiveProgress)
            predictiveProgressRaw = 0f
            predictiveSettle.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
            // A new gesture took over while this was settling; it owns the state now.
            if (gesture != predictiveGesture) return@launch
            predictiveBackActive = false
            onSettled()
        }
    }

    fun beginDrag(fromTotal: Offset) {
        settleJob?.cancel()
        settleJob = null
        rawOffset = settleOffset.value + fromTotal
        isActivelyDragging = true
    }

    fun dragBy(delta: Offset) {
        rawOffset += delta
    }

    /** Cancels the return spring; used when the viewer starts closing instead. */
    fun cancelSettle() {
        settleJob?.cancel()
        settleJob = null
    }

    fun stopDragging() {
        isActivelyDragging = false
    }

    /** Springs the released offset back to rest, then reports it. */
    fun settleBack(onSettled: () -> Unit) {
        val releaseOffset = rawOffset
        settleJob?.cancel()
        settleJob = scope.launch {
            settleOffset.snapTo(releaseOffset)
            isActivelyDragging = false
            settleOffset.animateTo(
                targetValue = Offset.Zero,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
            onSettled()
        }
    }

    private fun predictiveScaleFor(progress: Float): Float = (1f - progress * PREDICTIVE_SCALE_DROP).coerceIn(0.55f, 1f)

    private fun predictiveBackdropAlphaFor(progress: Float): Float = (1f - progress).coerceIn(0f, 1f)

    private fun predictiveChromeAlphaFor(progress: Float): Float = (1f - progress * 3f).coerceIn(0f, 1f)
}

/** Matches the pull-down shrink at full progress (`1f` → `0.55f`). */
private const val PREDICTIVE_SCALE_DROP = 0.45f
