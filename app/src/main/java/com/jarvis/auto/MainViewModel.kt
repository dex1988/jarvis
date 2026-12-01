package com.jarvis.auto

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.data.SettingsRepository
import com.jarvis.auto.gemini.ChatTurn
import com.jarvis.auto.gemini.GeminiApi
import com.jarvis.auto.gemini.GeminiException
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

data class TranscriptItem(val role: String, val text: String)

data class JarvisUiState(
    val settings: AssistantSettings = AssistantSettings(),
    val status: ConversationState = ConversationState.DISCONNECTED,
    val transcript: List<TranscriptItem> = emptyList(),
    val models: List<String> = emptyList(),
    val hasApiKey: Boolean = false,
    val error: String? = null,
    val lastRequestStatus: String = "Not connected",
    val streamingResponse: String? = null,
    val requestedModel: String? = null,
    val requestEndpoint: String = GeminiApi.DEFAULT_BASE_URL,
    val httpStatusCode: Int? = null,
    val sanitizedErrorResponse: String? = null,
    val requestDurationMillis: Long? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsRepository = SettingsRepository(application)
    private val apiKeyStore = ApiKeyStore(application)
    private val gemini = GeminiApi()
    private val mutableState = MutableStateFlow(JarvisUiState())
    val state: StateFlow<JarvisUiState> = mutableState.asStateFlow()
    private var conversation = mutableListOf<ChatTurn>()
    private var requestInFlight = false
    private var requestJob: Job? = null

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
                val hasKey = !apiKeyStore.read().isNullOrBlank()
                mutableState.update {
                    it.copy(
                        hasApiKey = hasKey,
                        status = if (hasKey) ConversationState.READY else it.status,
                        lastRequestStatus = if (hasKey) "Key saved · connect by refreshing models" else it.lastRequestStatus,
                    )
                }
            } catch (error: Exception) {
                showError(error.message ?: "Stored API key cannot be decrypted. Delete it and enter the key again.")
            }
        }
    }

    fun saveApiKey(value: String) = viewModelScope.launch {
        try {
            apiKeyStore.save(value.trim())
            mutableState.update { it.copy(hasApiKey = true, error = null) }
            refreshModels()
        } catch (error: Exception) {
            showError(error.message ?: "Could not securely save the API key.")
        }
    }

    fun deleteApiKey() = viewModelScope.launch {
        try {
            apiKeyStore.clear()
            mutableState.update { it.copy(hasApiKey = false, models = emptyList(), status = ConversationState.DISCONNECTED) }
        } catch (error: Exception) {
            showError(error.message ?: "Could not delete the API key.")
        }
    }

    fun refreshModels() = viewModelScope.launch {
        try {
            val key = apiKeyStore.read() ?: error("Enter a Gemini API key first.")
            val models = gemini.listModels(key)
            if (models.isEmpty()) error("This API key returned no models that support text generation.")
            val oldModel = mutableState.value.settings.model
            if (oldModel !in models) {
                val preferred = GeminiApi.preferredModel(models)
                    ?: error("This API key returned no compatible Gemini conversation models.")
                updateSettings { it.copy(model = preferred) }
            }
            mutableState.update { it.copy(models = models, error = null, status = ConversationState.READY, lastRequestStatus = "Models loaded from Google") }
        } catch (error: Exception) {
            showError(error.message ?: "Could not load Gemini models.")
        }
    }

    fun sendMessage(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty() || requestInFlight) return
        startRequest(prompt, addToConversation = true)
    }

    fun testGeminiConnection() {
        if (requestInFlight) return
        startRequest("Reply with exactly: JARVIS connection OK.", addToConversation = false, connectionTest = true)
    }

    private fun startRequest(prompt: String, addToConversation: Boolean, connectionTest: Boolean = false) {
        requestInFlight = true
        val selectedModel = mutableState.value.settings.model
        val startedAt = SystemClock.elapsedRealtime()
        val endpoint = runCatching { gemini.endpointForModel(selectedModel) }.getOrDefault("Not configured")
        mutableState.update {
            it.copy(
                transcript = if (addToConversation) it.transcript + TranscriptItem("user", prompt) else it.transcript,
                status = ConversationState.PROCESSING,
                error = null,
                streamingResponse = null,
                requestedModel = selectedModel.ifBlank { null },
                requestEndpoint = endpoint,
                httpStatusCode = null,
                sanitizedErrorResponse = null,
                requestDurationMillis = null,
                lastRequestStatus = if (connectionTest) "Testing selected Gemini model…" else "Sending request…",
            )
        }
        requestJob = viewModelScope.launch {
            try {
                val key = apiKeyStore.read() ?: error("Add your Gemini API key in Settings.")
                if (selectedModel.isBlank()) error("Select a Gemini text model in Settings before sending a request.")
                val response = gemini.generateStreaming(
                    key,
                    selectedModel,
                    mutableState.value.settings,
                    if (addToConversation) conversation.toList() else emptyList(),
                    prompt,
                    onText = { partial ->
                        mutableState.update {
                            it.copy(streamingResponse = partial, status = ConversationState.PROCESSING)
                        }
                    },
                    onRetry = {
                        mutableState.update {
                            it.copy(
                                streamingResponse = null,
                                status = ConversationState.RECONNECTING,
                                lastRequestStatus = "Network interruption · retrying selected model",
                            )
                        }
                    },
                    onHttpStatus = { status ->
                        mutableState.update { it.copy(httpStatusCode = status) }
                    },
                )
                if (addToConversation) {
                    conversation += ChatTurn("user", prompt)
                    conversation += ChatTurn("model", response)
                    if (conversation.size > 24) conversation = conversation.takeLast(24).toMutableList()
                    if (mutableState.value.settings.saveHistory) {
                        settingsRepository.saveConversation(conversation.map { it.role to it.text })
                    }
                }
                mutableState.update {
                    it.copy(
                        transcript = if (addToConversation) it.transcript + TranscriptItem("assistant", response) else it.transcript,
                        status = if (connectionTest) ConversationState.READY else ConversationState.SPEAKING,
                        streamingResponse = null,
                        requestDurationMillis = SystemClock.elapsedRealtime() - startedAt,
                        lastRequestStatus = if (connectionTest) {
                            "Gemini connection succeeded · $selectedModel"
                        } else {
                            "Connected · $selectedModel · streaming text generation"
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
                        httpStatusCode = (error as? GeminiException)?.statusCode ?: it.httpStatusCode,
                        sanitizedErrorResponse = (error as? GeminiException)?.sanitizedResponse ?: message.take(1000),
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
            mutableState.update { it.copy(settings = updated) }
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

    private fun showError(message: String) {
        mutableState.update { it.copy(error = message, status = ConversationState.ERROR, lastRequestStatus = message) }
    }
}
