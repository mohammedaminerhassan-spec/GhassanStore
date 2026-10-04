package com.example.domain.usecase

import com.example.core.domain.Result
import com.example.domain.repository.MessageRepositoryInterface
import com.example.data.ai.dto.MessageConversationDto
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class GetConversationsUseCase @Inject constructor(
    private val repository: MessageRepositoryInterface
) {
    suspend operator fun invoke(): Result<List<MessageConversationDto>> = repository.getConversations()
}

class SendMessageUseCase @Inject constructor(
    private val repository: MessageRepositoryInterface
) {
    suspend operator fun invoke(conversationId: String, message: String): Result<Unit> = repository.sendMessage(conversationId, message)
}

class SendProductMessageUseCase @Inject constructor(
    private val repository: MessageRepositoryInterface
) {
    suspend operator fun invoke(conversationId: String, product: com.example.domain.repository.ProductShare): Result<Unit> = repository.sendProductMessage(conversationId, product)
}

class MarkConversationAsReadUseCase @Inject constructor(
    private val repository: MessageRepositoryInterface
) {
    suspend operator fun invoke(conversationId: String): Result<Unit> = repository.markAsRead(conversationId)
}

class ObserveConversationUseCase @Inject constructor(
    private val repository: MessageRepositoryInterface
) {
    operator fun invoke(conversationId: String): Flow<MessageConversationDto?> = repository.getConversation(conversationId)
}
