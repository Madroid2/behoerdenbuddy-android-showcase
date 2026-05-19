package com.behoerdenbuddy.android.domain.usecase

import com.behoerdenbuddy.android.domain.model.ChatMessage
import com.behoerdenbuddy.android.domain.model.SessionResult
import com.behoerdenbuddy.android.domain.repository.ChatRepository
import com.behoerdenbuddy.android.domain.repository.SubscriptionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject

sealed class SendMessageResult {
    data class Success(val responseFlow: Flow<String>) : SendMessageResult()
    object SessionCapReached : SendMessageResult()
    data class Error(val message: String) : SendMessageResult()
}

class SendMessageUseCase @Inject constructor(
    private val chatRepository: ChatRepository,
    private val subscriptionRepository: SubscriptionRepository
) {
    suspend operator fun invoke(
        message: String,
        history: List<ChatMessage>
    ): SendMessageResult {
        return when (val result = subscriptionRepository.consumeSession()) {
            is SessionResult.Allowed -> {
                SendMessageResult.Success(chatRepository.sendMessage(message, history))
            }
            is SessionResult.MonthlyCapReached -> SendMessageResult.SessionCapReached
            is SessionResult.TrialCapReached -> SendMessageResult.SessionCapReached
        }
    }
}
