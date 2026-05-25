package com.authenticity.ui.components

import android.graphics.Paint
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.authenticity.model.ChallengeStep
import com.authenticity.model.HologramRegion
import com.authenticity.ui.theme.AuthenticityBlueLight
import com.authenticity.ui.theme.AuthenticityGold
import com.authenticity.ui.theme.AuthenticityGreenLight

/**
 * DocumentOverlay
 *
 * Overlay dessiné par-dessus le preview caméra.
 * - Zone semi-transparente sauf la fenêtre document
 * - Coins animés
 * - Animation de scan pendant l'analyse
 * - Mise en avant des zones hologramme pendant les étapes d'inclinaison
 */
@Composable
fun DocumentOverlay(
    isDocumentDetected: Boolean,
    currentStep: ChallengeStep,
    hologramRegions: List<HologramRegion> = emptyList(),
    showHologramFocus: Boolean = false,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "overlay")

    val cornerAlpha by infiniteTransition.animateFloat(
        initialValue = 0.6f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = EaseInOut),
            repeatMode = RepeatMode.Reverse
        ),
        label = "cornerAlpha"
    )

    val scanProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "scan"
    )

    val hologramPulse by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = EaseInOut),
            repeatMode = RepeatMode.Reverse
        ),
        label = "hologramPulse"
    )

    val cornerColor = when {
        currentStep == ChallengeStep.ANALYZING -> AuthenticityGold
        currentStep == ChallengeStep.DONE -> AuthenticityGreenLight
        isDocumentDetected -> AuthenticityGreenLight
        else -> AuthenticityBlueLight
    }

    val isTiltStep = currentStep == ChallengeStep.TILT_LEFT || currentStep == ChallengeStep.TILT_RIGHT
    val hologramFocusActive = isTiltStep && showHologramFocus && hologramRegions.isNotEmpty()
    val textPaint = remember {
        Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.rgb(249, 168, 37)
            textSize = 40f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT_BOLD, android.graphics.Typeface.BOLD)
            setShadowLayer(12f, 0f, 0f, android.graphics.Color.argb(160, 0, 0, 0))
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val canvasWidth = size.width
        val canvasHeight = size.height

        val windowWidth = canvasWidth * 0.85f
        val windowHeight = windowWidth / 1.585f
        val windowLeft = (canvasWidth - windowWidth) / 2f
        val windowTop = (canvasHeight - windowHeight) / 2.2f

        val path = Path().apply {
            addRect(Rect(0f, 0f, canvasWidth, canvasHeight))
            addRoundRect(
                RoundRect(
                    rect = Rect(windowLeft, windowTop, windowLeft + windowWidth, windowTop + windowHeight),
                    cornerRadius = CornerRadius(12.dp.toPx())
                )
            )
            fillType = PathFillType.EvenOdd
        }
        drawPath(path, color = Color.Black.copy(alpha = 0.6f))

        val frameColor = cornerColor.copy(alpha = cornerAlpha)
        drawRoundRect(
            color = frameColor,
            topLeft = Offset(windowLeft, windowTop),
            size = Size(windowWidth, windowHeight),
            cornerRadius = CornerRadius(12.dp.toPx()),
            style = Stroke(width = 2.dp.toPx())
        )

        drawStyledCorners(
            windowLeft,
            windowTop,
            windowWidth,
            windowHeight,
            cornerColor.copy(alpha = cornerAlpha)
        )

        if (currentStep == ChallengeStep.ANALYZING) {
            val scanY = windowTop + windowHeight * scanProgress
            drawLine(
                color = AuthenticityGold.copy(alpha = 0.8f),
                start = Offset(windowLeft + 16.dp.toPx(), scanY),
                end = Offset(windowLeft + windowWidth - 16.dp.toPx(), scanY),
                strokeWidth = 2.dp.toPx()
            )
        }

        if (hologramFocusActive) {
            drawHologramRegions(
                regions = hologramRegions,
                left = windowLeft,
                top = windowTop,
                width = windowWidth,
                height = windowHeight,
                pulse = hologramPulse
            )
            drawContext.canvas.nativeCanvas.drawText(
                "Hologram activity detected",
                windowLeft + 10.dp.toPx(),
                windowTop - 14.dp.toPx(),
                textPaint.apply {
                    alpha = (255 * hologramPulse).toInt().coerceIn(90, 255)
                }
            )
        }

        when (currentStep) {
            ChallengeStep.TILT_LEFT -> drawTiltArrow(windowLeft, windowTop, windowWidth, windowHeight, true, AuthenticityGold)
            ChallengeStep.TILT_RIGHT -> drawTiltArrow(windowLeft, windowTop, windowWidth, windowHeight, false, AuthenticityGold)
            else -> {}
        }
    }
}

private fun DrawScope.drawStyledCorners(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    color: Color
) {
    val cornerLen = 32.dp.toPx()
    val strokeWidth = 4.dp.toPx()
    val radius = 12.dp.toPx()

    drawLine(color, Offset(left, top + radius), Offset(left, top + cornerLen), strokeWidth)
    drawLine(color, Offset(left + radius, top), Offset(left + cornerLen, top), strokeWidth)

    drawLine(color, Offset(left + width - cornerLen, top), Offset(left + width - radius, top), strokeWidth)
    drawLine(color, Offset(left + width, top + radius), Offset(left + width, top + cornerLen), strokeWidth)

    drawLine(color, Offset(left + width, top + height - cornerLen), Offset(left + width, top + height - radius), strokeWidth)
    drawLine(color, Offset(left + width - cornerLen, top + height), Offset(left + width - radius, top + height), strokeWidth)

    drawLine(color, Offset(left + cornerLen, top + height), Offset(left + radius, top + height), strokeWidth)
    drawLine(color, Offset(left, top + height - cornerLen), Offset(left, top + height - radius), strokeWidth)
}

private fun DrawScope.drawTiltArrow(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    toLeft: Boolean,
    color: Color
) {
    val centerY = top + height / 2f
    val arrowColor = color.copy(alpha = 0.9f)
    val strokeWidth = 3.dp.toPx()

    if (toLeft) {
        val startX = left - 48.dp.toPx()
        val endX = left - 12.dp.toPx()
        drawLine(arrowColor, Offset(startX, centerY), Offset(endX, centerY), strokeWidth)
        drawLine(arrowColor, Offset(startX + 14.dp.toPx(), centerY - 10.dp.toPx()), Offset(startX, centerY), strokeWidth)
        drawLine(arrowColor, Offset(startX + 14.dp.toPx(), centerY + 10.dp.toPx()), Offset(startX, centerY), strokeWidth)
    } else {
        val startX = left + width + 12.dp.toPx()
        val endX = left + width + 48.dp.toPx()
        drawLine(arrowColor, Offset(startX, centerY), Offset(endX, centerY), strokeWidth)
        drawLine(arrowColor, Offset(endX - 14.dp.toPx(), centerY - 10.dp.toPx()), Offset(endX, centerY), strokeWidth)
        drawLine(arrowColor, Offset(endX - 14.dp.toPx(), centerY + 10.dp.toPx()), Offset(endX, centerY), strokeWidth)
    }
}

private fun DrawScope.drawHologramRegions(
    regions: List<HologramRegion>,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    pulse: Float
) {
    val baseStroke = 2.dp.toPx()
    val highlightColor = AuthenticityGold.copy(alpha = 0.35f + 0.45f * pulse)
    val strokeColor = Color(0xFF7CF6E8).copy(alpha = 0.50f + 0.40f * pulse)

    regions.forEach { region ->
        val regionLeft = left + region.x.coerceIn(0f, 1f) * width
        val regionTop = top + region.y.coerceIn(0f, 1f) * height
        val regionWidth = (region.width.coerceIn(0.02f, 1f) * width).coerceAtLeast(12.dp.toPx())
        val regionHeight = (region.height.coerceIn(0.02f, 1f) * height).coerceAtLeast(8.dp.toPx())
        val strokeWidth = baseStroke + baseStroke * region.intensity.coerceIn(0f, 1f) * pulse

        drawRoundRect(
            color = highlightColor,
            topLeft = Offset(regionLeft, regionTop),
            size = Size(regionWidth, regionHeight),
            cornerRadius = CornerRadius(10.dp.toPx()),
            style = Stroke(width = strokeWidth)
        )
        drawRoundRect(
            color = strokeColor,
            topLeft = Offset(regionLeft - 2.dp.toPx(), regionTop - 2.dp.toPx()),
            size = Size(regionWidth + 4.dp.toPx(), regionHeight + 4.dp.toPx()),
            cornerRadius = CornerRadius(12.dp.toPx()),
            style = Stroke(width = 1.dp.toPx())
        )
    }
}
