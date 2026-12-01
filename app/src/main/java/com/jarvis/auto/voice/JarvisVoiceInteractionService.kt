package com.jarvis.auto.voice

import android.os.Bundle
import android.service.voice.VoiceInteractionService

class JarvisVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        activeService = this
    }

    override fun onShutdown() {
        if (activeService === this) activeService = null
        super.onShutdown()
    }

    companion object {
        @Volatile
        private var activeService: JarvisVoiceInteractionService? = null

        fun showAssistant(): Boolean {
            val service = activeService ?: return false
            service.showSession(Bundle().apply { putBoolean(EXTRA_START_ASSISTANT_VOICE, true) }, 0)
            return true
        }

        const val EXTRA_START_ASSISTANT_VOICE = "com.jarvis.auto.START_ASSISTANT_VOICE"
    }
}
