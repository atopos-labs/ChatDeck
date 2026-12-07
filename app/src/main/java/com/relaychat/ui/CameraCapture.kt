package com.relaychat.ui

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

class CameraFileProvider : FileProvider()

/** The callback must import the resulting URI while this activity is alive. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CameraCapture(
    onAttach: (Uri) -> Unit,
    onError: (String) -> Unit,
    captureDirectory: File? = null,
    content: @Composable (launchCamera: () -> Unit) -> Unit
) {
    val context = LocalContext.current
    val directory = captureDirectory ?: File(context.cacheDir, "camera")
    val scope = rememberCoroutineScope()
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var cropPath by rememberSaveable { mutableStateOf<String?>(null) }
    var ratio by rememberSaveable { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val path = pendingPath
        pendingPath = null
        if (success && path != null && File(path).length() > 0) {
            ratio = 0
            cropPath = path
        } else if (path != null) {
            File(path).delete()
        }
    }
    content {
        try {
            directory.mkdirs()
            // Outputs may still be importing; only remove old capture files.
            directory.listFiles()?.filter { it.isFile && System.currentTimeMillis() - it.lastModified() > 86_400_000L }
                ?.forEach { it.delete() }
            val file = File(directory, "capture-${UUID.randomUUID()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.camera", file)
            pendingPath = file.path
            camera.launch(uri)
        } catch (_: ActivityNotFoundException) {
            pendingPath?.let { File(it).delete() }
            pendingPath = null
            onError("No camera app is available.")
        } catch (_: Exception) {
            pendingPath?.let { File(it).delete() }
            pendingPath = null
            onError("Could not start the camera.")
        }
    }
    cropPath?.let { path ->
        val decoded by produceState<Result<Bitmap>?>(null, path) {
            value = withContext(Dispatchers.IO) { runCatching { decodeCameraPhoto(File(path)) } }
        }
        val preview = decoded?.getOrNull()
        AlertDialog(
            onDismissRequest = { if (!saving) { File(path).delete(); cropPath = null } },
            title = { Text("Crop photo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val image = preview
                    if (image == null) Text(if (decoded == null) "Loading photo…" else "Could not load the photo.") else {
                        val cropped = remember(image, ratio) { cropPhoto(image, ratio) }
                        Image(cropped.asImageBitmap(), "Crop preview", Modifier.heightIn(max = 350.dp))
                    }
                    FlowRow {
                        listOf("Original", "Square", "4:3", "3:4").forEachIndexed { index, label ->
                            TextButton(enabled = !saving, onClick = { ratio = index }) { Text(if (ratio == index) "✓ $label" else label) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = preview != null && !saving, onClick = {
                    val image = preview ?: return@TextButton
                    val chosenRatio = ratio
                    saving = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                val output = File(directory, "crop-${UUID.randomUUID()}.jpg")
                                try {
                                    output.outputStream().use { if (!cropPhoto(image, chosenRatio).compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException("Could not save photo") }
                                    FileProvider.getUriForFile(context, "${context.packageName}.camera", output)
                                } catch (e: Exception) { output.delete(); throw e }
                            }
                        }
                        saving = false
                        result.onSuccess { uri -> File(path).delete(); cropPath = null; onAttach(uri) }
                            .onFailure { onError("Could not save the photo.") }
                    }
                }) { Text(if (saving) "Saving…" else "Attach") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { File(path).delete(); cropPath = null }) { Text("Cancel") } }
        )
    }
}

private fun decodeCameraPhoto(file: File): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid photo")
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IOException("Invalid photo")
    val orientation = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
    return if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun cropPhoto(bitmap: Bitmap, preset: Int): Bitmap {
    val aspect = when (preset) { 1 -> 1f; 2 -> 4f / 3; 3 -> 3f / 4; else -> return bitmap }
    val width = minOf(bitmap.width, (bitmap.height * aspect).toInt()).coerceAtLeast(1)
    val height = minOf(bitmap.height, (bitmap.width / aspect).toInt()).coerceAtLeast(1)
    return Bitmap.createBitmap(bitmap, (bitmap.width - width) / 2, (bitmap.height - height) / 2, width, height)
}
