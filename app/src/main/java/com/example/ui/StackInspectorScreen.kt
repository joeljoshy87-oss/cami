package com.example.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.model.StackRecord
import com.example.ui.theme.CrimsonShutter
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.GraphiteBorder
import com.example.ui.theme.GraphitePanel
import com.example.ui.theme.LaserCyan
import com.example.ui.theme.LaserCyanContainer
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticalAmber
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private enum class InspectorViewMode { STACKED, COMPARE, DEPTH_MAP }

private class LeftFractionClipShape(private val fraction: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val clipW = (size.width * fraction.coerceIn(0f, 1f))
        return Outline.Rectangle(Rect(0f, 0f, clipW, size.height))
    }
}

@Composable
fun StackInspectorScreen(
    record: StackRecord,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit
) {
    BackHandler(onBack = onBack)

    var viewMode by remember { mutableStateOf(InspectorViewMode.COMPARE) }
    var splitFraction by remember { mutableFloatStateOf(0.5f) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("inspector_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back_cd),
                        tint = TextPrimary
                    )
                }
                Column {
                    Text(
                        text = stringResource(R.string.inspector_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = "${record.modeLabel} • ${record.width}×${record.height}",
                        style = MaterialTheme.typography.labelSmall,
                        color = LaserCyan
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(
                    onClick = onShare,
                    modifier = Modifier.testTag("inspector_share_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Share,
                        contentDescription = stringResource(R.string.share_photo),
                        tint = LaserCyan
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("inspector_delete_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.delete_stack),
                        tint = CrimsonShutter
                    )
                }
            }
        }

        // Interactive Viewport (Zoomable + Draggable Split Curtain)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(ObsidianSurface)
                .border(1.dp, GraphiteBorder, RoundedCornerShape(20.dp))
                .clipToBounds()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (zoomScale * zoom).coerceIn(1f, 5f)
                        zoomScale = nextScale
                        if (nextScale <= 1.01f) {
                            panOffset = Offset.Zero
                        } else {
                            val maxX = (size.width * (nextScale - 1f)) / 2f
                            val maxY = (size.height * (nextScale - 1f)) / 2f
                            panOffset = Offset(
                                x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                            )
                        }
                    }
                }
        ) {
            val containerWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
            val imageModifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                    translationX = panOffset.x
                    translationY = panOffset.y
                }

            when (viewMode) {
                InspectorViewMode.STACKED -> {
                    AsyncImage(
                        model = File(record.stackedPath),
                        contentDescription = "Final focus stacked high-resolution image",
                        contentScale = ContentScale.Fit,
                        modifier = imageModifier
                    )
                }

                InspectorViewMode.DEPTH_MAP -> {
                    AsyncImage(
                        model = File(record.depthMapPath),
                        contentDescription = "Optical focal plane depth map",
                        contentScale = ContentScale.Fit,
                        modifier = imageModifier
                    )
                    // Legend Pill
                    Surface(
                        color = ObsidianVoid.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LegendDot("NEAR", OpticalAmber)
                            LegendDot("MID", EmeraldSignal)
                            LegendDot("FAR / ∞", LaserCyan)
                        }
                    }
                }

                InspectorViewMode.COMPARE -> {
                    // Right side (underneath): Stacked High-Res Result
                    AsyncImage(
                        model = File(record.stackedPath),
                        contentDescription = "Focus stacked photo",
                        contentScale = ContentScale.Fit,
                        modifier = imageModifier
                    )

                    // Left side (clipped): Single Unstacked Reference Frame
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(LeftFractionClipShape(splitFraction))
                    ) {
                        AsyncImage(
                            model = File(record.referencePath),
                            contentDescription = "Single raw reference frame",
                            contentScale = ContentScale.Fit,
                            modifier = imageModifier
                        )
                    }

                    // Before / After Labels
                    Surface(
                        color = ObsidianVoid.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.label_before),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        color = LaserCyanContainer.copy(alpha = 0.92f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, LaserCyan),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.label_after),
                            style = MaterialTheme.typography.labelSmall,
                            color = LaserCyan,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    // Glowing Vertical Wipe Handle
                    val handleX = (containerWidthPx * splitFraction).roundToInt()
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(48.dp)
                            .offset { IntOffset(handleX - 24.dp.roundToPx(), 0) }
                            .testTag("compare_split_handle")
                            .pointerInput(containerWidthPx) {
                                detectHorizontalDragGestures { change, dragAmount ->
                                    change.consume()
                                    if (containerWidthPx > 0f) {
                                        splitFraction = (splitFraction + dragAmount / containerWidthPx)
                                            .coerceIn(0.05f, 0.95f)
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxHeight().width(2.dp)) {
                            drawLine(
                                color = LaserCyan,
                                start = Offset(size.width / 2f, 0f),
                                end = Offset(size.width / 2f, size.height),
                                strokeWidth = 2.dp.toPx()
                            )
                        }
                        Surface(
                            color = ObsidianVoid,
                            shape = CircleShape,
                            border = BorderStroke(2.dp, LaserCyan),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.Compare,
                                    contentDescription = "Drag to compare before and after",
                                    tint = LaserCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Zoom Indicator Pill
            if (zoomScale > 1.05f) {
                Surface(
                    onClick = {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    },
                    color = ObsidianVoid.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                ) {
                    Text(
                        text = String.format(Locale.US, "%.1f× • Reset", zoomScale),
                        style = MaterialTheme.typography.labelSmall,
                        color = OpticalAmber,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // View Mode Switcher Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            InspectorTabButton(
                label = stringResource(R.string.view_stacked),
                icon = Icons.Filled.Photo,
                selected = viewMode == InspectorViewMode.STACKED,
                testTag = "inspector_tab_stacked",
                onClick = { viewMode = InspectorViewMode.STACKED },
                modifier = Modifier.weight(1f)
            )
            InspectorTabButton(
                label = stringResource(R.string.view_compare),
                icon = Icons.Filled.Compare,
                selected = viewMode == InspectorViewMode.COMPARE,
                testTag = "inspector_tab_compare",
                onClick = { viewMode = InspectorViewMode.COMPARE },
                modifier = Modifier.weight(1f)
            )
            InspectorTabButton(
                label = stringResource(R.string.view_depth),
                icon = Icons.Filled.Layers,
                selected = viewMode == InspectorViewMode.DEPTH_MAP,
                testTag = "inspector_tab_depth",
                onClick = { viewMode = InspectorViewMode.DEPTH_MAP },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Optical Telemetry Summary Card
        Surface(
            color = GraphitePanel,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, GraphiteBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 14.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TelemetryStat("FRAMES FUSED", "${record.totalFramesFused} (${record.slicesCount}×${record.burstPerSlice})", LaserCyan)
                    TelemetryStat("CLARITY GAIN", "+${String.format(Locale.US, "%.1f", record.estimatedSnrGainDb)} dB", OpticalAmber)
                    TelemetryStat("TOTAL TIME", String.format(Locale.US, "%.2fs", record.processingTimeMs / 1000f), EmeraldSignal)
                }

                if (record.mediaStoreUri != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = EmeraldSignal,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = stringResource(R.string.saved_to_gallery),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectorTabButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = if (selected) LaserCyanContainer else GraphitePanel,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (selected) LaserCyan else GraphiteBorder),
        modifier = modifier
            .height(48.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) LaserCyan else TextSecondary,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) LaserCyan else TextSecondary
            )
        }
    }
}

@Composable
private fun TelemetryStat(label: String, value: String, accent: Color) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = accent
        )
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
    }
}
