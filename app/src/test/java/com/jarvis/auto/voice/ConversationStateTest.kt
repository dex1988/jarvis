package com.jarvis.auto.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationStateTest {
    @Test
    fun acceptsNormalVoiceTurnAndRejectsImpossibleTransition() {
        assertTrue(ConversationState.READY.transitionTo(ConversationState.LISTENING))
        assertTrue(ConversationState.ERROR.transitionTo(ConversationState.LISTENING))
        assertTrue(ConversationState.LISTENING.transitionTo(ConversationState.PROCESSING))
        assertTrue(ConversationState.PROCESSING.transitionTo(ConversationState.SPEAKING))
        assertTrue(ConversationState.SPEAKING.transitionTo(ConversationState.READY))
        assertFalse(ConversationState.DISCONNECTED.transitionTo(ConversationState.SPEAKING))
    }
}
