package com.relaychat.data

enum class ChatProtocol { RESPONSES, MESSAGES, GEMINI, CHAT_COMPLETIONS }

enum class Provider(
    override val label: String,
    override val keyPage: String?,
    override val baseUrl: String?,
    override val protocol: ChatProtocol = ChatProtocol.CHAT_COMPLETIONS,
    override val offersUncensoredModels: Boolean = false,
    override val preferredModelId: String? = null,
    override val fallbackModelIds: List<String> = emptyList()
) : ProviderProfile {
    // Existing saved chats can still contain this provider. It has no network endpoint.
    DEMO("No model selected", null, null),
    CHATGPT("ChatGPT plan", null, "https://api.openai.com/v1/", ChatProtocol.RESPONSES),
    OPENAI(
        "OpenAI", "https://platform.openai.com/api-keys", "https://api.openai.com/v1/",
        ChatProtocol.RESPONSES, preferredModelId = "gpt-4.1-mini"
    ),
    ANTHROPIC(
        "Anthropic", "https://console.anthropic.com/settings/keys", "https://api.anthropic.com/v1/",
        ChatProtocol.MESSAGES, preferredModelId = "claude-sonnet-4-6"
    ),
    GEMINI(
        "Google Gemini", "https://aistudio.google.com/app/apikey",
        "https://generativelanguage.googleapis.com/v1beta/", ChatProtocol.GEMINI,
        preferredModelId = "gemini-2.5-flash"
    ),
    VENICE(
        "Venice AI", "https://venice.ai/settings/api", "https://api.venice.ai/api/v1/",
        offersUncensoredModels = true, preferredModelId = "deepseek-v4-1-flash-1017-uncensored"
    ),
    NANOGPT(
        "NanoGPT", "https://nano-gpt.com/api", "https://api.nano-gpt.com/api/v1/",
        offersUncensoredModels = true, preferredModelId = "z-ai/glm-5.3-flash-uncensored"
    ),
    CHUTES(
        "Chutes", "https://chutes.ai/app", "https://llm.chutes.ai/v1/",
        offersUncensoredModels = true, preferredModelId = "dealignai/GLM-5.3-Flash-UNCENSORED-TEE"
    ),
    FEATHERLESS(
        "Featherless.ai", "https://featherless.ai/docs/quickstart-guide", "https://api.featherless.ai/v1/",
        offersUncensoredModels = true
    ),
    INFERMATIC(
        "Infermatic Core", "https://ui.infermatic.ai/docs", "https://api.totalgpt.ai/v1/",
        offersUncensoredModels = true
    ),
    INFERMATIC_CREDITS(
        "Infermatic Credits", "https://ui.infermatic.ai/docs", "https://api-dev.totalgpt.ai/v1/",
        offersUncensoredModels = true
    ),
    ARLI(
        "Arli AI", "https://www.arliai.com/docs/api?lang=en", "https://api.arliai.com/v1/",
        offersUncensoredModels = true, preferredModelId = "Gemma-4-31B-SDFT-Heretic-RP-1.2"
    ),
    OPEN_UNCENSORED(
        "OpenUncensored", "https://openuncensored.com/docs", "https://api.openuncensored.com/v1/",
        offersUncensoredModels = true, preferredModelId = "deepseek-v4.1-flash-1017-uncensored"
    ),
    UNCENSORED_LLM(
        "UncensoredLLM", "https://app.uncensoredllm.ai", "https://api.uncensoredllm.ai/v1/",
        offersUncensoredModels = true, preferredModelId = "glm-5.3-uncensored"
    ),
    OPENROUTER(
        "OpenRouter", "https://openrouter.ai/settings/keys", "https://openrouter.ai/api/v1/",
        offersUncensoredModels = true, preferredModelId = "cognitivecomputations/dolphin-mistral-24b-venice-edition"
    ),
    ANONROUTER(
        "AnonRouter", "https://docs.anonrouter.ai/quickstart", "https://api.anonrouter.ai/v1/"
    ),
    // New presets are ordered by visibility in comparable BYOK apps.
    DEEPSEEK(
        "DeepSeek", "https://platform.deepseek.com/api_keys", "https://api.deepseek.com/v1/",
        preferredModelId = "deepseek-flash"
    ),
    GROQ(
        "Groq", "https://console.groq.com/keys", "https://api.groq.com/openai/v1/",
        preferredModelId = "openai/gpt-oss-20b"
    ),
    MISTRAL(
        "Mistral AI", "https://console.mistral.ai/api-keys", "https://api.mistral.ai/v1/",
        preferredModelId = "mistral-small-latest"
    ),
    GROK(
        "Grok (xAI)", "https://console.x.ai/", "https://api.x.ai/v1/",
        preferredModelId = "grok-4.7"
    ),
    QWEN(
        "Qwen (Alibaba Model Studio)", "https://www.alibabacloud.com/help/en/model-studio/get-api-key",
        "https://dashscope-intl.aliyuncs.com/compatible-mode/v1/", preferredModelId = "qwen-flash"
    ),
    KIMI(
        "Kimi (Moonshot AI)", "https://platform.kimi.ai/docs/get-your-api-key",
        "https://api.moonshot.ai/v1/", preferredModelId = "kimi-k3.1-pro"
    ),
    SILICONFLOW(
        "SiliconFlow", "https://cloud.siliconflow.com/account/ak", "https://api.siliconflow.com/v1/",
        preferredModelId = "Qwen/Qwen3-8B"
    ),
    MINIMAX(
        "MiniMax", "https://platform.minimax.io/docs/api-reference/text-openai-api",
        "https://api.minimax.io/v1/", preferredModelId = "MiniMax-M3.1-Flash",
        fallbackModelIds = listOf("MiniMax-M3.1-Flash", "MiniMax-M3", "MiniMax-M4")
    ),
    ZAI(
        "Z.ai (GLM)", "https://docs.z.ai/api-reference/llm/chat-completion", "https://api.z.ai/api/paas/v4/",
        preferredModelId = "glm-5.3-flash", fallbackModelIds = listOf("glm-5.3-flash", "glm-5.3")
    ),
    TOGETHER(
        "Together AI", "https://docs.together.ai/docs/inference/openai-compatibility",
        "https://api.together.ai/v1/", preferredModelId = "MiniMaxAI/MiniMax-M3.1-Flash"
    ),
    FIREWORKS(
        "Fireworks AI", "https://app.fireworks.ai/settings/users/api-keys", "https://api.fireworks.ai/inference/v1/"
    ),
    NVIDIA(
        "NVIDIA NIM", "https://build.nvidia.com/explore/discover", "https://integrate.api.nvidia.com/v1/",
        preferredModelId = "nvidia/nemotron-3-nano-30b-a3b"
    ),
    PERPLEXITY(
        "Perplexity", "https://docs.perplexity.ai/docs/agent-api/openai-compatibility",
        "https://api.perplexity.ai/v1/", ChatProtocol.RESPONSES, preferredModelId = "openai/gpt-6-luna",
        fallbackModelIds = listOf("openai/gpt-6-luna", "openai/gpt-6.2-sol")
    ),
    HUGGING_FACE(
        "Hugging Face", "https://huggingface.co/settings/tokens", "https://router.huggingface.co/v1/"
    ),
    CEREBRAS(
        "Cerebras", "https://cloud.cerebras.ai/platform", "https://api.cerebras.ai/v1/"
    ),
    VERCEL(
        "Vercel AI Gateway", "https://vercel.com/docs/ai-gateway/sdks-and-apis/openai-chat-completions",
        "https://ai-gateway.vercel.sh/v1/"
    ),
    DEEPINFRA(
        "DeepInfra", "https://deepinfra.com/dash/api_keys", "https://api.deepinfra.com/v1/openai/"
    ),
    COHERE(
        "Cohere", "https://dashboard.cohere.com/api-keys", "https://api.cohere.ai/compatibility/v1/"
    ),
    POE(
        "Poe", "https://poe.com/api/keys", "https://api.poe.com/v1/"
    ),
    XIAOMI_MIMO(
        "Xiaomi MiMo", "https://platform.xiaomimimo.com/", "https://api.xiaomimimo.com/v1/"
    ),
    NOVITA(
        "Novita AI", "https://novita.ai/docs/guides/llm-api", "https://api.novita.ai/openai/v1/"
    ),
    SAMBANOVA(
        "SambaNova Cloud", "https://cloud.sambanova.ai/dashboard", "https://api.sambanova.ai/v1/"
    ),
    POLLINATIONS(
        "Pollinations.AI", "https://enter.pollinations.ai/", "https://gen.pollinations.ai/v1/"
    ),
    HYPERBOLIC(
        "Hyperbolic", "https://www.hyperbolic.ai/inference", "https://api.hyperbolic.ai/inference/v1/",
        preferredModelId = "glm-5.3-flash"
    ),
    AIML(
        "AI/ML API", "https://aimlapi.com/app/keys", "https://api.aimlapi.com/v1/"
    )
}

data class ChatModel(
    val provider: ProviderProfile,
    val id: String,
    val label: String,
    val settings: ModelSettings = defaultModelSettings(provider, id),
    val catalogInfo: ModelCatalogInfo? = null,
    val hasSettingsOverride: Boolean = false
) {
    val isUncensoredVariant: Boolean
        get() = uncensoredName.containsMatchIn("$id $label")

    fun supportsInput(modality: ModelModality): Boolean = modality in settings.inputModalities
}

data class ModelCatalogInfo(
    val chatCompatible: Boolean,
    val inputs: List<String>,
    val outputs: List<String>,
    val capabilities: Set<ModelCapability>,
    val contextTokens: Int?,
    val inputTokens: Int?,
    val outputTokens: Int?,
    val features: Set<CatalogFeature> = emptySet()
)

enum class CatalogFeature { STREAMING, WEB_ACCESS, STRUCTURED_OUTPUTS, CODE_EXECUTION }

private val uncensoredName = Regex("uncensored|abliterat|heretic|dolphin-mistral-24b-venice-edition", RegexOption.IGNORE_CASE)

enum class Role { USER, ASSISTANT }

enum class MessageStatus { COMPLETE, STREAMING, STOPPED, FAILED }

internal fun List<Message>.hasRetryableReply(): Boolean {
    val reply = lastOrNull() ?: return false
    val prompt = getOrNull(lastIndex - 1) ?: return false
    return reply.role == Role.ASSISTANT && reply.status != MessageStatus.STREAMING &&
        prompt.role == Role.USER && prompt.position == reply.position - 1
}

data class ChatTurn(val role: Role, val text: String, val attachments: List<AttachmentInput> = emptyList())
