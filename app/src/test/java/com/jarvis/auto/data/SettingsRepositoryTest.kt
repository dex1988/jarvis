package com.jarvis.auto.data

import androidx.test.core.app.ApplicationProvider
import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        repository.update { it.copy(humor = 72f, language = "nb-NO", model = "gemini-3.8-flash", saveHistory = true) }
        repository.saveConversation(listOf("user" to "Hello", "model" to "Hei"))

        assertEquals(72f, repository.settings.first().humor)
        assertEquals("nb-NO", repository.settings.first().language)
        assertEquals("gemini-3.8-flash", repository.settings.first().model)
        assertTrue(repository.settings.first().automaticModelFallback)
        assertEquals(listOf("user" to "Hello", "model" to "Hei"), repository.loadConversation())

        repository.update { it.copy(automaticModelFallback = false) }
        assertEquals(false, repository.settings.first().automaticModelFallback)
        repository.clearConversation()
        assertEquals(emptyList<Pair<String, String>>(), repository.loadConversation())
    }
}
