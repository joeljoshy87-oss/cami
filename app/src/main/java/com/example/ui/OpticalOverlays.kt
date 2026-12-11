package com.example.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.CaptureProgress
import com.example.model.FocusPeakingMap
import com.example.model.formatDiopterToDistance
import com.example.ui.theme.CrimsonShutter
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.GraphiteBorder
import com.example.ui.theme.GraphitePanel
import com.example.ui.theme.LaserCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticalAmber
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

/**
 * Renders live Focus Peaking edges directly over the viewfinder canvas.
 */
@Composable
fun FocusPeakingOverlay(
    peakingMap: FocusPeakingMap?,
    modifier: Modifier = Modifier
) {
    if (peakingMap == null) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val cols = peakingMap.width
        val rows = peakingMap.height
        if (cols <= 0 || rows <= 0) return@Canvas
        val cellW = size.width / cols
        val cellH = size.height / rows
        val radius = (minOf(cellW, cellH) * 0.42f).coerceAtLeast(1.6f)
        val edges = peakingMap.edgeStrengths

        for (y in 0 until rows) {
            val rowOff = y * cols
            val cy = (y + 0.5f) * cellH
            for (x in 0 until cols) {
                val strength = edges[rowOff + x]
                if (strength > 0.14f) {
                    val cx = (x + 0.5f) * cellW
                    val color = if (strength > 0.65f) LaserCyan else LaserCyan.copy(alpha = strength * 0.85f)
                    drawCircle(
                        color = color,
                        radius = radius * (0.75f + strength * 0.45f),
                        center = Offset(cx, cy)
                    )
                }
            }
        }
    }
}

/**
 * Subtle precision rule-of-thirds and optical center crosshairs for framing macro & landscapes.
 */
@Composable
fun OpticalReticleOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val gridColor = Color.White.copy(alpha = 0.09f)
        val thirdW = size.width / 3f
        val thirdH = size.height / 3f
        drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1f)
        drawLine(gridColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1f)
        drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1f)
        drawLine(gridColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1f)

        // Minimal corner brackets at center optical zone
        val cx = size.width / 2f
        val cy = size.height / 2f
        val bracket = 14.dp.toPx()
        val gap = 26.dp.toPx()
        val reticleColor = LaserCyan.copy(alpha = 0.35f)
        // Left-Top
        drawLine(reticleColor, Offset(cx - gap, cy - gap), Offset(cx - gap + bracket, cy - gap), 2f)
        drawLine(reticleColor, Offset(cx - gap, cy - gap), Offset(cx - gap, cy - gap + bracket), 2f)
        // Right-Top
        drawLine(reticleColor, Offset(cx + gap, cy - gap), Offset(cx + gap - bracket, cy - gap), 2f)
        drawLine(reticleColor, Offset(cx + gap, cy - gap), Offset(cx + gap, cy - gap + bracket), 2f)
        // Left-Bottom
        drawLine(reticleColor, Offset(cx - gap, cy + gap), Offset(cx - gap + bracket, cy + gap), 2f)
        drawLine(reticleColor, Offset(cx - gap, cy + gap), Offset(cx - gap, cy + gap - bracket), 2f)
        // Right-Bottom
        drawLine(reticleColor, Offset(cx + gap, cy + gap), Offset(cx + gap - bracket, cy + gap), 2f)
        drawLine(reticleColor, Offset(cx + gap, cy + gap), Offset(cx + gap, cy + gap - bracket), 2f)
    }
}

/**
 * Tactile right-edge Vertical Optical Diopter Ruler.
 * Top = Macro / Near (1.0 fraction = max diopters), Bottom = Infinity (0.0 fraction = 0 diopters).
 * Supports interactive manual lens scrubbing and visualizes A–B focus brackets and active sweep.
 */
@Composable
fun OpticalDiopterRail(
    maxDiopters: Float,
    liveDiopter: Float,
    manualFraction: Float,
    isManualPreview: Boolean,
    nearBracketFrac: Float,
    farBracketFrac: Float,
    showBracketRange: Boolean,
    isCapturing: Boolean,
    activeSweepDiopter: Float,
    supportsManualFocus: Boolean,
    onScrubFraction: (Float) -> Unit,
    onMarkNear: () -> Unit,
    onMarkFar: () -> Unit,
    onResetFull: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeFrac = when {
        isCapturing && maxDiopters > 0f -> (activeSweepDiopter / maxDiopters).coerceIn(0f, 1f)
        isManualPreview -> manualFraction
        maxDiopters > 0f -> (liveDiopter / maxDiopters).coerceIn(0f, 1f)
        else -> 0.5f
    }
    val smoothFrac by animateFloatAsState(
        targetValue = activeFrac,
        animationSpec = spring(stiffness = 380f),
        label = "diopter_pos"
    )

    val displayDiopter = if (isCapturing) activeSweepDiopter else if (isManualPreview) manualFraction * maxDiopters else liveDiopter

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(ObsidianVoid.copy(alpha = 0.72f))
            .border(1.dp, GraphiteBorder.copy(alpha = 0.7f), RoundedCornerShape(22.dp))
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "NEAR",
            style = MaterialTheme.typography.labelSmall,
            color = OpticalAmber
        )

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .width(42.dp)
                .height(176.dp)
                .testTag("diopter_focus_rail")
                .pointerInput(supportsManualFocus, isCapturing) {
                    if (!supportsManualFocus || isCapturing) return@pointerInput
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val yRatio = (change.position.y / size.height).coerceIn(0f, 1f)
                        onScrubFraction(1f - yRatio)
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackX = size.width * 0.5f
                val padY = 8.dp.toPx()
                val usableH = size.height - padY * 2f

                // Track rail
                drawRoundRect(
                    color = GraphiteBorder,
                    topLeft = Offset(trackX - 2.dp.toPx(), padY),
                    size = Size(4.dp.toPx(), usableH),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                )

                // A–B bracket highlight span
                if (showBracketRange) {
                    val hiFrac = maxOf(nearBracketFrac, farBracketFrac).coerceIn(0f, 1f)
                    val loFrac = minOf(nearBracketFrac, farBracketFrac).coerceIn(0f, 1f)
                    val topY = padY + (1f - hiFrac) * usableH
                    val botY = padY + (1f - loFrac) * usableH
                    drawRoundRect(
                        brush = Brush.verticalGradient(listOf(OpticalAmber, LaserCyan)),
                        topLeft = Offset(trackX - 3.dp.toPx(), topY),
                        size = Size(6.dp.toPx(), (botY - topY).coerceAtLeast(4.dp.toPx())),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }

                // Precision optical tick marks
                val ticks = 12
                for (i in 0..ticks) {
                    val y = padY + (i.toFloat() / ticks) * usableH
                    val isMajor = i % 3 == 0
                    val len = if (isMajor) 10.dp.toPx() else 5.dp.toPx()
                    drawLine(
                        color = if (isMajor) Color.White.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.25f),
                        start = Offset(trackX - len - 5.dp.toPx(), y),
                        end = Offset(trackX - 5.dp.toPx(), y),
                        strokeWidth = if (isMajor) 1.5f else 1f
                    )
                }

                // Active focal plane needle
                val needleY = padY + (1f - smoothFrac) * usableH
                val needleColor = when {
                    isCapturing -> LaserCyan
                    isManualPreview -> OpticalAmber
                    else -> EmeraldSignal
                }
                drawCircle(
                    color = needleColor.copy(alpha = 0.28f),
                    radius = 12.dp.toPx(),
                    center = Offset(trackX, needleY)
                )
                drawCircle(
                    color = needleColor,
                    radius = 6.dp.toPx(),
                    center = Offset(trackX, needleY)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "∞",
            style = MaterialTheme.typography.titleSmall,
            color = LaserCyan
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Live optical distance readout
        Text(
            text = formatDiopterToDistance(displayDiopter),
            style = MaterialTheme.typography.labelMedium,
            color = TextPrimary
        )

        if (supportsManualFocus && !isCapturing) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MiniRailButton(
                    label = "A",
                    accent = OpticalAmber,
                    testTag = "mark_near_a_button",
                    onClick = onMarkNear
                )
                MiniRailButton(
                    label = "B",
                    accent = LaserCyan,
                    testTag = "mark_far_b_button",
                    onClick = onMarkFar
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            MiniRailButton(
                label = stringResource(R.string.reset_full_range),
                accent = TextSecondary,
                testTag = "reset_full_focus_button",
                onClick = onResetFull
            )
        }
    }
}

@Composable
private fun MiniRailButton(
    label: String,
    accent: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = GraphitePanel.copy(alpha = 0.9f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .testTag(testTag)
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
        )
    }
}

/**
 * Precision concentric optical shutter button with animated capture sweep ring.
 */
@Composable
fun PrecisionShutterButton(
    isCapturing: Boolean,
    progressFraction: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animatedProgress by animateFloatAsState(
        targetValue = if (isCapturing) progressFraction else 0f,
        animationSpec = spring(stiffness = 280f),
        label = "shutter_ring"
    )
    val cdText = if (isCapturing) stringResource(R.string.cancel_capture_cd) else stringResource(R.string.capture_shutter_cd)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(82.dp)
            .minimumInteractiveComponentSize()
            .testTag("capture_shutter_button")
            .semantics { contentDescription = cdText }
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeW = 4.dp.toPx()
            val inset = strokeW / 2f + 2.dp.toPx()
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)

            // Base metallic ring
            drawArc(
                color = if (isCapturing) GraphiteBorder else Color.White.copy(alpha = 0.85f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeW)
            )

            // Live sweeping cyan/amber progress arc
            if (isCapturing) {
                drawArc(
                    brush = Brush.sweepGradient(listOf(LaserCyan, OpticalAmber, LaserCyan)),
                    startAngle = -90f,
                    sweepAngle = (animatedProgress * 360f).coerceAtLeast(18f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokeW + 1.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        // Inner core button
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(if (isCapturing) 56.dp else 64.dp)
                .clip(CircleShape)
                .background(
                    brush = if (isCapturing) {
                        Brush.radialGradient(listOf(CrimsonShutter, Color(0xFFB71C32)))
                    } else {
                        Brush.linearGradient(listOf(LaserCyan, Color(0xFF00B8D4)))
                    }
                )
        ) {
            if (isCapturing) {
                Icon(
                    imageVector = Icons.Default.Stop,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            } else {
                // Inner optical lens ring accent
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .border(2.dp, ObsidianVoid.copy(alpha = 0.75f), CircleShape)
                )
            }
        }
    }
}

/**
 * Floating real-time pipelined capture telemetry card.
 */
@Composable
fun LiveCaptureTelemetryCard(
    progress: CaptureProgress,
    modifier: Modifier = Modifier
) {
    Surface(
        color = ObsidianVoid.copy(alpha = 0.86f),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, LaserCyan.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = progress.stageLabel.ifBlank { "Fusing focal planes" },
                    style = MaterialTheme.typography.titleSmall,
                    color = LaserCyan
                )
                Text(
                    text = String.format(Locale.US, "%.1fs", progress.elapsedMs / 1000f),
                    style = MaterialTheme.typography.labelMedium,
                    color = OpticalAmber
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            LinearProgressIndicator(
                progress = { progress.fraction },
                color = LaserCyan,
                trackColor = GraphiteBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "SLICE ${progress.currentSlice}/${progress.totalSlices}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextPrimary
                )
                Text(
                    text = "CAP ${progress.framesCaptured} • FUSED ${progress.framesFused}/${progress.totalFramesTarget}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
                if (!progress.isImporting) {
                    Text(
                        text = formatDiopterToDistance(progress.activeDiopter),
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldSignal
                    )
                }
            }
        }
    }
}
