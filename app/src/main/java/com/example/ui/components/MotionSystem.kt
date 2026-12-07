package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * LibreSave Motion System — 10 native Jetpack Compose motion rules:
 * 1. Scale-and-fade entrance (never from 0)
 * 2. Button press feedback (0.97f scale via graphicsLayer)
 * 3. Shake on validation error (360ms horizontal keyframe + haptic)
 * 4. Direction-aware slide transitions
 * 5. Spring-driven accordion with GPU-only chevron rotation
 * 6. Strict transform-only (graphicsLayer) motion
 * 7. Instant theme/palette snap (no slow color fades during theme switch)
 * 8. Tooltip warm-window group timing (450ms first, 0ms within 1500ms)
 * 9. Velocity-inherited horizontal spring swipe
 * 10. Rubber-band overscroll resistance on horizontal carousels
 */

// --- Rule 7: Theme Switching Instant Snap ---
val LocalIsThemeSwitching = compositionLocalOf { false }

@Composable
fun tactileAnimateColorAsState(
    targetValue: Color,
    label: String = "tactile_color"
): State<Color> {
    val isSwitching = LocalIsThemeSwitching.current
    return animateColorAsState(
        targetValue = targetValue,
        animationSpec = if (isSwitching) snap() else tween(160, easing = FastOutSlowInEasing),
        label = label
    )
}

// --- Rule 1: Scale-and-Fade Entrance (Never From 0) ---
fun Modifier.tactileEntrance(delayMs: Int = 0): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (delayMs > 0) delay(delayMs.toLong())
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
        )
    }
    this.graphicsLayer {
        val p = progress.value
        alpha = p
        val s = 0.97f + (0.03f * p)
        scaleX = s
        scaleY = s
    }
}

@Composable
fun TactileAnimatedVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = scaleIn(
            initialScale = 0.97f,
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
        ) + fadeIn(animationSpec = tween(durationMillis = 180)),
        exit = scaleOut(
            targetScale = 0.97f,
            animationSpec = tween(durationMillis = 140, easing = FastOutLinearInEasing)
        ) + fadeOut(animationSpec = tween(durationMillis = 120)),
        content = content
    )
}

// --- Rule 2: Button Press Feedback (0.97f GPU Scale) ---
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.97f
): Modifier = composed {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        label = "press_scale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun TactileButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        modifier = modifier.pressScale(interactionSource),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content
    )
}

@Composable
fun TactileTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.filledTonalShape,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.pressScale(interactionSource),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content
    )
}

@Composable
fun TactileOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.outlinedShape,
    border: BorderStroke? = ButtonDefaults.outlinedButtonBorder(enabled),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.pressScale(interactionSource),
        enabled = enabled,
        shape = shape,
        border = border,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content
    )
}

// --- Rule 3: Validation Error Shake (360ms Keyframes + Haptic) ---
class ShakeController {
    var triggerCount by mutableStateOf(0)
        private set

    fun shake() {
        triggerCount++
    }
}

@Composable
fun rememberShakeController(): ShakeController = remember { ShakeController() }

fun Modifier.shakeOnError(controller: ShakeController): Modifier = composed {
    val offsetX = remember { Animatable(0f) }
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(controller.triggerCount) {
        if (controller.triggerCount == 0) return@LaunchedEffect
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val px8 = with(density) { 8.dp.toPx() }
        val px6 = with(density) { 6.dp.toPx() }
        val px3 = with(density) { 3.dp.toPx() }
        offsetX.snapTo(0f)
        offsetX.animateTo(
            targetValue = 0f,
            animationSpec = keyframes {
                durationMillis = 360
                -px8 at 54
                px8 at 108
                -px6 at 162
                px6 at 216
                -px3 at 270
                px3 at 316
                0f at 360
            }
        )
    }

    this.graphicsLayer {
        translationX = offsetX.value
    }
}

// --- Rule 4: Direction-Aware Slide Transitions ---
@Composable
fun <T> DirectionalSlideContent(
    targetState: T,
    direction: Int, // +1 forward/next, -1 back/previous
    modifier: Modifier = Modifier,
    label: String = "directional_slide",
    content: @Composable (T) -> Unit
) {
    val dir = if (direction >= 0) 1 else -1
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            (slideInHorizontally(
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                initialOffsetX = { fullWidth -> (fullWidth * 0.22f * dir).roundToInt() }
            ) + fadeIn(tween(180))) togetherWith (slideOutHorizontally(
                animationSpec = tween(160, easing = FastOutLinearInEasing),
                targetOffsetX = { fullWidth -> (-fullWidth * 0.14f * dir).roundToInt() }
            ) + fadeOut(tween(120)))
        },
        label = label,
        content = { state -> content(state) }
    )
}

// --- Rule 5: Spring Accordion + GPU Chevron Rotation ---
@Composable
fun TactileAccordion(
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    headerContent: @Composable RowScope.() -> Unit,
    bodyContent: @Composable () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "accordion_chevron"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
    ) {
        Surface(
            onClick = onToggle,
            color = Color.Transparent,
            interactionSource = interactionSource,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                headerContent()
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            }
        }
        if (expanded) {
            bodyContent()
        }
    }
}

// --- Rule 8: Tooltip Warm-Window Group Timing ---
class TooltipGroupState {
    var lastDismissedMillis by mutableLongStateOf(0L)

    fun isWarm(nowMillis: Long = System.currentTimeMillis()): Boolean =
        lastDismissedMillis > 0L && (nowMillis - lastDismissedMillis) <= 1500L

    fun markDismissed(nowMillis: Long = System.currentTimeMillis()) {
        lastDismissedMillis = nowMillis
    }
}

val LocalTooltipGroupState = compositionLocalOf { TooltipGroupState() }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TactileTooltip(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val group = LocalTooltipGroupState.current
    val scope = rememberCoroutineScope()
    var showTooltip by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.combinedClickable(
            onClick = {
                if (onClick != null) {
                    onClick()
                } else {
                    scope.launch {
                        if (!group.isWarm()) delay(120L)
                        showTooltip = true
                        delay(2600L)
                        if (showTooltip) {
                            showTooltip = false
                            group.markDismissed()
                        }
                    }
                }
            },
            onLongClick = {
                scope.launch {
                    if (!group.isWarm()) delay(450L)
                    showTooltip = true
                    delay(2800L)
                    if (showTooltip) {
                        showTooltip = false
                        group.markDismissed()
                    }
                }
            }
        )
    ) {
        content()
        if (showTooltip) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, -84),
                onDismissRequest = {
                    showTooltip = false
                    group.markDismissed()
                },
                properties = PopupProperties(focusable = false)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    tonalElevation = 4.dp,
                    shadowElevation = 6.dp,
                    modifier = Modifier.tactileEntrance()
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

// --- Rule 9: Velocity-Inherited Horizontal Spring Swipe ---
fun Modifier.velocitySpringSwipe(
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
    thresholdDp: Float = 72f
): Modifier = composed {
    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thresholdPx = with(density) { thresholdDp.dp.toPx() }
    val maxPullPx = with(density) { 96.dp.toPx() }

    this
        .pointerInput(onSwipeLeft, onSwipeRight) {
            val tracker = VelocityTracker()
            detectHorizontalDragGestures(
                onDragStart = { tracker.resetTracking() },
                onHorizontalDrag = { change, dragAmount ->
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val next = (offsetX.value + dragAmount * 0.6f).coerceIn(-maxPullPx, maxPullPx)
                    scope.launch { offsetX.snapTo(next) }
                },
                onDragEnd = {
                    val vx = tracker.calculateVelocity().x
                    val cur = offsetX.value
                    val triggeredLeft = cur <= -thresholdPx || vx <= -850f
                    val triggeredRight = cur >= thresholdPx || vx >= 850f
                    if (triggeredLeft) {
                        onSwipeLeft()
                    } else if (triggeredRight) {
                        onSwipeRight()
                    }
                    scope.launch {
                        offsetX.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            ),
                            initialVelocity = vx * 0.25f
                        )
                    }
                },
                onDragCancel = {
                    scope.launch {
                        offsetX.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        )
                    }
                }
            )
        }
        .graphicsLayer {
            translationX = offsetX.value
        }
}

// --- Rule 10: Rubber-Band Overscroll Resistance for Horizontal Carousels ---
fun Modifier.rubberBandOverscroll(maxPullDp: Float = 28f): Modifier = composed {
    val overscrollX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxPullPx = with(density) { maxPullDp.dp.toPx() }

    val connection = remember(maxPullPx) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (source == NestedScrollSource.UserInput && abs(available.x) > 0.5f) {
                    val raw = overscrollX.value + available.x * 0.35f
                    // Progressive hyperbolic damping: resists harder as pull approaches maxPullPx
                    val damped = sign(raw) * (maxPullPx * abs(raw)) / (maxPullPx + abs(raw))
                    scope.launch { overscrollX.snapTo(damped) }
                    return Offset(available.x, 0f)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (abs(overscrollX.value) > 0.5f) {
                    overscrollX.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                }
                return Velocity.Zero
            }
        }
    }

    this
        .nestedScroll(connection)
        .graphicsLayer {
            translationX = overscrollX.value
        }
}
