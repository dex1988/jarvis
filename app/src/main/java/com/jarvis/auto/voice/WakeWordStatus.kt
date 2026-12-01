package com.jarvis.auto.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object WakeWordStatus {
    private val mutableStatus = MutableStateFlow("Off")
    val status = mutableStatus.asStateFlow()

    internal fun update(value: String) {
        mutableStatus.value = value
    }
}
