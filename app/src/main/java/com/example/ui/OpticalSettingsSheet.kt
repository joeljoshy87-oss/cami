package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.CapturePipeline
import com.example.model.OpticalCapabilities
import com.example.model.StackSettings
import com.example.model.SuperResScale
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.GraphiteBorder
import com.example.ui.theme.GraphiteElevated
import com.example.ui.theme.GraphitePanel
import com.example.ui.theme.LaserCyan
import com.example.ui.theme.LaserCyanContainer
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.OpticalAmber
import com.example.ui.theme.OpticalAmberContainer
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpticalSettingsSheet(
    settings: StackSettings,
    capabilities: OpticalCapabilities,
    onDismiss: () -> Unit,
    onSelectPipeline: (CapturePipeline) -> Unit,
    onSelectSlices: (Int) -> Unit,
    onSelectBurst: (Int) -> Unit,
    onSelectSuperRes: (SuperResScale) -> Unit,
    onToggleAlignment: (Boolean) -> Unit,
    onChangeClarityBoost: (Float) -> Unit,
    onTogglePeaking: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianSurface,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "Hardware: ${capabilities.hardwareLevelLabel} • Stream ${capabilities.streamResolutionLabel} • Max ${
                            String.format(Locale.US, "%.1fD", capabilities.minFocusDistanceDiopters)
                        }",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                }
            }

            // Pipeline Engine Selector
            SectionLabel(
                title = "Capture Engine",
                subtitle = "Fast Stream fuses raw uncompressed YUV frames in parallel (~2s). Max Sensor uses full ISP resolution."
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CapturePipeline.entries.forEach { pipeline ->
                    val selected = settings.pipeline == pipeline
                    Surface(
                        onClick = { onSelectPipeline(pipeline) },
                        color = if (selected) LaserCyanContainer else GraphitePanel,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selected) LaserCyan else GraphiteBorder
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pipeline_${pipeline.name.lowercase()}")
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = pipeline.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selected) LaserCyan else TextPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = pipeline.detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = GraphiteBorder.copy(alpha = 0.5f))

            // Focus Slices Selector
            SectionLabel(
                title = "Focus Sweep Slices (${settings.focusSlices} planes)",
                subtitle = "Uniform diopter steps from macro to infinity. More slices prevent out-of-focus gaps on close subjects."
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(5, 9, 15, 24).forEach { count ->
                    val selected = settings.focusSlices == count
                    SelectableMetricPill(
                        primary = "$count",
                        secondary = when (count) {
                            5 -> "Quick"
                            9 -> "Optimal"
                            15 -> "Dense"
                            else -> "Extreme"
                        },
                        selected = selected,
                        accent = LaserCyan,
                        container = LaserCyanContainer,
                        testTag = "slices_option_$count",
                        onClick = { onSelectSlices(count) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Clarity Burst Selector (Poor-Camera Quality Booster)
            SectionLabel(
                title = "Clarity Burst per Focus (${settings.clarityBurstPerSlice}× frames)",
                subtitle = "Captures & merges multiple shots at every focal plane to crush poor-camera grain (-${settings.noiseReductionPercent}% noise, +${
                    String.format(Locale.US, "%.1f", settings.estimatedSnrGainDb)
                } dB SNR)."
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(1, 3, 6, 10).forEach { burst ->
                    val selected = settings.clarityBurstPerSlice == burst
                    SelectableMetricPill(
                        primary = "${burst}×",
                        secondary = when (burst) {
                            1 -> "Fast"
                            3 -> "+4.8dB"
                            6 -> "+7.8dB"
                            else -> "+10dB"
                        },
                        selected = selected,
                        accent = OpticalAmber,
                        container = OpticalAmberContainer,
                        testTag = "burst_option_$burst",
                        onClick = { onSelectBurst(burst) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Super-Res Upscale
            SectionLabel(
                title = "Output Resolution",
                subtitle = "1.5× Hi-Res synthesizes extra detail via Catmull-Rom bicubic super-sampling after burst denoising."
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SuperResScale.entries.forEach { scale ->
                    val selected = settings.superResScale == scale
                    SelectableMetricPill(
                        primary = scale.label,
                        secondary = if (scale == SuperResScale.NATIVE_1X) "Fastest" else "2.25× Pixels",
                        selected = selected,
                        accent = EmeraldSignal,
                        container = GraphiteElevated,
                        testTag = "super_res_${scale.name.lowercase()}",
                        onClick = { onSelectSuperRes(scale) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            HorizontalDivider(color = GraphiteBorder.copy(alpha = 0.5f))

            // Clarity Micro-Contrast Slider
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Optical Micro-Contrast",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "${(settings.clarityBoost * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = LaserCyan
                    )
                }
                Text(
                    text = "Edge-aware lens sharpening that skips flat shadow noise.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                Slider(
                    value = settings.clarityBoost,
                    onValueChange = onChangeClarityBoost,
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = LaserCyan,
                        activeTrackColor = LaserCyan,
                        inactiveTrackColor = GraphiteBorder
                    ),
                    modifier = Modifier.testTag("clarity_boost_slider")
                )
            }

            // Toggle Rows
            SettingToggleRow(
                title = "Handheld Motion Alignment",
                subtitle = "2D pyramid registration cancels hand tremor between shots",
                checked = settings.enableAlignment,
                testTag = "alignment_switch",
                onCheckedChange = onToggleAlignment
            )

            SettingToggleRow(
                title = "Live Focus Peaking",
                subtitle = "Highlights razor-sharp edges in cyan on the live viewfinder",
                checked = settings.focusPeakingEnabled,
                testTag = "peaking_switch",
                onCheckedChange = { onTogglePeaking() }
            )
        }
    }
}

@Composable
private fun SectionLabel(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = TextPrimary
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
        )
    }
}

@Composable
private fun SelectableMetricPill(
    primary: String,
    secondary: String,
    selected: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    container: androidx.compose.ui.graphics.Color,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = if (selected) container else GraphitePanel,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (selected) accent else GraphiteBorder),
        modifier = modifier.testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = primary,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) accent else TextPrimary
            )
            Text(
                text = secondary,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) accent.copy(alpha = 0.85f) else TextSecondary
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianSurface,
                checkedTrackColor = LaserCyan,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = GraphitePanel
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}
