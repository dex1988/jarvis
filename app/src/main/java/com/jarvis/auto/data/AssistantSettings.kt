package com.jarvis.auto.data

data class AssistantSettings(
    val assistantName: String = "JARVIS",
    val model: String = "",
    val language: String = "en-US",
    val textToSpeechVoice: String = "",
    val speechRate: Float = 1f,
    val speechPitch: Float = 1f,
    val speechVolume: Float = 1f,
    val humor: Float = 95f,
    val sarcasm: Float = 60f,
    val formality: Float = 40f,
    val friendliness: Float = 60f,
    val enthusiasm: Float = 45f,
    val responseLength: Float = 20f,
    val directness: Float = 75f,
    val customInstructions: String = DEFAULT_INSTRUCTIONS,
    val preset: String = "JARVIS",
    val saveHistory: Boolean = false,
    val automaticModelFallback: Boolean = true,
    val providers: List<ProviderConfig> = ProviderConfig.defaults(),
    val addressAsSir: Boolean = false,
    val carMode: Boolean = false,
    val wakeWordEnabled: Boolean = false,
    val followUpListening: Boolean = false,
    val automaticCarMode: Boolean = false,
) {
    companion object {
        const val DEFAULT_INSTRUCTIONS =
            "You are JARVIS, an intelligent personal AI assistant designed for use in a vehicle. " +
                "You are witty, resourceful, confident and occasionally sarcastic, with dry British humor. " +
                "Keep your spoken responses concise and natural. Avoid unnecessary explanations unless requested. " +
                "You may address the driver as sir if enabled in settings. Prioritize road safety and never " +
                "encourage distracted driving. Never claim that an action has been completed unless it has actually succeeded."
    }
}
