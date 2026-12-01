package com.jarvis.auto.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.settingsDataStore by preferencesDataStore(name = "jarvis_settings")

class SettingsRepository(private val context: Context) {
    val settings: Flow<AssistantSettings> = context.settingsDataStore.data.map { prefs ->
        AssistantSettings(
            assistantName = prefs[NAME] ?: "JARVIS",
            model = prefs[MODEL] ?: "",
            language = prefs[LANGUAGE] ?: "en-US",
            textToSpeechVoice = prefs[TTS_VOICE] ?: "",
            speechRate = prefs[SPEECH_RATE] ?: 1f,
            speechPitch = prefs[SPEECH_PITCH] ?: 1f,
            speechVolume = prefs[SPEECH_VOLUME] ?: 1f,
            humor = prefs[HUMOR] ?: 95f,
            sarcasm = prefs[SARCASM] ?: 60f,
            formality = prefs[FORMALITY] ?: 40f,
            friendliness = prefs[FRIENDLINESS] ?: 60f,
            enthusiasm = prefs[ENTHUSIASM] ?: 45f,
            responseLength = prefs[RESPONSE_LENGTH] ?: 20f,
            directness = prefs[DIRECTNESS] ?: 75f,
            customInstructions = prefs[INSTRUCTIONS] ?: AssistantSettings.DEFAULT_INSTRUCTIONS,
            preset = prefs[PRESET] ?: "JARVIS",
            saveHistory = prefs[SAVE_HISTORY] ?: false,
            automaticModelFallback = prefs[AUTOMATIC_MODEL_FALLBACK] ?: true,
            providers = decodeProviders(prefs[PROVIDERS]),
            addressAsSir = prefs[ADDRESS_AS_SIR] ?: false,
            carMode = prefs[CAR_MODE] ?: false,
            wakeWordEnabled = prefs[WAKE_WORD_ENABLED] ?: false,
            followUpListening = prefs[FOLLOW_UP_LISTENING] ?: false,
            automaticCarMode = prefs[AUTOMATIC_CAR_MODE] ?: false,
        )
    }

    suspend fun update(transform: (AssistantSettings) -> AssistantSettings) {
        context.settingsDataStore.edit { prefs ->
            val current = AssistantSettings(
                assistantName = prefs[NAME] ?: "JARVIS",
                model = prefs[MODEL] ?: "",
                language = prefs[LANGUAGE] ?: "en-US",
                textToSpeechVoice = prefs[TTS_VOICE] ?: "",
                speechRate = prefs[SPEECH_RATE] ?: 1f,
                speechPitch = prefs[SPEECH_PITCH] ?: 1f,
                speechVolume = prefs[SPEECH_VOLUME] ?: 1f,
                humor = prefs[HUMOR] ?: 95f,
                sarcasm = prefs[SARCASM] ?: 60f,
                formality = prefs[FORMALITY] ?: 40f,
                friendliness = prefs[FRIENDLINESS] ?: 60f,
                enthusiasm = prefs[ENTHUSIASM] ?: 45f,
                responseLength = prefs[RESPONSE_LENGTH] ?: 20f,
                directness = prefs[DIRECTNESS] ?: 75f,
                customInstructions = prefs[INSTRUCTIONS] ?: AssistantSettings.DEFAULT_INSTRUCTIONS,
                preset = prefs[PRESET] ?: "JARVIS",
                saveHistory = prefs[SAVE_HISTORY] ?: false,
                automaticModelFallback = prefs[AUTOMATIC_MODEL_FALLBACK] ?: true,
                providers = decodeProviders(prefs[PROVIDERS]),
                addressAsSir = prefs[ADDRESS_AS_SIR] ?: false,
                carMode = prefs[CAR_MODE] ?: false,
                wakeWordEnabled = prefs[WAKE_WORD_ENABLED] ?: false,
                followUpListening = prefs[FOLLOW_UP_LISTENING] ?: false,
                automaticCarMode = prefs[AUTOMATIC_CAR_MODE] ?: false,
            )
            val next = transform(current)
            prefs[NAME] = next.assistantName
            prefs[MODEL] = next.model
            prefs[LANGUAGE] = next.language
            prefs[TTS_VOICE] = next.textToSpeechVoice
            prefs[SPEECH_RATE] = next.speechRate.coerceIn(0.6f, 1.5f)
            prefs[SPEECH_PITCH] = next.speechPitch.coerceIn(0.7f, 1.4f)
            prefs[SPEECH_VOLUME] = next.speechVolume.coerceIn(0f, 1f)
            prefs[HUMOR] = next.humor.coerceIn(0f, 100f)
            prefs[SARCASM] = next.sarcasm.coerceIn(0f, 100f)
            prefs[FORMALITY] = next.formality.coerceIn(0f, 100f)
            prefs[FRIENDLINESS] = next.friendliness.coerceIn(0f, 100f)
            prefs[ENTHUSIASM] = next.enthusiasm.coerceIn(0f, 100f)
            prefs[RESPONSE_LENGTH] = next.responseLength.coerceIn(0f, 100f)
            prefs[DIRECTNESS] = next.directness.coerceIn(0f, 100f)
            prefs[INSTRUCTIONS] = next.customInstructions
            prefs[PRESET] = next.preset
            prefs[SAVE_HISTORY] = next.saveHistory
            prefs[AUTOMATIC_MODEL_FALLBACK] = next.automaticModelFallback
            prefs[PROVIDERS] = JSONArray().apply {
                next.providers.forEach { provider ->
                    put(
                        JSONObject()
                            .put("id", provider.providerId)
                            .put("enabled", provider.enabled)
                            .put("freeOnly", provider.freeOnly)
                            .put("model", provider.model)
                            .put("endpoint", provider.endpoint),
                    )
                }
            }.toString()
            prefs[ADDRESS_AS_SIR] = next.addressAsSir
            prefs[CAR_MODE] = next.carMode
            prefs[WAKE_WORD_ENABLED] = next.wakeWordEnabled
            prefs[FOLLOW_UP_LISTENING] = next.followUpListening
            prefs[AUTOMATIC_CAR_MODE] = next.automaticCarMode
        }
    }

    suspend fun saveConversation(turns: List<Pair<String, String>>) {
        context.settingsDataStore.edit { prefs ->
            prefs[CONVERSATION] = JSONArray().apply {
                turns.takeLast(24).forEach { (role, text) ->
                    put(JSONObject().put("role", role).put("text", text))
                }
            }.toString()
        }
    }

    suspend fun loadConversation(): List<Pair<String, String>> {
        val saved = context.settingsDataStore.data.first()[CONVERSATION] ?: return emptyList()
        val values = JSONArray(saved)
        return buildList {
            for (index in 0 until values.length()) {
                val value = values.optJSONObject(index) ?: continue
                val role = value.optString("role")
                val text = value.optString("text")
                if (role in setOf("user", "model") && text.isNotBlank()) add(role to text)
            }
        }
    }

    suspend fun clearConversation() {
        context.settingsDataStore.edit { it.remove(CONVERSATION) }
    }

    private companion object {
        fun decodeProviders(value: String?): List<ProviderConfig> {
            val defaults = ProviderConfig.defaults().associateBy { it.providerId }
            if (value.isNullOrBlank()) return ProviderConfig.defaults()
            val saved = JSONArray(value)
            val decoded = linkedMapOf<String, ProviderConfig>()
            for (index in 0 until saved.length()) {
                val item = saved.optJSONObject(index) ?: continue
                val id = item.optString("id")
                val provider = AiProvider.fromId(id) ?: continue
                if (provider.id in decoded) continue
                val fallback = defaults.getValue(id)
                decoded[provider.id] = ProviderConfig(
                    providerId = provider.id,
                    enabled = item.optBoolean("enabled", fallback.enabled),
                    freeOnly = item.optBoolean("freeOnly", fallback.freeOnly),
                    model = item.optString("model", fallback.model),
                    endpoint = item.optString("endpoint", fallback.endpoint),
                )
            }
            return decoded.values.toList() +
                ProviderConfig.defaults().filterNot { it.providerId in decoded }
        }

        val NAME = stringPreferencesKey("assistant_name")
        val MODEL = stringPreferencesKey("model")
        val LANGUAGE = stringPreferencesKey("language")
        val TTS_VOICE = stringPreferencesKey("tts_voice")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val SPEECH_PITCH = floatPreferencesKey("speech_pitch")
        val SPEECH_VOLUME = floatPreferencesKey("speech_volume")
        val HUMOR = floatPreferencesKey("humor")
        val SARCASM = floatPreferencesKey("sarcasm")
        val FORMALITY = floatPreferencesKey("formality")
        val FRIENDLINESS = floatPreferencesKey("friendliness")
        val ENTHUSIASM = floatPreferencesKey("enthusiasm")
        val RESPONSE_LENGTH = floatPreferencesKey("response_length")
        val DIRECTNESS = floatPreferencesKey("directness")
        val INSTRUCTIONS = stringPreferencesKey("custom_instructions")
        val PRESET = stringPreferencesKey("preset")
        val SAVE_HISTORY = booleanPreferencesKey("save_history")
        val AUTOMATIC_MODEL_FALLBACK = booleanPreferencesKey("automatic_model_fallback")
        val PROVIDERS = stringPreferencesKey("providers")
        val ADDRESS_AS_SIR = booleanPreferencesKey("address_as_sir")
        val CAR_MODE = booleanPreferencesKey("car_mode")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val FOLLOW_UP_LISTENING = booleanPreferencesKey("follow_up_listening")
        val AUTOMATIC_CAR_MODE = booleanPreferencesKey("automatic_car_mode")
        val CONVERSATION = stringPreferencesKey("conversation_history")
    }
}
