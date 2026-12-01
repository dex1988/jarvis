package com.jarvis.auto.voice

enum class ConversationState {
    DISCONNECTED,
    READY,
    LISTENING,
    PROCESSING,
    SPEAKING,
    RECONNECTING,
    ERROR,
}

fun ConversationState.transitionTo(next: ConversationState): Boolean = when (this) {
    ConversationState.DISCONNECTED -> next in setOf(
        ConversationState.READY, ConversationState.LISTENING, ConversationState.ERROR,
    )
    ConversationState.READY -> next in setOf(
        ConversationState.LISTENING, ConversationState.PROCESSING,
        ConversationState.SPEAKING, ConversationState.DISCONNECTED, ConversationState.ERROR,
    )
    ConversationState.LISTENING -> next in setOf(
        ConversationState.PROCESSING, ConversationState.READY, ConversationState.ERROR,
    )
    ConversationState.PROCESSING -> next in setOf(
        ConversationState.SPEAKING, ConversationState.READY, ConversationState.ERROR,
    )
    ConversationState.SPEAKING -> next in setOf(
        ConversationState.LISTENING, ConversationState.READY, ConversationState.ERROR,
    )
    ConversationState.RECONNECTING -> next in setOf(ConversationState.READY, ConversationState.ERROR)
    ConversationState.ERROR -> next in setOf(
        ConversationState.READY, ConversationState.LISTENING, ConversationState.DISCONNECTED,
    )
}
