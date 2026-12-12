package com.aiassistant.device.data

import java.util.UUID

enum class MessageRole {
    USER,
    ASSISTANT,
    TOOL_LOG
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val toolName: String? = null,
    val toolArgs: String? = null,
    val isError: Boolean = false
)

data class PendingToolConfirmation(
    val toolName: String,
    val argumentsJson: String,
    val description: String
)
