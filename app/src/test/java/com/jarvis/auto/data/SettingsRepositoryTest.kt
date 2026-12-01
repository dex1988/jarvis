package com.jarvis.auto.data

import androidx.test.core.app.ApplicationProvider
import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {
    @Test
    fun settingsAndOptionalConversationPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val repository = SettingsRepository(context)
        assertTrue(AssistantSettings().automaticModelFallback)
        val defaultProviders = AssistantSettings().providers
        assertEquals("groq", defaultProviders.first().providerId)
        assertEquals("gemini", defaultProviders[1].providerId)
        assertTrue(defaultProviders.first().freeOnly)
        assertTrue(defaultProviders.first().enabled)
        assertFalse(defaultProviders[1].freeOnly)
        repository.update {
            it.copy(
                humor = 72f,
                language = "nb-NO",
                model = "gemini-3.8-flash",
                saveHistory = true,
                wakeWordEnabled = true,
                followUpListening = true,
                automaticCarMode = true,
            )
        }
        repository.saveConversation(listOf("user" to "Hello", "model" to "Hei"))

        assertEquals(72f, repository.settings.first().humor)
        assertEquals("nb-NO", repository.settings.first().language)
        assertEquals("gemini-3.8-flash", repository.settings.first().model)
        assertTrue(repository.settings.first().automaticModelFallback)
        assertTrue(repository.settings.first().wakeWordEnabled)
        assertTrue(repository.settings.first().followUpListening)
        assertTrue(repository.settings.first().automaticCarMode)
        assertEquals(listOf("user" to "Hello", "model" to "Hei"), repository.loadConversation())

        repository.update { it.copy(automaticModelFallback = false) }
        assertEquals(false, repository.settings.first().automaticModelFallback)
        repository.update {
            it.copy(
                providers = it.providers.map { provider ->
                    if (provider.providerId == "custom") {
                        provider.copy(enabled = false, endpoint = "https://models.example/v1")
                    } else provider
                },
            )
        }
        val custom = repository.settings.first().providers.first { it.providerId == "custom" }
        assertFalse(custom.enabled)
        assertEquals("https://models.example/v1", custom.endpoint)
        repository.clearConversation()
        assertEquals(emptyList<Pair<String, String>>(), repository.loadConversation())
    }
}
