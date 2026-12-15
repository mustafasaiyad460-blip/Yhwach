package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AssistantState
import com.example.ui.theme.ErrorCrimson
import com.example.ui.theme.ImperialGoldBorder
import com.example.ui.theme.ImperialGoldBright
import com.example.ui.theme.ImperialGoldGlow
import com.example.ui.theme.ObsidianGlassCard
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.TextGoldLight
import com.example.ui.theme.TextWarmWhite
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.random.Random

/**
 * Preserves the exact visual design of the Yhwach portrait while adding:
 * 1. Anatomically aligned downward lower-lip mouth animation (anchored strictly under the
 *    mustache, never near the nose) driven in real time by speech amplitude.
 * 2. Organic natural eyelash & eyelid blinking aligned pixel-for-pixel to Yhwach's eyes
 *    using the identical ContentScale.Crop + Alignment.TopCenter projection math.
 */
@Composable
fun YhwachAnimatedPortraitBackdrop(
    assistantState: AssistantState,
    mouthAmplitude: Float,
    micEnergy: Float,
    blinkPulseCounter: Int,
    modifier: Modifier = Modifier
) {
    val painter = painterResource(id = R.drawable.img_yhwach_portrait)

    val smoothMouth by animateFloatAsState(
        targetValue = mouthAmplitude.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 55, easing = FastOutSlowInEasing),
        label = "yhwachLowerLipOpen"
    )

    val blinkAnim = remember { Animatable(0f) }

    // Natural organic idle/speaking blink loop
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(Random.nextLong(3_200L, 5_400L))
            blinkAnim.animateTo(1f, tween(durationMillis = 72, easing = FastOutLinearInEasing))
            delay(28L)
            blinkAnim.animateTo(0f, tween(durationMillis = 120, easing = FastOutSlowInEasing))
            // Occasional subtle double-blink
            if (Random.nextFloat() < 0.16f) {
                delay(160L)
                blinkAnim.animateTo(1f, tween(durationMillis = 68, easing = FastOutLinearInEasing))
                delay(24L)
                blinkAnim.animateTo(0f, tween(durationMillis = 115, easing = FastOutSlowInEasing))
            }
        }
    }

    // Immediate natural blink trigger during the 3-second offline Test Animation
    LaunchedEffect(blinkPulseCounter) {
        if (blinkPulseCounter > 0) {
            blinkAnim.animateTo(1f, tween(durationMillis = 75, easing = FastOutLinearInEasing))
            delay(36L)
            blinkAnim.animateTo(0f, tween(durationMillis = 125, easing = FastOutSlowInEasing))
        }
    }

    val infinite = rememberInfiniteTransition(label = "backdropGlow")
    val ambientShift by infinite.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.42f,
        animationSpec = infiniteRepeatable(
            animation = tween(3200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ambientShift"
    )

    val activeEnergy = maxOf(smoothMouth, micEnergy)

    Box(modifier = modifier.fillMaxSize()) {
        // Untouched Yhwach hero portrait artwork
        Image(
            painter = painter,
            contentDescription = stringResource(R.string.cd_yhwach_portrait),
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            modifier = Modifier.fillMaxSize()
        )

        // Precision facial animation overlay: renders ZERO pixels when idle & eyes open
        Canvas(modifier = Modifier.fillMaxSize()) {
            val intrinsic = painter.intrinsicSize
            val imgW = if (intrinsic.width.isFinite() && intrinsic.width > 0f) intrinsic.width else 1024f
            val imgH = if (intrinsic.height.isFinite() && intrinsic.height > 0f) intrinsic.height else 800f

            // Mirror Compose ContentScale.Crop + Alignment.TopCenter exactly
            val scale = maxOf(size.width / imgW, size.height / imgH)
            val renderedW = imgW * scale
            val renderedH = imgH * scale
            val offsetX = (size.width - renderedW) / 2f
            val offsetY = 0f

            fun mapPoint(u: Float, v: Float): Offset = Offset(
                x = offsetX + u * renderedW,
                y = offsetY + v * renderedH
            )

            // 1. Natural Eyelash & Eyelid Blink
            val blink = blinkAnim.value
            if (blink > 0.01f) {
                // Viewer's left eye (Yhwach's right eye)
                drawNaturalEyelidBlink(
                    center = mapPoint(0.493f, 0.172f),
                    eyeWidth = 0.062f * renderedW,
                    eyeHeight = 0.019f * renderedH,
                    tiltDegrees = 7.5f,
                    blinkProgress = blink
                )
                // Viewer's right eye (Yhwach's left eye)
                drawNaturalEyelidBlink(
                    center = mapPoint(0.579f, 0.188f),
                    eyeWidth = 0.044f * renderedW,
                    eyeHeight = 0.018f * renderedH,
                    tiltDegrees = 9.5f,
                    blinkProgress = blink
                )
            }

            // 2. Downward Lower-Lip Mouth Animation (anchored strictly below mustache, well below nose)
            if (smoothMouth > 0.025f) {
                drawDownwardLowerLipMouth(
                    upperLipAnchor = mapPoint(0.535f, 0.278f),
                    mouthWidth = 0.046f * renderedW,
                    maxDropHeight = 0.028f * renderedH,
                    tiltDegrees = 8.5f,
                    openAmount = smoothMouth
                )
            }
        }

        // Subtle golden reactive aura overlay when speaking, listening, or testing animation
        if (assistantState == AssistantState.SPEAKING ||
            assistantState == AssistantState.LISTENING ||
            smoothMouth > 0.05f
        ) {
            val auraAlpha = (ambientShift * 0.42f + activeEnergy * 0.34f).coerceIn(0.08f, 0.46f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                ImperialGoldGlow.copy(alpha = auraAlpha),
                                Color.Transparent
                            )
                        )
                    )
            )
        }

        // Top & bottom obsidian cinematic vignette so golden UI stays crisp and readable
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to ObsidianVoid.copy(alpha = 0.70f),
                        0.22f to Color.Transparent,
                        0.55f to ObsidianVoid.copy(alpha = 0.16f),
                        0.82f to ObsidianVoid.copy(alpha = 0.78f),
                        1.0f to ObsidianVoid.copy(alpha = 0.94f)
                    )
                )
        )
    }
}

/**
 * Draws an upper eyelid sweeping cleanly downward over the eye with dark upper eyelashes.
 */
private fun DrawScope.drawNaturalEyelidBlink(
    center: Offset,
    eyeWidth: Float,
    eyeHeight: Float,
    tiltDegrees: Float,
    blinkProgress: Float
) {
    rotate(degrees = tiltDegrees, pivot = center) {
        val halfW = eyeWidth / 2f
        val topY = center.y - eyeHeight * 0.58f
        val lidBottomY = topY + eyeHeight * 1.18f * blinkProgress
        val archLift = eyeHeight * 0.22f * (1f - blinkProgress)

        val lidPath = Path().apply {
            moveTo(center.x - halfW, center.y)
            quadraticTo(center.x, topY - eyeHeight * 0.25f, center.x + halfW, center.y)
            quadraticTo(center.x, lidBottomY - archLift, center.x - halfW, center.y)
            close()
        }

        drawPath(
            path = lidPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF6B4F40).copy(alpha = (0.94f * blinkProgress).coerceIn(0f, 0.96f)),
                    Color(0xFF917160).copy(alpha = (0.97f * blinkProgress).coerceIn(0f, 0.98f)),
                    Color(0xFF473128).copy(alpha = (0.96f * blinkProgress).coerceIn(0f, 0.98f))
                ),
                startY = topY,
                endY = lidBottomY + 2f
            )
        )

        // Sweeping dark eyelash curve descending with the eyelid edge
        val lashPath = Path().apply {
            moveTo(center.x - halfW * 1.04f, center.y)
            quadraticTo(center.x, lidBottomY + eyeHeight * 0.08f * blinkProgress, center.x + halfW * 1.04f, center.y)
        }
        drawPath(
            path = lashPath,
            color = Color(0xFF0C0809).copy(alpha = (0.92f * blinkProgress).coerceIn(0f, 0.95f)),
            style = Stroke(width = (eyeHeight * 0.22f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
        )
    }
}

/**
 * Draws the mouth opening strictly DOWNWARD from the lower lip below Yhwach's mustache,
 * keeping the upper lip anchor completely stationary so the nose/mustache never deform.
 */
private fun DrawScope.drawDownwardLowerLipMouth(
    upperLipAnchor: Offset,
    mouthWidth: Float,
    maxDropHeight: Float,
    tiltDegrees: Float,
    openAmount: Float
) {
    val drop = (maxDropHeight * openAmount).coerceAtLeast(1.5f)
    val halfW = (mouthWidth * (0.48f + 0.08f * openAmount))

    rotate(degrees = tiltDegrees, pivot = upperLipAnchor) {
        val leftCorner = Offset(upperLipAnchor.x - halfW, upperLipAnchor.y)
        val rightCorner = Offset(upperLipAnchor.x + halfW, upperLipAnchor.y)
        val lowerLipBottomY = upperLipAnchor.y + drop

        // 1. Dark interior mouth cavity expanding strictly downward from the stationary upper lip edge
        val cavityPath = Path().apply {
            moveTo(leftCorner.x, leftCorner.y)
            // Stationary upper lip contour right below mustache
            quadraticTo(upperLipAnchor.x, upperLipAnchor.y + drop * 0.08f, rightCorner.x, rightCorner.y)
            // Lower lip curve dropping downward smoothly with speech amplitude
            quadraticTo(upperLipAnchor.x, lowerLipBottomY + drop * 0.32f, leftCorner.x, leftCorner.y)
            close()
        }

        drawPath(
            path = cavityPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF14070A).copy(alpha = 0.96f),
                    Color(0xFF2D1016).copy(alpha = 0.95f),
                    Color(0xFF1A090C).copy(alpha = 0.96f)
                ),
                startY = upperLipAnchor.y,
                endY = lowerLipBottomY + drop * 0.3f
            )
        )

        // 2. Subtle upper teeth glint right underneath the fixed upper lip edge when mouth opens wider
        if (openAmount > 0.26f) {
            val teethAlpha = ((openAmount - 0.26f) * 0.72f).coerceIn(0f, 0.50f)
            val teethHeight = (drop * 0.24f).coerceAtMost(maxDropHeight * 0.16f)
            val teethPath = Path().apply {
                moveTo(upperLipAnchor.x - halfW * 0.58f, upperLipAnchor.y + 1f)
                lineTo(upperLipAnchor.x + halfW * 0.58f, upperLipAnchor.y + 1f)
                quadraticTo(
                    upperLipAnchor.x,
                    upperLipAnchor.y + teethHeight + 1.5f,
                    upperLipAnchor.x - halfW * 0.58f,
                    upperLipAnchor.y + 1f
                )
                close()
            }
            drawPath(
                path = teethPath,
                color = Color(0xFFE6D9D1).copy(alpha = teethAlpha)
            )
        }

        // 3. Lower lip skin rim moving downward with the jaw
        val lowerLipRim = Path().apply {
            moveTo(leftCorner.x + halfW * 0.14f, upperLipAnchor.y + drop * 0.20f)
            quadraticTo(
                upperLipAnchor.x,
                lowerLipBottomY + drop * 0.36f,
                rightCorner.x - halfW * 0.14f,
                upperLipAnchor.y + drop * 0.20f
            )
        }
        drawPath(
            path = lowerLipRim,
            color = Color(0xFFA68170).copy(alpha = (0.78f * openAmount).coerceIn(0.2f, 0.80f)),
            style = Stroke(width = (maxDropHeight * 0.15f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
        )

        // 4. Soft chin shadow just below the lowered lip
        drawOval(
            color = Color(0xFF2B1A15).copy(alpha = (0.42f * openAmount).coerceIn(0f, 0.42f)),
            topLeft = Offset(upperLipAnchor.x - halfW * 0.55f, lowerLipBottomY + drop * 0.22f),
            size = Size(width = halfW * 1.1f, height = (drop * 0.28f).coerceAtLeast(2f))
        )
    }
}

/**
 * Small, clear red error banner shown immediately on any API or network failure across all tabs.
 */
@Composable
fun YhwachErrorBanner(
    errorMessage: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = !errorMessage.isNullOrBlank(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Color(0xFF330A10).copy(alpha = 0.96f),
            border = BorderStroke(1.dp, ErrorCrimson),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("api_error_banner")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    tint = Color(0xFFFF7A85),
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFFFE5E8),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("dismiss_error_banner_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_dismiss_error),
                        tint = Color(0xFFFF9BA4),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/**
 * Compact offline "Test Animation" button placed directly below the avatar.
 * Triggers 3 seconds of local speech amplitude + eyelash blink simulation with no API call.
 */
@Composable
fun TestAnimationButton(
    isTesting: Boolean,
    amplitude: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (isTesting) ImperialGoldGlow.copy(alpha = 0.32f) else ObsidianGlassCard.copy(alpha = 0.88f),
        border = BorderStroke(
            width = if (isTesting) 1.3.dp else 1.dp,
            color = if (isTesting) ImperialGoldBright else ImperialGoldBorder
        ),
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag("test_animation_button")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (isTesting) {
                GoldenVoiceBars(
                    energy = amplitude,
                    isActive = true,
                    modifier = Modifier.size(width = 18.dp, height = 14.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = ImperialGoldBright,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = stringResource(
                    if (isTesting) R.string.action_testing_animation else R.string.action_test_animation
                ),
                style = MaterialTheme.typography.labelLarge,
                color = if (isTesting) ImperialGoldBright else TextGoldLight,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (isTesting) {
                Icon(
                    imageVector = Icons.Filled.Stop,
                    contentDescription = null,
                    tint = TextWarmWhite.copy(alpha = 0.85f),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
