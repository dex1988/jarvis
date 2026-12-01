package com.jarvis.auto.data

import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalityTest {
    @Test
    fun instructionsReflectPersonalityLanguageAndCustomPrompt() {
        val result = Personality.instructions(
            AssistantSettings(
                customInstructions = "Be concise.",
                assistantName = "Friday",
                humor = 80f,
                sarcasm = 25f,
                language = "nb-NO",
                carMode = true,
                addressAsSir = true,
            ),
        )

        assertTrue(result.startsWith("Be concise."))
        assertTrue(result.contains("Use the assistant name Friday"))
        assertTrue(result.contains("Humor: 80%"))
        assertTrue(result.contains("Sarcasm: 25%"))
        assertTrue(result.contains("Reply in Norwegian"))
        assertTrue(result.contains("address the driver as sir"))
        assertTrue(result.contains("especially brief"))
    }

    @Test
    fun blankCustomPromptUsesSafeDefaultAndClampsPersonalityValues() {
        val result = Personality.instructions(AssistantSettings(customInstructions = " ", humor = 135f))

        assertTrue(result.startsWith(AssistantSettings.DEFAULT_INSTRUCTIONS))
        assertTrue(result.contains("Humor: 100%"))
    }
}
