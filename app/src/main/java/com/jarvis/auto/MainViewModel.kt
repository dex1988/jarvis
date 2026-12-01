package com.jarvis.auto

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.data.SettingsRepository
import com.jarvis.auto.gemini.ChatTurn
import com.jarvis.auto.gemini.GeminiApi
import com.jarvis.auto.security.ApiKeyStore
import com.jarvis.auto.voice.ConversationState
import com.jarvis.auto.voice.transitionTo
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
            if (oldModel !in models) updateSettings { it.copy(model = models.firstOrNull { name -> "flash" in name } ?: models.first()) }
            mutableState.update { it.copy(models = models, error = null, status = ConversationState.READY, lastRequestStatus = "Models loaded from Google") }
        } catch (error: Exception) {
            showError(error.message ?: "Could not load Gemini models.")
        }
    }

    fun sendMessage(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty() || requestInFlight) return
        requestInFlight = true
        requestJob = viewModelScope.launch {
            mutableState.update {
                it.copy(
                    transcript = it.transcript + TranscriptItem("user", prompt),
                    status = ConversationState.PROCESSING,
                    error = null,
                )
            }
            try {
                val key = apiKeyStore.read() ?: error("Add your Gemini API key in Settings.")
                val model = mutableState.value.settings.model
                val availableModels = mutableState.value.models.ifEmpty {
                    gemini.listModels(key).also { models ->
                        mutableState.update { it.copy(models = models) }
                    }
                }
                val generation = gemini.generateWithFallback(
                    key,
                    model,
                    availableModels.filterNot { it.removePrefix("models/") == model.removePrefix("models/") },
                    mutableState.value.settings,
                    conversation.toList(),
                    prompt,
                )
                val response = generation.text
                if (generation.model != model.removePrefix("models/")) {
                    updateSettings { it.copy(model = generation.model) }
                }
                conversation += ChatTurn("user", prompt)
                conversation += ChatTurn("model", response)
                if (conversation.size > 24) conversation = conversation.takeLast(24).toMutableList()
                if (mutableState.value.settings.saveHistory) {
                    settingsRepository.saveConversation(conversation.map { it.role to it.text })
                }
                mutableState.update {
                    it.copy(
                        transcript = it.transcript + TranscriptItem("assistant", response),
                        status = ConversationState.SPEAKING,
                        lastRequestStatus = if (generation.model == model.removePrefix("models/")) {
                            "Connected · ${generation.model} · text generation"
                        } else {
                            "Connected · ${generation.model} · switched after high demand"
                        },
                    )
                }
            } catch (error: CancellationException) {
                mutableState.update { it.copy(status = ConversationState.READY) }
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "The request failed. Check your connection and try again."
                mutableState.update {
                    it.copy(
                        status = ConversationState.ERROR,
                        error = message,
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
