package com.jarvis.auto

import android.app.Application
import com.jarvis.auto.data.SettingsRepository
import com.jarvis.auto.gemini.GeminiApi
import com.jarvis.auto.security.ApiKeyStore

class JarvisApplication : Application() {
    val settingsRepository by lazy { SettingsRepository(this) }
    val apiKeyStore by lazy { ApiKeyStore(this) }
    val geminiApi by lazy { GeminiApi() }
}
