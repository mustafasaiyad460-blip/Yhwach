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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.ImperialGold
import com.example.ui.theme.ImperialGoldBright
import com.example.ui.theme.ImperialGoldGlow
import com.example.ui.theme.ObsidianVoid
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AlmightyEyeEmblem(
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    energyFlow: StateFlow<Float>? = null
) {
    val liveEnergy = if (isActive && energyFlow != null) {
        energyFlow.collectAsStateWithLifecycle().value
    } else {
        0f
    }

    val shimmer = if (isActive) {
        val infinite = rememberInfiniteTransition(label = "almightyEyeActive")
        val value by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "shimmer"
        )
        value
    } else {
        0.35f
    }

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = minOf(size.width, size.height) * 0.45f
        val energy = (0.20f + liveEnergy * 0.55f + shimmer * 0.16f).coerceIn(0.18f, 1f)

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
    isActive: Boolean,
    modifier: Modifier = Modifier,
    energyFlow: StateFlow<Float>? = null,
    secondaryEnergyFlow: StateFlow<Float>? = null
) {
    val primary = if (isActive && energyFlow != null) {
        energyFlow.collectAsStateWithLifecycle().value
    } else {
        0f
    }
    val secondary = if (isActive && secondaryEnergyFlow != null) {
        secondaryEnergyFlow.collectAsStateWithLifecycle().value
    } else {
        0f
    }
    val energy = maxOf(primary, secondary)

    val phase = if (isActive) {
        val infinite = rememberInfiniteTransition(label = "voiceBarsActive")
        val value by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(1050, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "barPhase"
        )
        value
    } else {
        0f
    }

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
