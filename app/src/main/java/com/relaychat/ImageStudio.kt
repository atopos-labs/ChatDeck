package com.relaychat

import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.room.withTransaction
import com.relaychat.data.ChatDatabase
import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.CustomProvider
import com.relaychat.data.ImageCreation
import com.relaychat.data.Provider
import com.relaychat.data.ProviderProfile
import com.relaychat.data.RequestActivity
import com.relaychat.data.RequestActivityStore
import com.relaychat.data.RequestFailure
import com.relaychat.data.RequestSource
import com.relaychat.data.RequestStatus
import com.relaychat.data.orientFromExif
import com.relaychat.network.ChatApi
import com.relaychat.network.ChatFailure
import com.relaychat.network.ImageAspect
import com.relaychat.network.ImageInput
import com.relaychat.network.ImageQuality
import com.relaychat.network.ImageRoute
import com.relaychat.network.MAX_IMAGE_BYTES
import com.relaychat.network.MAX_IMAGE_REFERENCES
import com.relaychat.network.StudioModel
import com.relaychat.network.StudioRequest
import com.relaychat.network.toStudioModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import java.util.UUID

internal class ImageStudio(
    private val context: Context,
    private val api: ChatApi,
    private val providers: ProviderConfiguration,
    private val activity: RequestActivityStore,
    private val scope: CoroutineScope
) {
    private val database = ChatDatabase.get(context)
    private val dao = database.chatDao()
    private val directory = File(context.filesDir, "created_images")
    val history = dao.observeImageCreations()
    private var routerImageCatalog by mutableStateOf(emptyList<StudioModel>())
    private var customImageCatalogs by mutableStateOf(emptyMap<CustomProvider, List<ChatModel>>())
    private var catalogTargets = emptySet<ProviderProfile>()
    private var catalogJob: Job? = null
    var loadingCatalog by mutableStateOf(false)
        private set
    var catalogError by mutableStateOf<String?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var created by mutableStateOf<ImageCreation?>(null)
        private set
    private var job: Job? = null

    fun models(configured: Set<ProviderProfile>, catalogs: Map<ProviderProfile, List<ChatModel>>): List<StudioModel> =
        ((routerImageCatalog + studioPresets).mapNotNull(::resolveStudioModel) +
            (customImageCatalogs.filterKeys { it in configured }.values.flatten() +
                catalogs.filterKeys { it in configured }.values.flatten() + providers.configuredCustomModels())
                .mapNotNull { providers.resolveModel(it).toStudioModel() })
            .filter { it.model.provider in configured }.distinctBy(StudioModel::key)

    private fun resolveStudioModel(model: StudioModel): StudioModel? {
        val resolved = providers.resolveModel(model.model)
        if (resolved.provider != model.model.provider) return null
        return if (model.route == ImageRoute.OPENROUTER) {
            model.copy(model = resolved).takeIf(StudioModel::canGenerate)
        } else {
            resolved.toStudioModel()
        }
    }

    fun invalidateCatalog(providerName: String) {
        if (providerName == Provider.OPENROUTER.name) routerImageCatalog = emptyList()
        customImageCatalogs = customImageCatalogs.filterKeys { it.name != providerName }
        if (catalogTargets.any { it.name == providerName }) {
            catalogJob?.cancel()
            catalogTargets = emptySet()
            loadingCatalog = false
            catalogError = null
        }
    }

    fun refreshCatalog(configured: Set<ProviderProfile>) {
        val targets = configured.filterTo(mutableSetOf()) {
            it == Provider.OPENROUTER || it is CustomProvider && it.protocol == ChatProtocol.CHAT_COMPLETIONS
        }
        if (loadingCatalog && targets == catalogTargets) return
        catalogJob?.cancel()
        catalogTargets = targets
        if (Provider.OPENROUTER !in targets) routerImageCatalog = emptyList()
        customImageCatalogs = customImageCatalogs.filterKeys { it in targets }
        catalogError = null
        loadingCatalog = targets.isNotEmpty()
        if (targets.isEmpty()) return
        catalogJob = scope.launch {
            try {
                coroutineScope {
                    targets.forEach { provider -> launch {
                        try {
                            val connection = providers.connection(provider)
                            if (provider == Provider.OPENROUTER) {
                                val models = api.routerImageModels(connection.key, connection.options)
                                ensureActive()
                                routerImageCatalog = models
                            } else if (provider is CustomProvider) {
                                val models = api.listModels(provider, connection.key, connection.options, includeAll = true)
                                ensureActive()
                                customImageCatalogs = customImageCatalogs + (provider to models)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            ensureActive()
                            catalogError = (failure as? ChatFailure)?.message ?: "Could not refresh ${provider.label} image models."
                        }
                    } }
                }
            } finally {
                if (catalogTargets === targets) loadingCatalog = false
            }
        }
    }

    fun generate(selection: StudioModel, prompt: String, aspect: ImageAspect, quality: ImageQuality, references: List<Uri>) {
        if (running || prompt.isBlank() || references.size > MAX_IMAGE_REFERENCES) return
        val model = resolveStudioModel(selection)
        if (model == null) {
            error = "This model is unavailable for image generation. Check its Text input and Image output settings."
            return
        }
        if (references.isNotEmpty() && !model.edits) {
            error = "This model does not accept reference images."
            return
        }
        running = true
        error = null
        created = null
        job = scope.launch {
            var requested = false
            var status = RequestStatus.SUCCESS
            var failureKind: RequestFailure? = null
            val started = SystemClock.elapsedRealtime()
            try {
                val inputs = withContext(Dispatchers.IO) { readReferences(references) }
                val connection = providers.connection(model.model.provider)
                requested = true
                val bytes = withContext(Dispatchers.IO) {
                    api.generateImage(model, connection.key, StudioRequest(prompt, aspect, quality, inputs), connection.options)
                }
                ensureActive()
                val effectiveAspect = aspect.takeIf { model.aspect } ?: ImageAspect.AUTO
                val effectiveQuality = quality.takeIf { model.route == ImageRoute.OPENAI } ?: ImageQuality.AUTO
                created = withContext(NonCancellable + Dispatchers.IO) { save(model, prompt, effectiveAspect, effectiveQuality, bytes) }
            } catch (cancelled: CancellationException) {
                status = RequestStatus.CANCELLED
                throw cancelled
            } catch (failure: Exception) {
                status = RequestStatus.ERROR
                failureKind = RequestFailure.from(failure)
                error = (failure as? ChatFailure)?.message ?: "Could not create the image. Check the reference files and try again."
            } finally {
                try {
                    if (requested) withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { activity.record(RequestActivity(provider = model.model.provider.name, model = model.model.id,
                            source = RequestSource.IMAGE, status = status, elapsedMs = SystemClock.elapsedRealtime() - started,
                            failure = failureKind)) }
                    }
                } finally { running = false }
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun acknowledgeImage() { created = null }

    suspend fun delete(images: List<ImageCreation>) = withContext(NonCancellable + Dispatchers.IO) {
        database.withTransaction { images.map { it.id }.chunked(200).forEach { dao.deleteImageCreations(it) } }
        images.forEach { file(it).delete() }
    }

    suspend fun saveCopy(image: ImageCreation, location: Uri) = withContext(Dispatchers.IO) {
        file(image).inputStream().use { input ->
            (context.contentResolver.openOutputStream(location, "wt") ?: throw IOException("Could not open the destination.")).use { output ->
                input.copyTo(output)
            }
        }
    }

    fun sourceUri(image: ImageCreation): Uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file(image))

    suspend fun referenceName(uri: Uri): String? = withContext(Dispatchers.IO) {
        if (uri.authority == "${context.packageName}.exports") return@withContext "Saved image"
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    suspend fun referenceThumbnail(uri: Uri, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth < 1 || bounds.outHeight < 1) return@withContext null
            val largestSide = maxOf(bounds.outWidth, bounds.outHeight)
            val options = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (largestSide / inSampleSize > maxSide) inSampleSize *= 2
            }
            val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return@withContext null
            val orientation = runCatching {
                resolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }
            }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
            bitmap.orientFromExif(orientation)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun share(image: ImageCreation) {
        val uri = sourceUri(image)
        val intent = Intent(Intent.ACTION_SEND).setType(image.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra(Intent.EXTRA_STREAM, uri).apply {
                clipData = ClipData.newUri(context.contentResolver, "Generated image", uri)
            }
        context.startActivity(Intent.createChooser(intent, "Share image").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    suspend fun preview(image: ImageCreation, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        var sample = 1
        while (maxOf(image.width, image.height) / sample > maxSide * 2) sample *= 2
        BitmapFactory.decodeFile(file(image).absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun readReferences(references: List<Uri>): List<ImageInput> {
        var remaining = MAX_IMAGE_BYTES.toLong()
        return references.map { uri ->
            val stream = context.contentResolver.openInputStream(uri) ?: throw ChatFailure("A reference image is unavailable.")
            val bytes = stream.source().buffer().use { source ->
                if (source.request(remaining + 1)) throw ChatFailure("Reference images must total 12 MB or less.")
                source.readByteArray()
            }
            remaining -= bytes.size
            ImageInput(imageBounds(bytes).outMimeType, bytes)
        }
    }

    private suspend fun save(model: StudioModel, prompt: String, aspect: ImageAspect, quality: ImageQuality, bytes: ByteArray): ImageCreation {
        val bounds = imageBounds(bytes)
        val image = ImageCreation(UUID.randomUUID().toString(), prompt, model.model.provider.name, model.model.provider.label,
            model.model.id, model.model.label, aspect.name, quality.name, bounds.outMimeType, bounds.outWidth, bounds.outHeight,
            System.currentTimeMillis())
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Could not create image storage.")
        val output = file(image)
        try {
            output.writeBytes(bytes)
            dao.insertImageCreation(image)
        } catch (failure: Exception) {
            output.delete()
            throw failure
        }
        return image
    }

    private fun imageBounds(bytes: ByteArray): BitmapFactory.Options {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outMimeType !in setOf("image/png", "image/jpeg", "image/webp") ||
            bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) {
            throw ChatFailure("Use a valid PNG, JPEG, or WebP image up to 8192 pixels per side.")
        }
        return bounds
    }

    private fun file(image: ImageCreation) = File(directory, image.fileName)
}

private val studioPresets = listOf(
    StudioModel(ChatModel(Provider.OPENAI, "gpt-image-2.6-flare", "GPT Image 2.6 Flare"), ImageRoute.OPENAI),
    StudioModel(ChatModel(Provider.OPENAI, "gpt-image-2.6-sunburst", "GPT Image 2.6 Sunburst"), ImageRoute.OPENAI),
    StudioModel(ChatModel(Provider.GEMINI, "gemini-nano-banana-2.1", "Nano Banana 2.1"), ImageRoute.GEMINI),
    StudioModel(ChatModel(Provider.GEMINI, "gemini-3.1-flash-image", "Gemini 3.1 Flash Image"), ImageRoute.GEMINI),
    StudioModel(ChatModel(Provider.OPENROUTER, "google/gemini-3.1-flash-image", "Gemini 3.1 Flash Image"), ImageRoute.OPENROUTER)
)
