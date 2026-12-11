package com.example.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.engine.FrameBuffer
import com.example.engine.StackOutput
import com.example.model.CaptureMode
import com.example.model.CapturePipeline
import com.example.model.StackRecord
import com.example.model.StackSettings
import com.example.model.SuperResScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.UUID

private val Context.opticDataStore by preferencesDataStore(name = "opticstack_prefs")

class StackRepository(private val context: Context) {

    private val stacksRootDir: File
        get() = File(context.filesDir, "stacks").apply { if (!exists()) mkdirs() }

    private object Keys {
        val MODE = stringPreferencesKey("capture_mode")
        val PIPELINE = stringPreferencesKey("capture_pipeline")
        val SLICES = intPreferencesKey("focus_slices")
        val BURST = intPreferencesKey("clarity_burst")
        val SUPER_RES = stringPreferencesKey("super_res")
        val ALIGN = booleanPreferencesKey("enable_alignment")
        val CLARITY = floatPreferencesKey("clarity_boost")
        val PEAKING = booleanPreferencesKey("focus_peaking")
        val NEAR_FRAC = floatPreferencesKey("near_diopter_frac")
        val FAR_FRAC = floatPreferencesKey("far_diopter_frac")
    }

    val settingsFlow: Flow<StackSettings> = context.opticDataStore.data.map { prefs ->
        StackSettings(
            mode = prefs[Keys.MODE]?.let { runCatching { CaptureMode.valueOf(it) }.getOrNull() }
                ?: CaptureMode.FULL_FOCUS,
            pipeline = prefs[Keys.PIPELINE]?.let { runCatching { CapturePipeline.valueOf(it) }.getOrNull() }
                ?: CapturePipeline.FAST_STREAM,
            focusSlices = prefs[Keys.SLICES] ?: 9,
            clarityBurstPerSlice = prefs[Keys.BURST] ?: 4,
            superResScale = prefs[Keys.SUPER_RES]?.let { runCatching { SuperResScale.valueOf(it) }.getOrNull() }
                ?: SuperResScale.NATIVE_1X,
            enableAlignment = prefs[Keys.ALIGN] ?: true,
            clarityBoost = prefs[Keys.CLARITY] ?: 0.45f,
            focusPeakingEnabled = prefs[Keys.PEAKING] ?: true,
            nearDiopterFraction = prefs[Keys.NEAR_FRAC] ?: 1.0f,
            farDiopterFraction = prefs[Keys.FAR_FRAC] ?: 0.0f
        )
    }

    suspend fun saveSettings(settings: StackSettings) {
        context.opticDataStore.edit { prefs ->
            prefs[Keys.MODE] = settings.mode.name
            prefs[Keys.PIPELINE] = settings.pipeline.name
            prefs[Keys.SLICES] = settings.focusSlices
            prefs[Keys.BURST] = settings.clarityBurstPerSlice
            prefs[Keys.SUPER_RES] = settings.superResScale.name
            prefs[Keys.ALIGN] = settings.enableAlignment
            prefs[Keys.CLARITY] = settings.clarityBoost
            prefs[Keys.PEAKING] = settings.focusPeakingEnabled
            prefs[Keys.NEAR_FRAC] = settings.nearDiopterFraction
            prefs[Keys.FAR_FRAC] = settings.farDiopterFraction
        }
    }

    /**
     * Persists a completed focus stack both into app-private session storage (for instant Before/After
     * Inspector + Depth Map viewing) AND exports the final Hi-Res JPEG into Android's Pictures/OpticStack
     * via zero-permission MediaStore.
     */
    suspend fun saveStackResult(
        output: StackOutput,
        burstPerSlice: Int,
        processingTimeMs: Long,
        modeLabel: String,
        pipelineLabel: String
    ): StackRecord = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString().take(12)
        val timestamp = System.currentTimeMillis()
        val sessionDir = File(stacksRootDir, id).apply { mkdirs() }

        val stackedFile = File(sessionDir, "stacked.jpg")
        val refFile = File(sessionDir, "reference.jpg")
        val depthFile = File(sessionDir, "depth.png")
        val metaFile = File(sessionDir, "meta.properties")

        FileOutputStream(stackedFile).use { fos ->
            output.stackedBitmap.compress(Bitmap.CompressFormat.JPEG, 96, fos)
        }
        FileOutputStream(refFile).use { fos ->
            output.referenceBitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos)
        }
        FileOutputStream(depthFile).use { fos ->
            output.depthMapBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }

        val mediaStoreUri = exportToMediaStore(output.stackedBitmap, timestamp)

        val props = Properties().apply {
            setProperty("id", id)
            setProperty("timestampMs", timestamp.toString())
            setProperty("mediaStoreUri", mediaStoreUri ?: "")
            setProperty("width", output.width.toString())
            setProperty("height", output.height.toString())
            setProperty("slicesCount", output.slicesProcessed.toString())
            setProperty("burstPerSlice", burstPerSlice.toString())
            setProperty("totalFramesFused", output.totalFramesFused.toString())
            setProperty("processingTimeMs", processingTimeMs.toString())
            setProperty("estimatedSnrGainDb", output.estimatedSnrGainDb.toString())
            setProperty("modeLabel", modeLabel)
            setProperty("pipelineLabel", pipelineLabel)
        }
        FileOutputStream(metaFile).use { props.store(it, "OpticStack Session") }

        StackRecord(
            id = id,
            timestampMs = timestamp,
            stackedPath = stackedFile.absolutePath,
            referencePath = refFile.absolutePath,
            depthMapPath = depthFile.absolutePath,
            mediaStoreUri = mediaStoreUri,
            width = output.width,
            height = output.height,
            slicesCount = output.slicesProcessed,
            burstPerSlice = burstPerSlice,
            totalFramesFused = output.totalFramesFused,
            processingTimeMs = processingTimeMs,
            estimatedSnrGainDb = output.estimatedSnrGainDb,
            modeLabel = modeLabel,
            pipelineLabel = pipelineLabel
        )
    }

    private fun exportToMediaStore(bitmap: Bitmap, timestampMs: Long): String? {
        return try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMs))
            val fileName = "OpticStack_$stamp.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/OpticStack"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri.toString()
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun loadAllRecords(): List<StackRecord> = withContext(Dispatchers.IO) {
        val dirs = stacksRootDir.listFiles()?.filter { it.isDirectory } ?: return@withContext emptyList()
        dirs.mapNotNull { dir ->
            val metaFile = File(dir, "meta.properties")
            val stackedFile = File(dir, "stacked.jpg")
            val refFile = File(dir, "reference.jpg")
            val depthFile = File(dir, "depth.png")
            if (!metaFile.exists() || !stackedFile.exists()) return@mapNotNull null

            runCatching {
                val props = Properties()
                metaFile.inputStream().use { props.load(it) }
                StackRecord(
                    id = props.getProperty("id", dir.name),
                    timestampMs = props.getProperty("timestampMs", "0").toLongOrNull() ?: 0L,
                    stackedPath = stackedFile.absolutePath,
                    referencePath = if (refFile.exists()) refFile.absolutePath else stackedFile.absolutePath,
                    depthMapPath = if (depthFile.exists()) depthFile.absolutePath else stackedFile.absolutePath,
                    mediaStoreUri = props.getProperty("mediaStoreUri").takeIf { !it.isNullOrBlank() },
                    width = props.getProperty("width", "0").toIntOrNull() ?: 0,
                    height = props.getProperty("height", "0").toIntOrNull() ?: 0,
                    slicesCount = props.getProperty("slicesCount", "1").toIntOrNull() ?: 1,
                    burstPerSlice = props.getProperty("burstPerSlice", "1").toIntOrNull() ?: 1,
                    totalFramesFused = props.getProperty("totalFramesFused", "1").toIntOrNull() ?: 1,
                    processingTimeMs = props.getProperty("processingTimeMs", "0").toLongOrNull() ?: 0L,
                    estimatedSnrGainDb = props.getProperty("estimatedSnrGainDb", "0").toFloatOrNull() ?: 0f,
                    modeLabel = props.getProperty("modeLabel", "Full Focus"),
                    pipelineLabel = props.getProperty("pipelineLabel", "Fast Stream")
                )
            }.getOrNull()
        }.sortedByDescending { it.timestampMs }
    }

    suspend fun deleteRecord(record: StackRecord) = withContext(Dispatchers.IO) {
        val sessionDir = File(stacksRootDir, record.id)
        if (sessionDir.exists()) {
            sessionDir.deleteRecursively()
        }
    }

    fun getShareableUri(record: StackRecord): Uri {
        val file = File(record.stackedPath)
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    suspend fun decodeUriToFrameBuffer(
        uri: Uri,
        sliceIndex: Int,
        maxLongEdge: Int = 2048
    ): FrameBuffer? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longEdge / (sample * 2) >= maxLongEdge) sample *= 2

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                ?: return@runCatching null
            val fb = FrameBuffer.fromBitmap(bmp, sliceIndex = sliceIndex, maxLongEdge = maxLongEdge)
            bmp.recycle()
            fb
        }.getOrNull()
    }
}
