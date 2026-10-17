package ai.impo.client

import kotlinx.serialization.Serializable

@Serializable data class MessageFeedback(val id: String, val rating: String, val createdAt: Double)
@Serializable data class MessageFeedbackResponse(val feedback: MessageFeedback?)
