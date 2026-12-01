package com.jarvis.auto.data

enum class AiProvider(
    val id: String,
    val label: String,
    val baseUrl: String,
    val keyUrl: String,
    val newProvider: Boolean = true,
) {
    GEMINI(
        "gemini",
        "Google Gemini",
        "https://generativelanguage.googleapis.com/v1beta",
        "https://aistudio.google.com/apikey",
        newProvider = false,
    ),
    GROQ("groq", "Groq", "https://api.groq.com/openai/v1", "https://console.groq.com/keys"),
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/settings/keys"),
    MISTRAL("mistral", "Mistral AI", "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys"),
    CUSTOM("custom", "Custom OpenAI-compatible", "", "");

    companion object {
        fun fromId(id: String): AiProvider? = entries.firstOrNull { it.id == id }

        val defaultPriority: List<AiProvider>
            get() = listOf(GROQ, GEMINI, OPENROUTER, MISTRAL, CUSTOM)
    }
}

data class ProviderConfig(
    val providerId: String,
    val enabled: Boolean,
    val freeOnly: Boolean,
    val model: String = "",
    val endpoint: String = "",
) {
    companion object {
        fun defaults(): List<ProviderConfig> = AiProvider.defaultPriority.map { provider ->
            ProviderConfig(
                providerId = provider.id,
                enabled = true,
                freeOnly = provider.newProvider,
                model = if (provider == AiProvider.GEMINI) "gemini-3.8-flash" else "",
                endpoint = "",
            )
        }
    }
}
