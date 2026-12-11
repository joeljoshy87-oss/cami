package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.AppScreen
import com.example.ui.CameraStudioScreen
import com.example.ui.GalleryScreen
import com.example.ui.StackInspectorScreen
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticStackTheme
import com.example.viewmodel.OpticStackViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            OpticStackTheme {
                val vm: OpticStackViewModel = viewModel()
                val currentScreen by vm.currentScreen.collectAsStateWithLifecycle()
                val records by vm.records.collectAsStateWithLifecycle()
                val context = LocalContext.current

                // Zero-permission Android Photo Picker for importing existing bursts/focus brackets
                val photoPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 24)
                ) { uris ->
                    if (uris.isNotEmpty()) {
                        vm.stackImportedPhotos(uris)
                    }
                }

                val launchImport: () -> Unit = {
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = ObsidianVoid
                ) {
                    Crossfade(targetState = currentScreen, label = "screen_transition") { screen ->
                        when (screen) {
                            AppScreen.Camera -> {
                                CameraStudioScreen(
                                    viewModel = vm,
                                    onLaunchPhotoImport = launchImport
                                )
                            }

                            AppScreen.Gallery -> {
                                GalleryScreen(
                                    records = records,
                                    onBackToCamera = vm::navigateBack,
                                    onSelectRecord = { vm.openInspector(it.id) },
                                    onImportPhotos = launchImport
                                )
                            }

                            is AppScreen.Inspector -> {
                                val rec = records.find { it.id == screen.recordId }
                                if (rec != null) {
                                    StackInspectorScreen(
                                        record = rec,
                                        onBack = vm::navigateBack,
                                        onDelete = { vm.deleteRecord(rec) },
                                        onShare = {
                                            val shareUri = vm.getShareUri(rec)
                                            val intent = Intent(Intent.ACTION_SEND).apply {
                                                type = "image/jpeg"
                                                putExtra(Intent.EXTRA_STREAM, shareUri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(
                                                Intent.createChooser(intent, "Share OpticStack Photo")
                                            )
                                        }
                                    )
                                } else {
                                    GalleryScreen(
                                        records = records,
                                        onBackToCamera = vm::navigateBack,
                                        onSelectRecord = { vm.openInspector(it.id) },
                                        onImportPhotos = launchImport
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
