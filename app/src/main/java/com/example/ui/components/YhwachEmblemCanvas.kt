package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.example.ui.theme.ImperialGold
import com.example.ui.theme.ImperialGoldBright
import com.example.ui.theme.ImperialGoldGlow
import com.example.ui.theme.ObsidianVoid
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Radiant golden Almighty Star-Eye emblem matching the Yhwach top-left sigil.
 */
@Composable
fun AlmightyEyeEmblem(
    modifier: Modifier = Modifier,
    pulseIntensity: Float = 0f
) {
    val infinite = rememberInfiniteTransition(label = "almightyEye")
    val glowPulse by infinite.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glowPulse"
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val radius = size.minDimension * 0.48f

        // Soft golden radiance behind the sigil
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    ImperialGoldGlow.copy(alpha = (0.48f + pulseIntensity * 0.3f).coerceAtMost(0.85f)),
                    Color.Transparent
                ),
                center = Offset(cx, cy),
                radius = radius * 1.15f * glowPulse
            ),
            radius = radius * 1.15f * glowPulse,
            center = Offset(cx, cy)
        )

        // Fine sunburst rays radiating behind the eye
        val rayAngles = listOf(-60f, -40f, -24f, 24f, 40f, 60f, 120f, 140f, 156f, -156f, -140f, -120f)
        for (deg in rayAngles) {
            val rad = deg * PI.toFloat() / 180f
            val inner = radius * 0.38f
            val outer = radius * 0.78f
            drawLine(
                color = ImperialGold.copy(alpha = 0.65f),
                start = Offset(cx + cos(rad) * inner, cy + sin(rad) * inner),
                end = Offset(cx + cos(rad) * outer, cy + sin(rad) * outer),
                strokeWidth = size.minDimension * 0.018f,
                cap = StrokeCap.Round
            )
        }

        // Four sharp imperial star spikes (vertical + horizontal)
        val starPath = Path().apply {
            moveTo(cx, cy - radius) // top
            lineTo(cx + radius * 0.14f, cy - radius * 0.18f)
            lineTo(cx + radius, cy) // right
            lineTo(cx + radius * 0.14f, cy + radius * 0.18f)
            lineTo(cx, cy + radius) // bottom
            lineTo(cx - radius * 0.14f, cy + radius * 0.18f)
            lineTo(cx - radius, cy) // left
            lineTo(cx - radius * 0.14f, cy - radius * 0.18f)
            close()
        }
        drawPath(
            path = starPath,
            brush = Brush.radialGradient(
                colors = listOf(Color.White, ImperialGoldBright, ImperialGold),
                center = Offset(cx, cy),
                radius = radius
            )
        )

        // Almond eye contour
        val eyeHalfW = radius * 0.56f
        val eyeHalfH = radius * 0.28f
        val eyePath = Path().apply {
            moveTo(cx - eyeHalfW, cy)
            quadraticTo(cx, cy - eyeHalfH * 1.45f, cx + eyeHalfW, cy)
            quadraticTo(cx, cy + eyeHalfH * 1.45f, cx - eyeHalfW, cy)
            close()
        }
        drawPath(path = eyePath, color = ObsidianVoid)
        drawPath(
            path = eyePath,
            color = ImperialGoldBright,
            style = Stroke(width = size.minDimension * 0.045f)
        )

        // Glowing golden pupil ring inside the Almighty Eye
        drawCircle(
            color = ImperialGoldBright,
            radius = radius * 0.16f,
            center = Offset(cx, cy),
            style = Stroke(width = size.minDimension * 0.045f)
        )
    }
}

/**
 * Five-bar golden audio equalizer icon matching the Online & Voice On indicators.
 */
@Composable
fun GoldenVoiceBars(
    energy: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "voiceBars")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "barPhase"
    )

    Canvas(modifier = modifier) {
        val barHeights = listOf(0.32f, 0.65f, 1.0f, 0.65f, 0.32f)
        val spacing = size.width / (barHeights.size + 1)
        val strokeW = (size.width * 0.11f).coerceAtLeast(3f)

        barHeights.forEachIndexed { idx, baseFraction ->
            val dynamicMod = if (isActive) {
                val wave = 0.5f + 0.5f * sin(phase + idx * 1.15f)
                (baseFraction * (0.45f + 0.55f * wave) + energy * 0.45f).coerceIn(0.22f, 1f)
            } else {
                baseFraction * 0.85f
            }
            val barH = size.height * dynamicMod
            val x = spacing * (idx + 1)
            val topY = (size.height - barH) / 2f
            drawLine(
                color = if (isActive) ImperialGoldBright else ImperialGold,
                start = Offset(x, topY),
                end = Offset(x, topY + barH),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }
    }
}
