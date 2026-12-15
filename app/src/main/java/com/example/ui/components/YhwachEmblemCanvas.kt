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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import com.example.ui.theme.ImperialGold
import com.example.ui.theme.ImperialGoldBright
import com.example.ui.theme.ImperialGoldGlow
import com.example.ui.theme.ObsidianVoid
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AlmightyEyeEmblem(
    modifier: Modifier = Modifier,
    pulseIntensity: Float = 0f
) {
    val infinite = rememberInfiniteTransition(label = "almightyEye")
    val shimmer by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shimmer"
    )

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = minOf(size.width, size.height) * 0.45f
        val energy = (0.18f + pulseIntensity * 0.55f + shimmer * 0.18f).coerceIn(0.15f, 1f)

        // Outer golden glow
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(ImperialGoldGlow.copy(alpha = 0.42f * energy), Color.Transparent),
                center = Offset(cx, cy),
                radius = r * 1.2f
            ),
            radius = r * 1.2f,
            center = Offset(cx, cy)
        )

        // Almond eye outline
        val eyePath = Path().apply {
            moveTo(cx - r, cy)
            quadraticTo(cx, cy - r * 0.72f, cx + r, cy)
            quadraticTo(cx, cy + r * 0.72f, cx - r, cy)
            close()
        }
        drawPath(eyePath, color = ObsidianVoid)
        drawPath(eyePath, color = ImperialGoldBright, style = Stroke(width = r * 0.08f))

        // Golden iris ring
        val irisR = r * 0.42f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(ImperialGoldBright, ImperialGold, Color(0xFF4A310B)),
                center = Offset(cx, cy),
                radius = irisR
            ),
            radius = irisR,
            center = Offset(cx, cy)
        )

        // Iconic triple Almighty pupils
        val pupilR = irisR * 0.28f
        for (i in 0 until 3) {
            val angle = -PI / 2.0 + i * (2.0 * PI / 3.0)
            val px = cx + (irisR * 0.40f * cos(angle)).toFloat()
            val py = cy + (irisR * 0.40f * sin(angle)).toFloat()
            drawCircle(color = ObsidianVoid, radius = pupilR, center = Offset(px, py))
        }
    }
}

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
        val barCount = 4
        val gap = size.width * 0.12f
        val barW = (size.width - gap * (barCount - 1)) / barCount
        for (i in 0 until barCount) {
            val wave = if (isActive) {
                val base = 0.28f + 0.72f * energy.coerceIn(0f, 1f)
                val osc = 0.65f + 0.35f * sin(phase + i * 1.15f)
                (base * osc).coerceIn(0.20f, 1f)
            } else {
                0.28f + 0.14f * (i % 2)
            }
            val barH = size.height * wave
            val x = i * (barW + gap)
            val y = (size.height - barH) / 2f
            drawRoundRect(
                color = if (isActive) ImperialGoldBright else ImperialGold,
                topLeft = Offset(x, y),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f)
            )
        }
    }
}
