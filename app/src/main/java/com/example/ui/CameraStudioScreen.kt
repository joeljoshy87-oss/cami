package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.CenterFocusWeak
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.model.CaptureMode
import com.example.model.CapturePipeline
import com.example.model.StackRecord
import com.example.model.StackSettings
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.GraphiteBorder
import com.example.ui.theme.GraphitePanel
import com.example.ui.theme.LaserCyan
import com.example.ui.theme.LaserCyanContainer
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticalAmber
import com.example.ui.theme.OpticalAmberContainer
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.viewmodel.OpticStackViewModel
import java.io.File
import java.util.Locale

@Composable
fun CameraStudioScreen(
    viewModel: OpticStackViewModel,
    onLaunchPhotoImport: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val capabilities by viewModel.capabilities.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val peakingMap by viewModel.peakingMap.collectAsStateWithLifecycle()
    val captureProgress by viewModel.captureProgress.collectAsStateWithLifecycle()
    val records by viewModel.records.collectAsStateWithLifecycle()
    val useBackCamera by viewModel.useBackCamera.collectAsStateWithLifecycle()
    val manualPreviewActive by viewModel.manualFocusPreviewActive.collectAsStateWithLifecycle()
    val manualFraction by viewModel.manualFocusFraction.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()

    var showSettingsSheet by remember { mutableStateOf(false) }

    if (!hasCameraPermission) {
        CameraPermissionOnboarding(
            onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
            onImportFromPhotos = onLaunchPhotoImport,
            onOpenGallery = viewModel::openGallery,
            savedCount = records.size
        )
        return
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    LaunchedEffect(useBackCamera, hasCameraPermission) {
        if (hasCameraPermission) {
            viewModel.bindCamera(lifecycleOwner, previewView)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid)
    ) {
        // 1. Live Full-Bleed Camera Viewfinder
        AndroidView(
            factory = { previewView },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (!captureProgress.isCapturing) {
                            viewModel.resetToAutoFocus()
                            viewModel.cameraController.tapToFocus(previewView, offset.x, offset.y)
                        }
                    }
                }
        )

        // 2. Real-time Cyan Focus Peaking Overlay
        if (settings.focusPeakingEnabled && !captureProgress.isCapturing) {
            FocusPeakingOverlay(
                peakingMap = peakingMap,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 3. Precision Optical Reticle
        OpticalReticleOverlay(modifier = Modifier.fillMaxSize())

        // 4. Top & Bottom Subtle Atmospheric Gradient Scrims for crisp HUD legibility
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(ObsidianVoid.copy(alpha = 0.85f), Color.Transparent)
                    )
                )
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(290.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, ObsidianVoid.copy(alpha = 0.94f))
                    )
                )
        )

        // 5. Top Precision Telemetry Strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Hardware & Optical Capability Pill
                Surface(
                    color = ObsidianVoid.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (capabilities.supportsManualFocus) EmeraldSignal.copy(alpha = 0.55f)
                        else OpticalAmber.copy(alpha = 0.55f)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (capabilities.supportsManualFocus) EmeraldSignal else OpticalAmber
                                )
                        )
                        Column {
                            Text(
                                text = if (capabilities.supportsManualFocus) "OPTICAL SWEEP" else "CLARITY BURST",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (capabilities.supportsManualFocus) EmeraldSignal else OpticalAmber
                            )
                            Text(
                                text = buildString {
                                    append(capabilities.hardwareLevelLabel)
                                    if (telemetry.iso > 0) append(" • ISO ${telemetry.iso}")
                                    if (telemetry.shutterSpeedDenom > 0) append(" • 1/${telemetry.shutterSpeedDenom}s")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                    }
                }

                // Quick Top Action Buttons
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudCircleIconButton(
                        icon = if (settings.focusPeakingEnabled) Icons.Filled.CenterFocusStrong else Icons.Outlined.CenterFocusWeak,
                        contentDescription = stringResource(R.string.toggle_peaking_cd),
                        active = settings.focusPeakingEnabled,
                        testTag = "top_peaking_button",
                        onClick = viewModel::toggleFocusPeaking
                    )
                    HudCircleIconButton(
                        icon = Icons.Outlined.PhotoLibrary,
                        contentDescription = stringResource(R.string.import_photos_cd),
                        active = false,
                        testTag = "top_import_photos_button",
                        onClick = onLaunchPhotoImport
                    )
                    HudCircleIconButton(
                        icon = Icons.Filled.Tune,
                        contentDescription = stringResource(R.string.toggle_settings_cd),
                        active = showSettingsSheet,
                        testTag = "top_settings_button",
                        onClick = { showSettingsSheet = true }
                    )
                }
            }

            // Live Status Banner (errors/notices)
            AnimatedVisibility(visible = statusBanner != null, enter = fadeIn(), exit = fadeOut()) {
                statusBanner?.let { msg ->
                    Surface(
                        onClick = viewModel::dismissBanner,
                        color = OpticalAmberContainer.copy(alpha = 0.92f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, OpticalAmber)
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodyMedium,
                            color = OpticalAmber,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            // Live Pipelined Capture Progress Telemetry Card
            AnimatedVisibility(visible = captureProgress.isCapturing, enter = fadeIn(), exit = fadeOut()) {
                LiveCaptureTelemetryCard(progress = captureProgress)
            }
        }

        // 6. Right-Edge Tactile Optical Diopter Rail
        OpticalDiopterRail(
            maxDiopters = capabilities.minFocusDistanceDiopters.coerceAtLeast(1f),
            liveDiopter = telemetry.actualDiopter,
            manualFraction = manualFraction,
            isManualPreview = manualPreviewActive,
            nearBracketFrac = settings.nearDiopterFraction,
            farBracketFrac = settings.farDiopterFraction,
            showBracketRange = settings.mode != CaptureMode.ULTRA_CLARITY,
            isCapturing = captureProgress.isCapturing,
            activeSweepDiopter = captureProgress.activeDiopter,
            supportsManualFocus = capabilities.supportsManualFocus,
            onScrubFraction = viewModel::scrubManualFocus,
            onMarkNear = viewModel::markNearBracket,
            onMarkFar = viewModel::markFarBracket,
            onResetFull = viewModel::resetFullFocusRange,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp, bottom = 76.dp)
        )

        // 7. Bottom Studio Control Deck
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Compact Computational Photography Telemetry Bar (Tap any pill to cycle!)
            QuickOpticalParameterBar(
                settings = settings,
                enabled = !captureProgress.isCapturing,
                onCycleSlices = {
                    val steps = listOf(5, 9, 15, 24)
                    val next = steps[(steps.indexOf(settings.focusSlices) + 1) % steps.size]
                    viewModel.setFocusSlices(next)
                },
                onCycleBurst = {
                    val bursts = listOf(1, 3, 6, 10)
                    val next = bursts[(bursts.indexOf(settings.clarityBurstPerSlice) + 1) % bursts.size]
                    viewModel.setClarityBurst(next)
                },
                onTogglePipeline = {
                    val next = if (settings.pipeline == CapturePipeline.FAST_STREAM) {
                        CapturePipeline.MAX_SENSOR
                    } else {
                        CapturePipeline.FAST_STREAM
                    }
                    viewModel.setPipeline(next)
                }
            )

            // Capture Mode Selector Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
            ) {
                CaptureMode.entries.forEach { mode ->
                    val selected = settings.mode == mode
                    Surface(
                        onClick = { if (!captureProgress.isCapturing) viewModel.setCaptureMode(mode) },
                        color = if (selected) LaserCyanContainer else ObsidianSurface.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(
                            1.dp,
                            if (selected) LaserCyan else GraphiteBorder.copy(alpha = 0.7f)
                        ),
                        modifier = Modifier.testTag("mode_${mode.name.lowercase()}")
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) LaserCyan else TextSecondary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            // Primary Shutter Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Latest Result Thumbnail -> Opens Gallery
                LatestStackThumb(
                    latestRecord = records.firstOrNull(),
                    count = records.size,
                    onClick = {
                        if (!captureProgress.isCapturing) viewModel.openGallery()
                    }
                )

                // Concentric Precision Shutter
                PrecisionShutterButton(
                    isCapturing = captureProgress.isCapturing,
                    progressFraction = captureProgress.fraction,
                    onClick = viewModel::startOrCancelCapture
                )

                // Switch Camera Lens Button
                Surface(
                    onClick = viewModel::switchCamera,
                    enabled = !captureProgress.isCapturing && capabilities.hasFrontCamera && capabilities.hasBackCamera,
                    color = GraphitePanel.copy(alpha = 0.85f),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, GraphiteBorder),
                    modifier = Modifier
                        .size(54.dp)
                        .testTag("switch_camera_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Cameraswitch,
                            contentDescription = stringResource(R.string.switch_camera_cd),
                            tint = TextPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }
    }

    if (showSettingsSheet) {
        OpticalSettingsSheet(
            settings = settings,
            capabilities = capabilities,
            onDismiss = { showSettingsSheet = false },
            onSelectPipeline = viewModel::setPipeline,
            onSelectSlices = viewModel::setFocusSlices,
            onSelectBurst = viewModel::setClarityBurst,
            onSelectSuperRes = viewModel::setSuperResScale,
            onToggleAlignment = viewModel::setAlignmentEnabled,
            onChangeClarityBoost = viewModel::setClarityBoost,
            onTogglePeaking = viewModel::toggleFocusPeaking
        )
    }
}

@Composable
private fun QuickOpticalParameterBar(
    settings: StackSettings,
    enabled: Boolean,
    onCycleSlices: () -> Unit,
    onCycleBurst: () -> Unit,
    onTogglePipeline: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        QuickTelemetryPill(
            label = "FOCUS PLANES",
            value = if (settings.mode == CaptureMode.ULTRA_CLARITY) "1 LOCKED" else "${settings.effectiveSlices} SLICES",
            accent = LaserCyan,
            enabled = enabled && settings.mode != CaptureMode.ULTRA_CLARITY,
            testTag = "quick_slices_pill",
            onClick = onCycleSlices,
            modifier = Modifier.weight(1f)
        )
        QuickTelemetryPill(
            label = "CLARITY BURST",
            value = "${settings.effectiveBurst}× (+${String.format(Locale.US, "%.1f", settings.estimatedSnrGainDb)}dB)",
            accent = OpticalAmber,
            enabled = enabled,
            testTag = "quick_burst_pill",
            onClick = onCycleBurst,
            modifier = Modifier.weight(1.25f)
        )
        QuickTelemetryPill(
            label = "PIPELINE",
            value = if (settings.pipeline == CapturePipeline.FAST_STREAM) "FAST YUV" else "MAX RES",
            accent = EmeraldSignal,
            enabled = enabled,
            testTag = "quick_pipeline_pill",
            onClick = onTogglePipeline,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun QuickTelemetryPill(
    label: String,
    value: String,
    accent: Color,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = ObsidianSurface.copy(alpha = 0.82f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = if (enabled) 0.45f else 0.18f)),
        modifier = modifier.testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) accent else TextSecondary
            )
        }
    }
}

@Composable
private fun HudCircleIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .testTag(testTag)
            .clip(CircleShape)
            .background(if (active) LaserCyanContainer.copy(alpha = 0.9f) else ObsidianVoid.copy(alpha = 0.72f))
            .border(1.dp, if (active) LaserCyan else GraphiteBorder, CircleShape)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) LaserCyan else TextPrimary,
            modifier = Modifier.size(21.dp)
        )
    }
}

@Composable
private fun LatestStackThumb(
    latestRecord: StackRecord?,
    count: Int,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(54.dp)
            .testTag("open_gallery_button")
            .clip(RoundedCornerShape(14.dp))
            .background(GraphitePanel)
            .border(1.5.dp, if (latestRecord != null) LaserCyan.copy(alpha = 0.7f) else GraphiteBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        if (latestRecord != null) {
            AsyncImage(
                model = File(latestRecord.stackedPath),
                contentDescription = stringResource(R.string.open_gallery_cd),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (count > 0) {
                Surface(
                    color = ObsidianVoid.copy(alpha = 0.8f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(3.dp)
                ) {
                    Text(
                        text = "$count",
                        style = MaterialTheme.typography.labelSmall,
                        color = LaserCyan,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
        } else {
            Icon(
                imageVector = Icons.Filled.PhotoLibrary,
                contentDescription = stringResource(R.string.open_gallery_cd),
                tint = TextSecondary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun CameraPermissionOnboarding(
    onRequestPermission: () -> Unit,
    onImportFromPhotos: () -> Unit,
    onOpenGallery: () -> Unit,
    savedCount: Int
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.optic_hero_banner_1797004286298),
                contentDescription = "Optical focal planes lens illustration",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, GraphiteBorder, RoundedCornerShape(22.dp))
            )

            Text(
                text = stringResource(R.string.camera_permission_title),
                style = MaterialTheme.typography.headlineMedium,
                color = TextPrimary,
                textAlign = TextAlign.Center
            )

            Text(
                text = stringResource(R.string.camera_permission_desc),
                style = MaterialTheme.typography.bodyLarge,
                color = TextSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = onRequestPermission,
                colors = ButtonDefaults.buttonColors(
                    containerColor = LaserCyan,
                    contentColor = ObsidianVoid
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("grant_camera_permission_button")
            ) {
                Icon(Icons.Filled.CameraAlt, contentDescription = null)
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.grant_camera_access),
                    style = MaterialTheme.typography.titleMedium
                )
            }

            OutlinedButton(
                onClick = onImportFromPhotos,
                border = BorderStroke(1.dp, OpticalAmber.copy(alpha = 0.65f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = OpticalAmber),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("onboarding_import_photos_button")
            ) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.import_photos_cta),
                    style = MaterialTheme.typography.titleSmall
                )
            }

            if (savedCount > 0) {
                OutlinedButton(
                    onClick = onOpenGallery,
                    border = BorderStroke(1.dp, GraphiteBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Text("View $savedCount Saved Stacks")
                }
            }
        }
    }
}
