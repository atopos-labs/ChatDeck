package com.relaychat.network

import com.relaychat.data.ChatModel
import com.relaychat.data.ChatProtocol
import com.relaychat.data.CustomProvider
import com.relaychat.data.ModelModality
import com.relaychat.data.Provider
import com.relaychat.data.objects
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

internal enum class ImageRoute { OPENAI, GEMINI, OPENROUTER, CUSTOM_CHAT }

internal enum class ImageAspect(val label: String, val size: String?, val ratio: String?) {
    AUTO("Auto", null, null), SQUARE("Square", "1024x1024", "1:1"),
    PORTRAIT("Portrait", "1024x1536", "2:3"), LANDSCAPE("Landscape", "1536x1024", "3:2")
}

internal enum class ImageQuality(val label: String) { AUTO("Auto"), LOW("Low"), MEDIUM("Medium"), HIGH("High") }

internal data class StudioModel(
    val model: ChatModel,
    val route: ImageRoute,
    val advertisedEdits: Boolean = true,
    val aspect: Boolean = true
) {
    val key: String get() = "${model.provider.name}:${model.id}"
    val edits: Boolean get() = if (model.hasSettingsOverride) model.supportsInput(ModelModality.IMAGE) else advertisedEdits
    val canGenerate: Boolean get() = when {
        model.hasSettingsOverride ->
            ModelModality.IMAGE in model.settings.outputModalities && model.supportsInput(ModelModality.TEXT)
        route == ImageRoute.CUSTOM_CHAT -> model.catalogInfo?.inputs.orEmpty().let { inputs ->
            inputs.isEmpty() || inputs.any { it.equals("text", ignoreCase = true) }
        }
        else -> true
    }
}

internal data class ImageInput(val mimeType: String, val bytes: ByteArray) {
    fun base64(): String = Base64.getEncoder().encodeToString(bytes)
    fun dataUrl(): String = "data:$mimeType;base64,${base64()}"
}

internal data class StudioRequest(
    val prompt: String,
    val aspect: ImageAspect,
    val quality: ImageQuality,
    val references: List<ImageInput>
)

internal const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
internal const val MAX_IMAGE_REFERENCES = 3
internal const val MAX_IMAGE_JSON_BYTES = MAX_IMAGE_BYTES * 2L
private val imageJson = "application/json".toMediaType()

internal fun ChatModel.toStudioModel(): StudioModel? {
    val imageOutput = ModelModality.IMAGE in settings.outputModalities ||
        !hasSettingsOverride && catalogInfo?.outputs.orEmpty().any { it.equals("image", ignoreCase = true) }
    val model = when {
        provider == Provider.OPENAI && id.startsWith("gpt-image-") -> StudioModel(this, ImageRoute.OPENAI)
        provider == Provider.GEMINI && id.startsWith("gemini-") &&
            (id.contains("-image") || id.contains("nano-banana") || imageOutput) -> StudioModel(this, ImageRoute.GEMINI)
        provider is CustomProvider && provider.protocol == ChatProtocol.CHAT_COMPLETIONS && imageOutput -> {
            val imageInput = catalogInfo?.inputs.orEmpty().any { it.equals("image", ignoreCase = true) }
            StudioModel(this, ImageRoute.CUSTOM_CHAT, advertisedEdits = imageInput || !hasSettingsOverride && supportsInput(ModelModality.IMAGE))
        }
        else -> return null
    }
    return model.takeIf(StudioModel::canGenerate)
}

internal fun imageRequestBody(target: StudioModel, image: StudioRequest, providerBody: String): RequestBody {
    val modelId = target.model.id
    val aspect = image.aspect.takeIf { target.aspect } ?: ImageAspect.AUTO
    val quality = image.quality.name.lowercase(java.util.Locale.ROOT)
    val payload = mergedRequestFields(providerBody, target.model)
    val references = image.references
    if (target.route == ImageRoute.OPENAI && references.isNotEmpty()) {
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
        payload.keys().forEach { field ->
            if (field !in setOf("model", "prompt", "size", "quality", "n", "stream", "image", "image[]")) {
                val value = payload.opt(field)
                if (value is String || value is Number || value is Boolean) multipart.addFormDataPart(field, value.toString())
            }
        }
        multipart.addFormDataPart("model", modelId).addFormDataPart("prompt", image.prompt)
            .addFormDataPart("quality", quality).addFormDataPart("n", "1")
        aspect.size?.let { multipart.addFormDataPart("size", it) }
        references.forEachIndexed { index, reference ->
            val field = if (references.size == 1) "image" else "image[]"
            val extension = reference.mimeType.substringAfter('/')
            multipart.addFormDataPart(field, "reference-${index + 1}.$extension", reference.bytes.toRequestBody(reference.mimeType.toMediaType()))
        }
        return multipart.build()
    }
    when (target.route) {
        ImageRoute.OPENAI -> {
            payload.put("model", modelId).put("prompt", image.prompt).put("quality", quality).put("n", 1)
                .put("stream", false).put("output_format", "png")
            payload.put("size", aspect.size ?: "auto")
        }
        ImageRoute.GEMINI -> {
            val inputs = JSONArray().put(JSONObject().put("type", "text").put("text", image.prompt))
            references.forEach { reference -> inputs.put(JSONObject().put("type", "image")
                .put("mime_type", reference.mimeType).put("data", reference.base64())) }
            val format = JSONObject().put("type", "image")
            aspect.ratio?.let { format.put("aspect_ratio", it) }
            payload.put("model", modelId).put("input", inputs).put("response_format", format).put("stream", false)
                .put("store", false)
        }
        ImageRoute.OPENROUTER -> {
            payload.put("model", modelId).put("prompt", image.prompt).put("stream", false)
            payload.remove("n")
            aspect.ratio?.let { payload.put("aspect_ratio", it) }
            if (references.isNotEmpty()) payload.put("input_references", JSONArray(references.map(::imageUrlPart)))
            else payload.remove("input_references")
        }
        ImageRoute.CUSTOM_CHAT -> {
            // Studio saves one image per generation. Chat Completions defaults to one choice.
            payload.remove("n")
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", image.prompt))
            references.forEach { content.put(imageUrlPart(it)) }
            val config = payload.optJSONObject("image_config") ?: JSONObject()
            aspect.ratio?.let { config.put("aspect_ratio", it) }
            val modalities = JSONArray().put("image")
            val outputUnknown = !target.model.hasSettingsOverride && target.model.catalogInfo?.outputs.isNullOrEmpty()
            if (outputUnknown || ModelModality.TEXT in target.model.settings.outputModalities) {
                modalities.put("text")
            }
            payload.put("model", modelId).put("stream", false).put("modalities", modalities)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            if (config.length() != 0) payload.put("image_config", config)
        }
    }
    return payload.toString().toRequestBody(imageJson)
}

private fun imageUrlPart(image: ImageInput): JSONObject = JSONObject().put("type", "image_url")
    .put("image_url", JSONObject().put("url", image.dataUrl()))

internal fun imageFromResponse(route: ImageRoute, response: JSONObject): ByteArray {
    val data = when (route) {
        ImageRoute.OPENAI, ImageRoute.OPENROUTER -> response.optJSONArray("data").objects()
            .mapNotNull { it.optString("b64_json").takeIf(String::isNotEmpty) }.firstOrNull()
        ImageRoute.GEMINI -> {
            val parts = response.optJSONArray("steps").objects().filter { it.optString("type") == "model_output" }
                .flatMap { it.optJSONArray("content").objects() } + response.optJSONArray("outputs").objects()
            (response.optJSONObject("output_image") ?: parts.lastOrNull { it.optString("type") == "image" })
                ?.optString("data")
        }
        ImageRoute.CUSTOM_CHAT -> response.optJSONArray("choices").objects()
            .flatMap { it.optJSONObject("message")?.optJSONArray("images").objects() }
            .mapNotNull { it.optJSONObject("image_url")?.optString("url") }
            .firstOrNull { it.startsWith("data:image/") && ";base64," in it }?.substringAfter(";base64,")
    }
    if (data.isNullOrBlank()) throw ChatFailure("The provider returned no image. Try a different prompt or model.")
    if (data.length > MAX_IMAGE_BYTES * 4L / 3 + 4) throw ChatFailure("The generated image is over the 12 MB limit.")
    val bytes = try { Base64.getDecoder().decode(data) } catch (_: IllegalArgumentException) {
        throw ChatFailure("The provider returned invalid image data.")
    }
    if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) throw ChatFailure("The provider returned an unsupported image size.")
    return bytes
}
