package com.jarvis.auto.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordServiceTest {
    @Test
    fun recognizesWakePhraseWithPunctuationAndCaseDifferences() {
        assertTrue(WakeWordService.isWakePhrase("Hey, JARVIS!"))
        assertTrue(WakeWordService.isWakePhrase("I said hey Jarvis please"))
        assertFalse(WakeWordService.isWakePhrase("Hey, assistant"))
        assertFalse(WakeWordService.isWakePhrase("Jarvis"))
    }
}
