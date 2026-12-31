package com.gdrivestream.audio.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Calibrated physics and easing curves inspired by Mochy Music's motion language:
 * soft, lightly damped springs without harsh snap-backs and calm GPU-layer transitions.
 */
object GdsMotion {
    val SoftTapSpring = spring<Float>(
        dampingRatio = 0.86f,
        stiffness = 460f,
    )

    val SheetSpring = spring<Float>(
        dampingRatio = 0.92f,
        stiffness = 340f,
    )

    val CoverBreathSpring = spring<Float>(
        dampingRatio = 0.86f,
        stiffness = 230f,
    )

    val SquircleMorphSpring = spring<Dp>(
        dampingRatio = 0.84f,
        stiffness = 380f,
    )

    val CalmFadeTween = tween<Float>(
        durationMillis = 240,
        easing = FastOutSlowInEasing,
    )

    val CalmSlideTween = tween<androidx.compose.ui.unit.IntOffset>(
        durationMillis = 260,
        easing = FastOutSlowInEasing,
    )

    val CalmIntOffsetSpring = spring<androidx.compose.ui.unit.IntOffset>(
        dampingRatio = 0.90f,
        stiffness = 340f,
    )

    val CalmSizeSpring = spring<androidx.compose.ui.unit.IntSize>(
        dampingRatio = 0.88f,
        stiffness = 360f,
    )

    val ColorCrossfadeTween = tween<Color>(
        durationMillis = 680,
        easing = FastOutSlowInEasing,
    )
}

/**
 * Scales down subtly while pressed cleanly on the GPU graphicsLayer without relayout.
 */
fun Modifier.pressDetent(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.95f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = GdsMotion.SoftTapSpring,
        label = "pressDetent",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Minimalist sheet grabber bar inspired by Mochy-Music's SheetHandle:
 * rests as a soft horizontal pill, and bends smoothly into a shallow downward chevron
 * as [bend] advances from 0f to 1f purely inside draw-behind (zero recomposition during drag).
 */
@Composable
fun SheetGrabber(
    bend: () -> Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier
            .size(width = 40.dp, height = 18.dp)
            .drawWithCache {
                val path = Path()
                val stroke = Stroke(
                    width = 4.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val barHalf = 17.dp.toPx()
                val arrowHalf = 12.dp.toPx()
                val depthPx = 4.5.dp.toPx()
                onDrawBehind {
                    val b = bend().coerceIn(0f, 1f)
                    val half = lerp(barHalf, arrowHalf, b)
                    val depth = depthPx * b
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    path.reset()
                    path.moveTo(cx - half, cy - depth / 2f)
                    path.lineTo(cx, cy + depth / 2f)
                    path.lineTo(cx + half, cy - depth / 2f)
                    drawPath(path = path, color = color, style = stroke)
                }
            },
    )
}

/**
 * Soft slow-drifting radial pools behind the Now Playing stage — avoids flat linear
 * gradients and harsh outlines by dissolving smoothly into [baseColor].
 */
@Composable
fun AmbientBackdropWash(
    accentColor: Color,
    baseColor: Color,
    isLight: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val animatedAccent by animateColorAsState(
        targetValue = accentColor,
        animationSpec = GdsMotion.ColorCrossfadeTween,
        label = "ambientWashColor",
    )
    val inf = rememberInfiniteTransition(label = "ambientDrift")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 22_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ambientPhase",
    )

    Spacer(
        modifier = modifier.drawBehind {
            drawRect(baseColor)
            val driftScale = if (isPlaying) 1f else 0.35f
            val primaryAlpha = if (isLight) 0.14f else 0.30f
            val secondaryAlpha = if (isLight) 0.08f else 0.18f
            val r1 = size.maxDimension * 0.62f
            val r2 = size.maxDimension * 0.48f

            val c1 = Offset(
                x = size.width * (0.48f + 0.14f * sin(phase) * driftScale),
                y = size.height * (0.24f + 0.05f * sin(phase * 1.4f + 1.1f) * driftScale),
            )
            val c2 = Offset(
                x = size.width * (0.72f - 0.18f * sin(phase + 2.0f) * driftScale),
                y = size.height * (0.42f + 0.06f * sin(phase * 0.8f) * driftScale),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(animatedAccent.copy(alpha = primaryAlpha), Color.Transparent),
                    center = c1,
                    radius = r1,
                ),
                radius = r1,
                center = c1,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(animatedAccent.copy(alpha = secondaryAlpha), Color.Transparent),
                    center = c2,
                    radius = r2,
                ),
                radius = r2,
                center = c2,
            )
        },
    )
}

/**
 * Compact 3-bar living audio indicator that animates gently while [isPlaying] is true
 * and rests calmly when paused.
 */
@Composable
fun MiniEqualizerBars(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 12.dp,
) {
    val inf = rememberInfiniteTransition(label = "eqBars")
    val p1 by inf.animateFloat(
        initialValue = 0.28f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "eq1",
    )
    val p2 by inf.animateFloat(
        initialValue = 0.95f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "eq2",
    )
    val p3 by inf.animateFloat(
        initialValue = 0.42f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(tween(380, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "eq3",
    )
    val frac1 = if (isPlaying) p1 else 0.45f
    val frac2 = if (isPlaying) p2 else 0.78f
    val frac3 = if (isPlaying) p3 else 0.35f

    Spacer(
        modifier = modifier
            .width(14.dp)
            .height(maxHeight)
            .drawBehind {
                val barW = 2.6.dp.toPx()
                val gap = ((size.width - barW * 3f) / 2f).coerceAtLeast(1f)
                val radius = CornerRadius(barW / 2f, barW / 2f)
                val heights = floatArrayOf(frac1, frac2, frac3)
                for (i in 0..2) {
                    val bh = (size.height * heights[i]).coerceAtLeast(barW)
                    val x = i * (barW + gap)
                    val y = size.height - bh
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, y),
                        size = Size(barW, bh),
                        cornerRadius = radius,
                    )
                }
            },
    )
}
