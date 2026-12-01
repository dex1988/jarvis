package com.jarvis.auto

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.data.AiProvider
import com.jarvis.auto.data.ProviderConfig
import com.jarvis.auto.data.SettingsRepository
import com.jarvis.auto.gemini.ChatTurn
import com.jarvis.auto.gemini.GeminiApi
import com.jarvis.auto.gemini.GeminiException
import com.jarvis.auto.provider.OpenAiCompatibleApi
import com.jarvis.auto.provider.ProviderApiException
import com.jarvis.auto.provider.ProviderModel
import com.jarvis.auto.provider.ProviderPolicy
import com.jarvis.auto.security.ApiKeyStore
import com.jarvis.auto.voice.ConversationState
import com.jarvis.auto.voice.transitionTo
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException

data class TranscriptItem(val role: String, val text: String)

data class JarvisUiState(
    val settings: AssistantSettings = AssistantSettings(),
    val status: ConversationState = ConversationState.DISCONNECTED,
    val transcript: List<TranscriptItem> = emptyList(),
    val models: List<String> = emptyList(),
    val providerModels: Map<String, List<ProviderModel>> = emptyMap(),
    val providerKeys: Map<String, Boolean> = emptyMap(),
    val providerDiagnostics: Map<String, String> = emptyMap(),
    val hasApiKey: Boolean = false,
    val error: String? = null,
    val lastRequestStatus: String = "Not connected",
    val streamingResponse: String? = null,
    val requestedModel: String? = null,
    val activeModel: String? = null,
    val activeProviderId: String? = null,
    val fallbackAttempts: Int = 0,
    val fallbackCooldownUntilMillis: Long? = null,
    val fallbackTriggerHttpStatusCode: Int? = null,
    val requestEndpoint: String = GeminiApi.DEFAULT_BASE_URL,
    val httpStatusCode: Int? = null,
    val sanitizedErrorResponse: String? = null,
    val requestDurationMillis: Long? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsRepository = SettingsRepository(application)
    private val apiKeyStore = ApiKeyStore(application)
    private val gemini = GeminiApi()
    private val openAi = OpenAiCompatibleApi()
    private val mutableState = MutableStateFlow(JarvisUiState())
    val state: StateFlow<JarvisUiState> = mutableState.asStateFlow()
    private var conversation = mutableListOf<ChatTurn>()
    private var requestInFlight = false
    private var requestJob: Job? = null
    private var activeModel: String? = null
    private var activeProviderId: String? = null
    private var fallbackCooldownUntilMillis: Long? = null

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { saved ->
                mutableState.update { it.copy(settings = saved) }
                if (saved.saveHistory && conversation.isEmpty()) {
                    try {
                        conversation = settingsRepository.loadConversation().map { ChatTurn(it.first, it.second) }.toMutableList()
                        mutableState.update {
                            it.copy(
                                transcript = conversation.map { turn ->
                                    TranscriptItem(if (turn.role == "model") "assistant" else turn.role, turn.text)
                                },
                            )
                        }
                    } catch (error: Exception) {
                        showError(error.message ?: "Could not read the saved conversation.")
                    }
                }
            }
        }
        viewModelScope.launch {
            try {
                val keys = AiProvider.entries.associate { provider ->
                    provider.id to !apiKeyStore.read(provider.id).isNullOrBlank()
                }
                val hasKey = keys[AiProvider.GEMINI.id] == true
                val hasAnyKey = keys.values.any { it }
                mutableState.update {
                    it.copy(
                        hasApiKey = hasKey,
                        providerKeys = keys,
                        status = if (hasAnyKey) ConversationState.READY else it.status,
                        lastRequestStatus = if (hasAnyKey) "Provider key saved · discover models or test a connection" else it.lastRequestStatus,
                    )
                }
            } catch (error: Exception) {
                showError(error.message ?: "Stored API key cannot be decrypted. Delete it and enter the key again.")
            }
        }
    }

    fun saveApiKey(value: String) = viewModelScope.launch {
        saveApiKey(AiProvider.GEMINI.id, value)
    }

    fun saveApiKey(providerId: String, value: String) = viewModelScope.launch {
        try {
            val provider = AiProvider.fromId(providerId) ?: error("Unknown AI provider.")
            apiKeyStore.save(provider.id, value.trim())
            mutableState.update {
                it.copy(
                    hasApiKey = if (provider == AiProvider.GEMINI) true else it.hasApiKey,
                    providerKeys = it.providerKeys + (provider.id to true),
                    status = ConversationState.READY,
                    lastRequestStatus = "${provider.label} key saved securely",
                    error = null,
                )
            }
            refreshModels(provider.id)
        } catch (error: Exception) {
            showError(error.message ?: "Could not securely save the API key.")
        }
    }

    fun deleteApiKey() = viewModelScope.launch {
        deleteApiKey(AiProvider.GEMINI.id)
    }

    fun deleteApiKey(providerId: String) = viewModelScope.launch {
        try {
            val provider = AiProvider.fromId(providerId) ?: error("Unknown AI provider.")
            apiKeyStore.clear(provider.id)
            if (activeProviderId == provider.id) {
                activeModel = null
                fallbackCooldownUntilMillis = null
            }
            mutableState.update {
                it.copy(
                    hasApiKey = if (provider == AiProvider.GEMINI) false else it.hasApiKey,
                    providerKeys = it.providerKeys + (provider.id to false),
                    providerModels = it.providerModels - provider.id,
                    models = if (provider == AiProvider.GEMINI) emptyList() else it.models,
                    status = if (it.providerKeys.any { entry -> entry.key != provider.id && entry.value }) it.status else ConversationState.DISCONNECTED,
                    activeModel = if (activeProviderId == provider.id) null else it.activeModel,
                    activeProviderId = if (activeProviderId == provider.id) null else it.activeProviderId,
                    fallbackCooldownUntilMillis = null,
                )
            }
        } catch (error: Exception) {
            showError(error.message ?: "Could not delete the API key.")
        }
    }

    fun refreshModels() = viewModelScope.launch {
        refreshModels(AiProvider.GEMINI.id)
    }

    fun refreshModels(providerId: String) = viewModelScope.launch {
        try {
            val provider = AiProvider.fromId(providerId) ?: error("Unknown AI provider.")
            val key = apiKeyStore.read(provider.id) ?: error("Add a ${provider.label} API key first.")
            val config = currentProviderConfig(provider)
            val models = discoverModels(provider, key, config.endpoint)
            val eligible = ProviderPolicy.eligibleModels(models, config.freeOnly)
            mutableState.update {
                it.copy(
                    models = if (provider == AiProvider.GEMINI) eligible.map(ProviderModel::id) else it.models,
                    providerModels = it.providerModels + (provider.id to eligible),
                    providerDiagnostics = it.providerDiagnostics + (provider.id to "${eligible.size} eligible models discovered"),
                    error = null,
                    status = ConversationState.READY,
                    lastRequestStatus = "${provider.label} models refreshed",
                )
            }
            val existingModel = providerModel(config, provider)
            if (existingModel !in eligible.map(ProviderModel::id)) {
                val preferred = preferredModel(provider, eligible)
                if (preferred != null) {
                    updateProviderConfig(provider.id) { it.copy(model = preferred) }
                } else {
                    updateProviderConfig(provider.id) { it.copy(model = "") }
                    if (config.freeOnly) {
                        mutableState.update {
                            it.copy(providerDiagnostics = it.providerDiagnostics + (provider.id to "No models have verified zero pricing; disable Free Only to use this provider."))
                        }
                    }
                }
            }
        } catch (error: Exception) {
            mutableState.update {
                it.copy(providerDiagnostics = it.providerDiagnostics + (providerId to (error.message ?: "Model discovery failed")))
            }
            showError(error.message ?: "Could not load provider models.")
        }
    }

    fun sendMessage(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty() || requestInFlight) return
        startRequest(prompt, addToConversation = true)
    }

    fun testGeminiConnection() {
        testProviderConnection(AiProvider.GEMINI.id)
    }

    fun testProviderConnection(providerId: String) {
        if (requestInFlight) return
        startRequest(
            "Reply with exactly: JARVIS connection OK.",
            addToConversation = false,
            connectionTest = true,
            onlyProviderId = providerId,
        )
    }

    private fun startRequest(
        prompt: String,
        addToConversation: Boolean,
        connectionTest: Boolean = false,
        onlyProviderId: String? = null,
    ) {
        requestInFlight = true
        val requestSettings = mutableState.value.settings
        val now = System.currentTimeMillis()
        val isCoolingDown = fallbackCooldownUntilMillis?.let { it > now } == true
        val orderedProviders = requestSettings.providers.filter {
            (it.enabled || onlyProviderId == it.providerId) &&
                (onlyProviderId == null || it.providerId == onlyProviderId)
        }
        val startingProviderId = if (requestSettings.automaticModelFallback && isCoolingDown &&
            activeProviderId != null && orderedProviders.any { it.providerId == activeProviderId }
        ) activeProviderId!! else orderedProviders.firstOrNull()?.providerId
        if (startingProviderId == orderedProviders.firstOrNull()?.providerId) {
            fallbackCooldownUntilMillis = null
        }
        val startedAt = SystemClock.elapsedRealtime()
        val startingConfig = startingProviderId?.let { id -> requestSettings.providers.firstOrNull { it.providerId == id } }
        val startingModel = startingConfig?.let { config ->
            AiProvider.fromId(config.providerId)?.let { providerModel(config, it) }
        }.orEmpty()
        val endpoint = startingProviderId?.let { id ->
            AiProvider.fromId(id)?.let { providerEndpoint(it, startingConfig?.endpoint.orEmpty(), startingModel) }
        } ?: "Not configured"
        mutableState.update {
            it.copy(
                transcript = if (addToConversation) it.transcript + TranscriptItem("user", prompt) else it.transcript,
                status = ConversationState.PROCESSING,
                error = null,
                streamingResponse = null,
                requestedModel = startingModel.ifBlank { null },
                activeModel = startingModel.ifBlank { null },
                activeProviderId = startingProviderId,
                fallbackCooldownUntilMillis = fallbackCooldownUntilMillis,
                fallbackTriggerHttpStatusCode = null,
                requestEndpoint = endpoint,
                httpStatusCode = null,
                sanitizedErrorResponse = null,
                requestDurationMillis = null,
                lastRequestStatus = if (connectionTest) "Testing ${startingProviderId?.let(AiProvider::fromId)?.label ?: "selected provider"}…" else "Sending request…",
            )
        }
        requestJob = viewModelScope.launch {
            try {
                val candidates = orderedProviders.mapNotNull { config ->
                    AiProvider.fromId(config.providerId)?.let { it to config }
                }.filter { (provider, _) -> mutableState.value.providerKeys[provider.id] == true }
                if (candidates.isEmpty()) error("Enable a provider and add its API key in Settings.")
                var response: String? = null
                var responseProvider: AiProvider? = null
                var responseModel = ""
                var lastError: Exception? = null
                for ((provider, config) in candidates) {
                    val key = apiKeyStore.read(provider.id) ?: continue
                    try {
                        val models = if (config.freeOnly || providerModel(config, provider).isBlank()) {
                            discoverModels(provider, key, config.endpoint)
                        } else {
                            mutableState.value.providerModels[provider.id].orEmpty()
                        }
                        val eligible = ProviderPolicy.eligibleModels(models, config.freeOnly)
                        val selected = providerModel(config, provider)
                        val model = if (selected in eligible.map(ProviderModel::id)) {
                            selected
                        } else if (selected.isNotBlank() && !config.freeOnly) {
                            selected
                        } else {
                            preferredModel(provider, eligible).orEmpty()
                        }
                        if (model.isBlank()) {
                            if (config.freeOnly) {
                                mutableState.update {
                                    it.copy(providerDiagnostics = it.providerDiagnostics +
                                        (provider.id to "No verified free models are available."))
                                }
                            }
                            continue
                        }
                        updateActiveProvider(provider, model, config.endpoint)
                        val turns = if (addToConversation) conversation.toList() else emptyList()
                        response = if (provider == AiProvider.GEMINI) {
                            gemini.generateStreaming(
                                key,
                                model,
                                requestSettings,
                                turns,
                                prompt,
                                onText = { partial -> updateStreamingText(partial) },
                                onRetry = { updateRetryStatus(provider, model) },
                                onHttpStatus = { status -> mutableState.update { it.copy(httpStatusCode = status) } },
                            )
                        } else {
                            openAi.generateStreaming(
                                provider,
                                key,
                                model,
                                config.endpoint,
                                requestSettings,
                                turns,
                                prompt,
                                onText = { partial -> updateStreamingText(partial) },
                                onHttpStatus = { status -> mutableState.update { it.copy(httpStatusCode = status) } },
                            )
                        }
                        responseProvider = provider
                        responseModel = model
                        mutableState.update {
                            it.copy(providerDiagnostics = it.providerDiagnostics + (provider.id to "Connection succeeded · $model"))
                        }
                        break
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        lastError = error
                        val status = when (error) {
                            is GeminiException -> error.statusCode
                            is ProviderApiException -> error.statusCode
                            else -> null
                        }
                        val networkFailure = error is IOException &&
                            error !is ProviderApiException &&
                            status == null
                        val shouldFailOver = ProviderPolicy.shouldSwitchProvider(
                            requestSettings.automaticModelFallback,
                            status,
                            networkFailure,
                        )
                        mutableState.update {
                            it.copy(
                                httpStatusCode = status ?: it.httpStatusCode,
                                providerDiagnostics = it.providerDiagnostics +
                                    (provider.id to listOfNotNull(status?.let { code -> "HTTP $code" }, error.message)
                                        .joinToString(" · ").ifBlank { "Provider request failed" }),
                                fallbackTriggerHttpStatusCode = status ?: it.httpStatusCode,
                            )
                        }
                        if (!shouldFailOver || onlyProviderId != null) throw error
                        mutableState.update {
                            it.copy(
                                status = ConversationState.RECONNECTING,
                                streamingResponse = null,
                                fallbackAttempts = it.fallbackAttempts + 1,
                                lastRequestStatus = "${provider.label} unavailable · switching provider",
                            )
                        }
                    }
                }
                val finalResponse = response ?: throw (lastError ?: IOException("No enabled provider has a usable model."))
                val succeededProvider = requireNotNull(responseProvider)
                activeModel = responseModel
                val selectedProvider = orderedProviders.firstOrNull()?.providerId
                fallbackCooldownUntilMillis = if (succeededProvider.id != selectedProvider) {
                    System.currentTimeMillis() + FALLBACK_COOLDOWN_MILLIS
                } else {
                    null
                }
                if (addToConversation) {
                    conversation += ChatTurn("user", prompt)
                    conversation += ChatTurn("model", finalResponse)
                    if (conversation.size > 24) conversation = conversation.takeLast(24).toMutableList()
                    if (mutableState.value.settings.saveHistory) {
                        settingsRepository.saveConversation(conversation.map { it.role to it.text })
                    }
                }
                mutableState.update {
                    it.copy(
                        transcript = if (addToConversation) it.transcript + TranscriptItem("assistant", finalResponse) else it.transcript,
                        status = if (connectionTest) ConversationState.READY else ConversationState.SPEAKING,
                        streamingResponse = null,
                        activeModel = responseModel,
                        activeProviderId = succeededProvider.id,
                        fallbackCooldownUntilMillis = fallbackCooldownUntilMillis,
                        requestDurationMillis = SystemClock.elapsedRealtime() - startedAt,
                        lastRequestStatus = if (connectionTest) {
                            "${succeededProvider.label} connection succeeded · $responseModel"
                        } else {
                            "Connected · ${succeededProvider.label} · $responseModel · streaming text generation"
                        },
                    )
                }
            } catch (error: CancellationException) {
                mutableState.update {
                    it.copy(
                        status = ConversationState.READY,
                        streamingResponse = null,
                        requestDurationMillis = SystemClock.elapsedRealtime() - startedAt,
                        lastRequestStatus = "Request cancelled",
                    )
                }
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "The request failed. Check your connection and try again."
                mutableState.update {
                    it.copy(
                        status = ConversationState.ERROR,
                        error = message,
                        streamingResponse = null,
                        httpStatusCode = when (error) {
                            is GeminiException -> error.statusCode
                            is ProviderApiException -> error.statusCode
                            else -> null
                        } ?: it.httpStatusCode,
                        sanitizedErrorResponse = (error as? GeminiException)?.sanitizedResponse ?: message.take(1000),
                        activeModel = activeModel,
                        activeProviderId = activeProviderId,
                        fallbackCooldownUntilMillis = fallbackCooldownUntilMillis,
                        requestDurationMillis = SystemClock.elapsedRealtime() - startedAt,
                        lastRequestStatus = message,
                    )
                }
            } finally {
                requestInFlight = false
                requestJob = null
            }
        }
    }

    fun cancelRequest() {
        requestJob?.cancel()
        mutableState.update {
            it.copy(
                status = if (it.status == ConversationState.PROCESSING) ConversationState.READY else it.status,
                streamingResponse = null,
                error = null,
                lastRequestStatus = "Request cancelled",
            )
        }
    }

    fun setStatus(next: ConversationState) {
        mutableState.update { current ->
            if (current.status.transitionTo(next) || current.status == next) current.copy(status = next) else current
        }
    }

    fun clearHistory() {
        conversation.clear()
        mutableState.update { it.copy(transcript = emptyList()) }
        viewModelScope.launch { settingsRepository.clearConversation() }
    }

    fun clearError() = mutableState.update { it.copy(error = null) }

    fun updateSettings(transform: (AssistantSettings) -> AssistantSettings) = viewModelScope.launch {
        try {
            val current = mutableState.value.settings
            val updated = transform(current)
            if (current.model != updated.model || !updated.automaticModelFallback ||
                current.providers != updated.providers
            ) {
                activeModel = updated.model
                fallbackCooldownUntilMillis = null
            }
            mutableState.update {
                it.copy(
                    settings = updated,
                    activeModel = activeModel,
                    fallbackCooldownUntilMillis = fallbackCooldownUntilMillis,
                )
            }
            settingsRepository.update { updated }
            if (current.saveHistory && !updated.saveHistory) {
                settingsRepository.clearConversation()
            } else if (!current.saveHistory && updated.saveHistory) {
                settingsRepository.saveConversation(conversation.map { it.role to it.text })
            }
        } catch (error: Exception) {
            showError(error.message ?: "Could not save settings.")
        }
    }

    fun updateProviderConfig(providerId: String, transform: (ProviderConfig) -> ProviderConfig) {
        updateSettings { current ->
            val providers = current.providers.map { config ->
                if (config.providerId == providerId) transform(config) else config
            }
            val geminiModel = providers.firstOrNull { it.providerId == AiProvider.GEMINI.id }?.model ?: current.model
            current.copy(providers = providers, model = geminiModel)
        }
    }

    fun moveProvider(providerId: String, direction: Int) = updateSettings { current ->
        val index = current.providers.indexOfFirst { it.providerId == providerId }
        val target = (index + direction).coerceIn(0, current.providers.lastIndex)
        if (index < 0 || target == index) current else current.copy(
            providers = current.providers.toMutableList().apply {
                add(target, removeAt(index))
            },
        )
    }

    private fun currentProviderConfig(provider: AiProvider): ProviderConfig =
        mutableState.value.settings.providers.firstOrNull { it.providerId == provider.id }
            ?: ProviderConfig(provider.id, true, provider.newProvider)

    private fun providerModel(config: ProviderConfig, provider: AiProvider): String =
        if (provider == AiProvider.GEMINI) mutableState.value.settings.model.ifBlank { config.model } else config.model

    private suspend fun discoverModels(provider: AiProvider, key: String, endpoint: String): List<ProviderModel> =
        if (provider == AiProvider.GEMINI) gemini.listModels(key).map { ProviderModel(it, free = false) }
        else openAi.listModels(provider, key, endpoint)

    private fun preferredModel(provider: AiProvider, models: List<ProviderModel>): String? {
        val ids = models.map(ProviderModel::id)
        val preference = when (provider) {
            AiProvider.GEMINI -> GeminiApi.preferredModel(ids)
            AiProvider.GROQ -> "openai/gpt-oss-120b".takeIf { it in ids }
            AiProvider.OPENROUTER, AiProvider.MISTRAL, AiProvider.CUSTOM -> ids.firstOrNull()
        }
        return preference ?: ids.firstOrNull()
    }

    private fun providerEndpoint(provider: AiProvider, endpoint: String, model: String): String =
        if (provider == AiProvider.GEMINI) gemini.endpointForModel(model)
        else endpoint.ifBlank { provider.baseUrl }.trimEnd('/') + "/chat/completions"

    private fun updateActiveProvider(provider: AiProvider, model: String, endpoint: String) {
        activeModel = model
        activeProviderId = provider.id
        mutableState.update {
            it.copy(
                activeModel = model,
                activeProviderId = provider.id,
                requestedModel = model,
                requestEndpoint = providerEndpoint(provider, endpoint, model),
                status = ConversationState.PROCESSING,
            )
        }
    }

    private fun updateStreamingText(partial: String) {
        mutableState.update { it.copy(streamingResponse = partial, status = ConversationState.PROCESSING) }
    }

    private fun updateRetryStatus(provider: AiProvider, model: String) {
        mutableState.update {
            it.copy(
                streamingResponse = null,
                status = ConversationState.RECONNECTING,
                lastRequestStatus = "Temporary interruption · retrying ${provider.label} · $model",
            )
        }
    }

    private fun showError(message: String) {
        mutableState.update { it.copy(error = message, status = ConversationState.ERROR, lastRequestStatus = message) }
    }

    companion object {
        const val FALLBACK_COOLDOWN_MILLIS = 15 * 60 * 1_000L
    }
}
