package com.jarvis.auto.data

object Personality {
    fun instructions(settings: AssistantSettings): String {
        val base = settings.customInstructions.trim()
            .ifEmpty { AssistantSettings.DEFAULT_INSTRUCTIONS }
            .replaceFirst("You are JARVIS", "You are ${settings.assistantName.ifBlank { "JARVIS" }}")
        return buildString {
            append(base)
            append("\n\nVoice and response preferences:")
            append("\n- Use the assistant name ${settings.assistantName.ifBlank { "JARVIS" }}.")
            append("\n- Humor: ${settings.humor.percent()}%")
            append("\n- Sarcasm: ${settings.sarcasm.percent()}%")
            append("\n- Formality: ${settings.formality.percent()}%")
            append("\n- Friendliness: ${settings.friendliness.percent()}%")
            append("\n- Enthusiasm: ${settings.enthusiasm.percent()}%")
            append("\n- Response detail: ${settings.responseLength.percent()}%")
            append("\n- Directness: ${settings.directness.percent()}%")
            append("\n- Reply in ${settings.languageName()}.")
            if (settings.addressAsSir) append("\n- You may address the driver as sir.")
            if (settings.carMode) append("\n- Keep replies especially brief for in-car listening.")
        }
    }

    private fun AssistantSettings.languageName(): String =
        if (language.startsWith("nb", ignoreCase = true)) "Norwegian" else "English"

    private fun Float.percent(): Int = coerceIn(0f, 100f).toInt()
}
